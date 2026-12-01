package com.arthur.refineloop.tushare.ingest.service;

import com.arthur.refineloop.tushare.ingest.model.TableDef;
import com.arthur.refineloop.tushare.ingest.model.IngestJobType;
import com.arthur.refineloop.tushare.ingest.model.WriteMode;
import com.arthur.refineloop.tushare.ingest.dto.IngestJobResult;
import com.arthur.refineloop.config.IngestProperties;
import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.data.mapper.TushareTableMapper;
import com.arthur.refineloop.tushare.client.TushareClient;
import com.arthur.refineloop.tushare.client.TushareParamException;
import com.arthur.refineloop.tushare.client.TushareRateLimitException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * T4 数据接入：五种更新策略的执行器（同步执行，编排层负责异步与分层）。
 *
 * <p>策略（手册第 4 章 +《计划》Step 4 实测修正）：
 * <ul>
 *   <li>ONE_SHOT：stock_basic（L/D/P 三态）、trade_cal、index_basic、sw_industry、sw_industry_member（按 L1 循环）；</li>
 *   <li>PER_STOCK：财务/股东类 per-stock（含公告日窗口快速路径、income/balance/cashflow 按报告期去重保留最新 ann_date）；</li>
 *   <li>PER_TRADE_DATE：行情/事件按交易日；</li>
 *   <li>PER_MONTH：按月窗口（含 suspend_d offset 超限降级 per-stock）；</li>
 *   <li>PER_PERIOD：季度末/周五/区间（disclosure_date、pledge_stat、report_rc、index_weight）。</li>
 * </ul>
 *
 * <p>职责拆分（表级特殊行为与通用流程分离）：
 * <ul>
 *   <li>本类：策略流程编排（窗口切片、per-stock 并发、作业级重试、ingest_log 记录）；</li>
 *   <li>{@link TableFetchers}：表名 → 特殊行为映射的唯一收口（ONE_SHOT/PER_PERIOD/月窗口分流）；</li>
 *   <li>{@link TablePageFetcher}：offset 分页与上限保护；</li>
 *   <li>{@link StockCodeResolver}：codeSource → 循环代码清单；</li>
 *   <li>{@link IngestTableWriter}：落库（每页/每批短事务，HTTP 不包事务）；</li>
 *   <li>{@link DateWindows} / {@link FinancialRowDedup}：纯函数日期切片与财务去重。</li>
 * </ul>
 *
 * <p>纪律：失败按作业级指数退避重试 3 次后置 FAILED（参数/限流错误不重试）。
 */
@Component
public class IngestJobService {

    private static final Logger log = LoggerFactory.getLogger(IngestJobService.class);

    /** 运行中作业的进度刷库周期：前端 5s 轮询 ingest_log，10s 刷一次足够平滑 */
    private static final long PROGRESS_FLUSH_SECONDS = 10;

    private final IngestTableWriter writer;
    private final IngestLogService ingestLogService;
    private final TushareTableMapper tushareTableMapper;
    private final TushareLookupMapper tushareLookupMapper;
    private final Clock clock;
    private final IngestProperties props;
    private final TablePageFetcher pager;
    private final StockCodeResolver codeResolver;
    private final TableFetchers tableFetchers;
    /** 进度刷库调度器（daemon 单线程，进程退出不阻塞） */
    private final ScheduledExecutorService progressExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ingest-progress-flusher");
        t.setDaemon(true);
        return t;
    });

    public IngestJobService(TushareClient client, IngestTableWriter writer, IngestLogService ingestLogService,
                            TushareTableMapper tushareTableMapper, TushareLookupMapper tushareLookupMapper,
                            Clock clock, IngestProperties props) {
        this.writer = writer;
        this.ingestLogService = ingestLogService;
        this.tushareTableMapper = tushareTableMapper;
        this.tushareLookupMapper = tushareLookupMapper;
        this.clock = clock;
        this.props = props;
        this.pager = new TablePageFetcher(client, props);
        this.codeResolver = new StockCodeResolver(tushareLookupMapper);
        this.tableFetchers = new TableFetchers(pager, writer, codeResolver, clock);
    }

    /** 同步执行一个表作业（含作业级重试与 ingest_log 记录）。 */
    public IngestJobResult runJob(TableDef def, IngestJobType jobType, String start, String end, String runId) {
        String effectiveStart = resolveStart(def, jobType, start);
        String effectiveEnd = (end == null || end.isBlank()) ? today() : end;
        String range = effectiveStart + "~" + effectiveEnd;
        long jobId = ingestLogService.createRunning(runId, def.tableName(), jobType.code(), range);
        LocalDateTime startTime = LocalDateTime.now(clock);
        AtomicLong fetched = new AtomicLong();
        AtomicLong written = new AtomicLong();
        int retryCount = 0;
        String error = null;
        ScheduledFuture<?> progressFlusher = startProgressFlusher(jobId, fetched, written);

        while (true) {
            try {
                execute(def, jobType, effectiveStart, effectiveEnd, fetched, written,
                        start != null && !start.isBlank());
                LocalDateTime endTime = LocalDateTime.now(clock);
                progressFlusher.cancel(false);
                ingestLogService.markSuccess(jobId, fetched.get(), written.get(), startTime, endTime);
                long duration = Duration.between(startTime, endTime).toMillis();
                log.info("接入作业成功 table={} jobType={} fetched={} written={} duration={}ms",
                        def.tableName(), jobType, fetched.get(), written.get(), duration);
                return new IngestJobResult(jobId, def.tableName(), jobType.code(), IngestJobStatus.SUCCESS.code(),
                        fetched.get(), written.get(), duration, null);
            } catch (TushareParamException | TushareRateLimitException | IllegalArgumentException ex) {
                // 参数错误/限流/非法表列：不重试，直接失败
                error = ex.getMessage();
                break;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                error = "作业被中断: " + ex.getMessage();
                break;
            } catch (Exception ex) {
                error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                retryCount++;
                if (retryCount > props.getJobRetryCount()) {
                    break;
                }
                ingestLogService.updateRetry(jobId, retryCount);
                long backoff = Math.max(0L, props.getJobRetryBackoffMillis()) << (retryCount - 1);
                log.warn("接入作业失败重试 table={} 第 {}/{} 次，等待 {}ms: {}", def.tableName(), retryCount,
                        props.getJobRetryCount(), backoff, error);
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        LocalDateTime endTime = LocalDateTime.now(clock);
        progressFlusher.cancel(false);
        ingestLogService.markFailed(jobId, fetched.get(), written.get(), retryCount, error, startTime, endTime);
        long duration = Duration.between(startTime, endTime).toMillis();
        log.error("接入作业失败 table={} jobType={} retry={} error={}", def.tableName(), jobType, retryCount, error);
        return new IngestJobResult(jobId, def.tableName(), jobType.code(), IngestJobStatus.FAILED.code(),
                fetched.get(), written.get(), duration, error);
    }

    /**
     * 长作业运行中每 10s 把已拉取/已写入行数刷进 ingest_log：ingest_log 的行数原本只在作业结束时落库，
     * 长达小时级的回填在期间显示恒 0，前端轮询会误判为卡死。刷库只是行数快照，不改状态。
     */
    private ScheduledFuture<?> startProgressFlusher(long jobId, AtomicLong fetched, AtomicLong written) {
        return progressExecutor.scheduleWithFixedDelay(() -> {
            try {
                ingestLogService.updateProgress(jobId, fetched.get(), written.get());
            } catch (Exception e) {
                log.debug("进度刷库失败 jobId={}: {}", jobId, e.getMessage());
            }
        }, PROGRESS_FLUSH_SECONDS, PROGRESS_FLUSH_SECONDS, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void shutdown() {
        progressExecutor.shutdownNow();
    }

    // =====================================================================
    // 策略分发
    // =====================================================================
    private void execute(TableDef def, IngestJobType jobType, String start, String end, AtomicLong fetched,
                         AtomicLong written, boolean explicitRange) throws Exception {
        switch (def.strategy()) {
            case ONE_SHOT -> tableFetchers.oneShot(def, start, end, fetched, written);
            case PER_STOCK -> runPerStock(def, jobType, start, end, fetched, written, explicitRange);
            case PER_TRADE_DATE -> runPerTradeDate(def, start, end, fetched, written);
            case PER_MONTH -> runPerMonth(def, start, end, fetched, written);
            case PER_PERIOD -> tableFetchers.period(def, start, end, fetched, written);
        }
    }

    // =====================================================================
    // per-stock
    // =====================================================================
    private void runPerStock(TableDef def, IngestJobType jobType, String start, String end, AtomicLong fetched,
                             AtomicLong written, boolean explicitRange) throws Exception {
        // 公告日窗口快速路径：自动解析起点的每日增量改按 ann_date 全市场一次区间拉取
        if (!explicitRange && jobType == IngestJobType.INCR && def.columns().contains("ann_date")) {
            runAnnWindowIncr(def, end, fetched, written);
            return;
        }
        List<String> codes = codeResolver.resolve(def);
        if (codes.isEmpty()) {
            log.warn("per-stock 作业 {} 无股票清单可拉（stock_basic 为空？）", def.tableName());
            return;
        }
        int concurrency = Math.max(1, props.getPerStockConcurrency());
        ConcurrentLinkedQueue<Exception> errors = new ConcurrentLinkedQueue<>();
        if (concurrency == 1) {
            // 单线程顺序执行（测试/低并发场景），便于确定性断言与调试
            for (String code : codes) {
                processStockSafely(def, code, start, end, fetched, written, errors);
            }
        } else {
            Semaphore semaphore = new Semaphore(concurrency);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>(codes.size());
                for (String code : codes) {
                    futures.add(executor.submit(() -> {
                        try {
                            semaphore.acquire();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                        try {
                            processStockSafely(def, code, start, end, fetched, written, errors);
                        } finally {
                            semaphore.release();
                        }
                    }));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            }
        }
        afterPerStock(def, errors);
    }

    /** 单股失败只记录不中断（其余股票继续拉），作业完整性由 {@link #afterPerStock} 统一裁决。 */
    private void processStockSafely(TableDef def, String code, String start, String end, AtomicLong fetched,
                                    AtomicLong written, ConcurrentLinkedQueue<Exception> errors) {
        try {
            processStock(def, code, start, end, fetched, written);
        } catch (Exception e) {
            errors.add(e);
            log.warn("per-stock 单股失败（记录后继续）table={} ts_code={}: {}", def.tableName(), code,
                    e.getMessage());
        }
    }

    /** 任何单股失败都代表全表作业不完整，不能因其它股票有数据就标 SUCCESS。 */
    private void afterPerStock(TableDef def, ConcurrentLinkedQueue<Exception> errors) throws Exception {
        if (!errors.isEmpty()) {
            log.warn("per-stock 作业 {} 有 {} 只股票失败，首条错误: {}", def.tableName(), errors.size(),
                    errors.peek().getMessage());
            throw errors.peek();
        }
    }

    /**
     * 公告日窗口增量：按 {@code ann_date ∈ [MAX(ann_date), today]} 全市场一次区间拉取（手册允许的
     * 「按公告日逐日全市场」模式）。逐股票增量对 5925 只股票每表每天烧 5000+ 次调用（限流下约 1 小时/表），
     * 财务/股东公告本身按公告日出现，更正公告以更新的 ann_date 入窗口，天然覆盖；调用数降到个位数。
     */
    private void runAnnWindowIncr(TableDef def, String end, AtomicLong fetched, AtomicLong written) {
        String annStart = tushareTableMapper.maxValue(def.tableName(), "ann_date");
        Map<String, Object> params = new LinkedHashMap<>();
        if (annStart != null && !annStart.isBlank()) {
            params.put("start_date", annStart);
        }
        params.put("end_date", end);
        List<Map<String, Object>> rows = pager.fetchAll(def, params, fetched);
        if (rows.isEmpty()) {
            return;
        }
        if (def.dedupKeepLatestAnnDate()) {
            rows = FinancialRowDedup.keepLatestAnnDate(rows);
        }
        written.addAndGet(writer.writeByMode(def, rows));
    }

    private void processStock(TableDef def, String code, String start, String end, AtomicLong fetched,
                              AtomicLong written) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(def.paramName(), code);
        if (!def.noDateParams()) {
            params.put("start_date", start);
            params.put("end_date", end);
        }
        List<Map<String, Object>> rows = pager.fetchAll(def, params, fetched);
        if (rows.isEmpty()) {
            // 上游空结果也要清掉该股票的旧块，否则更正/撤回后旧数据会永久残留
            writer.deleteBlock(def, Map.of(def.paramName(), code));
            return;
        }
        if (def.dedupKeepLatestAnnDate()) {
            rows = FinancialRowDedup.keepLatestAnnDate(rows);
        }
        written.addAndGet(writer.writeByMode(def, rows));
    }

    // =====================================================================
    // per-trade-date
    // =====================================================================
    private void runPerTradeDate(TableDef def, String start, String end, AtomicLong fetched,
                                 AtomicLong written) throws Exception {
        List<String> tradeDates = resolveTradeDates(start, end);
        if (tradeDates.isEmpty()) {
            log.warn("按交易日作业 {} 区间 {}~{} 无交易日", def.tableName(), start, end);
            return;
        }
        for (String tradeDate : tradeDates) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("trade_date", tradeDate);
            if (def.writeMode() == WriteMode.BLOCK_DELETE_INSERT) {
                List<Map<String, Object>> dayRows = pager.fetchAll(def, params, fetched);
                if (!dayRows.isEmpty()) {
                    written.addAndGet(writer.writeByMode(def, dayRows));
                } else {
                    // 当日龙虎榜等为空时必须清除旧块，不能把「上游已清空」误当「无需更新」
                    writer.deleteBlock(def, Map.of("trade_date", tradeDate));
                }
            } else {
                pager.forEachPage(def, params, fetched, page -> written.addAndGet(writer.writeUpsert(def, page)));
            }
        }
    }

    // =====================================================================
    // per-month 窗口（单窗口拉取在 TableFetchers.monthWindow）
    // =====================================================================
    private void runPerMonth(TableDef def, String start, String end, AtomicLong fetched, AtomicLong written) {
        for (YearMonth month : DateWindows.monthsBetween(start, end)) {
            if (def.monthSlicesOffsetGuard()) {
                // stk_limit：单月行数（股数×交易日）超 Tushare offset≤100000 上限，按小片拉取；
                // share_float 注册 monthSliceDays=1（2023-11 起解禁量暴涨，单日峰值 ~3.8 万行，8 天切片仍会超限）
                for (LocalDate[] slice : DateWindows.monthSlices(month, def.monthSliceDays())) {
                    tableFetchers.monthWindow(def, slice[0], slice[1], fetched, written);
                }
                continue;
            }
            tableFetchers.monthWindow(def, month.atDay(1), month.atEndOfMonth(), fetched, written);
        }
    }

    // =====================================================================
    // 日期/代码来源解析
    // =====================================================================
    private String resolveStart(TableDef def, IngestJobType jobType, String explicitStart) {
        if (explicitStart != null && !explicitStart.isBlank()) {
            return explicitStart;
        }
        if (jobType.isFullRange()) {
            return props.getFullStartDate();
        }
        String latest = latestBusinessDate(def);
        if (latest != null && !latest.isBlank()) {
            return latest;
        }
        return DateWindows.format(LocalDate.now(clock).minusDays(Math.max(1, props.getIncrementalFallbackDays())));
    }

    private String latestBusinessDate(TableDef def) {
        String column = def.latestDateColumn();
        if (column == null || column.isBlank()) {
            return null;
        }
        return tushareTableMapper.maxValue(def.tableName(), column);
    }

    private List<String> resolveTradeDates(String start, String end) {
        List<String> dates = tushareLookupMapper.selectSseOpenTradeDates(start, end);
        if (dates.isEmpty()) {
            dates = tushareLookupMapper.selectAnyOpenTradeDates(start, end);
        }
        if (dates.isEmpty()) {
            log.warn("trade_cal 无 {}~{} 交易日数据，回退为单日 {}", start, end, end);
            dates = List.of(end);
        }
        return dates;
    }

    private String today() {
        return DateWindows.format(LocalDate.now(clock));
    }
}
