package com.arthur.refineloop.tushare.ingest.service;

import com.arthur.refineloop.tushare.ingest.model.TableDef;
import com.arthur.refineloop.tushare.ingest.model.WriteMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 表级特殊拉取行为（ONE_SHOT / PER_PERIOD / suspend_d 月窗口）的<b>唯一收口</b>。
 *
 * <p>注册表 options 只能表达「参数与标记」，表达不了过程逻辑（按 L1 行业循环、周五回补前一天、
 * suspend_d 超限降级 per-stock 等）；本类就是这些「表名 → 行为」映射的唯一归属地——
 * 新增特殊表只改这里 + 注册表，不再散落进策略执行器。通用策略流程（分页、切片、写入模式、重试）
 * 仍归 {@link IngestJobService} 与 {@link TablePageFetcher}。
 *
 * <p>纯类，由 {@link IngestJobService} 手工装配。
 */
public class TableFetchers {

    private static final Logger log = LoggerFactory.getLogger(TableFetchers.class);

    /** 申万行业分类 API 的 src 参数缺省值（注册表 paramSrc 选项同步）。 */
    private static final String SW_SRC_DEFAULT = "SW2021";

    private final TablePageFetcher pager;
    private final IngestTableWriter writer;
    private final StockCodeResolver codeResolver;
    private final Clock clock;

    public TableFetchers(TablePageFetcher pager, IngestTableWriter writer, StockCodeResolver codeResolver,
                         Clock clock) {
        this.pager = pager;
        this.writer = writer;
        this.codeResolver = codeResolver;
        this.clock = clock;
    }

    // =====================================================================
    // ONE_SHOT：一次性全量
    // =====================================================================

    /** 一次性全量拉取（顺序 = 注册表 strategy=ONE_SHOT 的表集合）。 */
    public void oneShot(TableDef def, String start, String end, AtomicLong fetched, AtomicLong written) {
        switch (def.tableName()) {
            case "stock_basic" -> {
                // L/D/P 三态循环：在市 + 退市 + 暂停上市都要进维表
                List<Map<String, Object>> all = new ArrayList<>();
                for (String status : def.stockStatuses()) {
                    all.addAll(pager.fetchAll(def, Map.of("list_status", status), fetched));
                }
                written.addAndGet(writer.replaceAll(def, all));
            }
            case "trade_cal" -> {
                for (String exchange : def.exchanges()) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("exchange", exchange);
                    params.put("start_date", start);
                    params.put("end_date", end);
                    pager.forEachPage(def, params, fetched,
                            page -> written.addAndGet(writer.writeUpsert(def, page)));
                }
            }
            case "index_basic" -> {
                List<Map<String, Object>> all = pager.fetchAll(def, Map.of(), fetched);
                written.addAndGet(writer.replaceAll(def, all));
            }
            case "sw_industry" -> {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("src", def.paramSrc().orElseThrow(() ->
                        new IllegalArgumentException("sw_industry 必须注册 paramSrc 选项")));
                List<Map<String, Object>> all = pager.fetchAll(def, params, fetched);
                written.addAndGet(writer.replaceAll(def, all));
            }
            case "sw_industry_member" -> {
                // 实测：src=SW2021 返回 0 行，必须按 L1 行业 index_code 循环拉取；全量替换策略
                List<String> l1Codes = codeResolver.l1IndustryCodes();
                if (l1Codes.isEmpty()) {
                    log.warn("sw_industry_member：sw_industry 无 L1 行业代码，跳过（请先跑 sw_industry）");
                }
                List<Map<String, Object>> all = new ArrayList<>();
                for (String code : l1Codes) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("index_code", code);
                    all.addAll(pager.fetchAll(def, params, fetched));
                }
                written.addAndGet(writer.replaceAll(def, all));
            }
            default -> throw new IllegalArgumentException("未实现的一次性全量接口: " + def.tableName());
        }
    }

    // =====================================================================
    // PER_PERIOD：按期/公告日
    // =====================================================================

    /** 按期/公告日拉取（季度末/周五/近 90 天窗口/指数年度切片）。 */
    public void period(TableDef def, String start, String end, AtomicLong fetched, AtomicLong written) {
        switch (def.tableName()) {
            case "disclosure_date" -> {
                for (String quarterEnd : DateWindows.quarterEnds(start, end)) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("end_date", quarterEnd);
                    pager.forEachPage(def, params, fetched, page -> written.addAndGet(writer.writeUpsert(def, page)));
                }
            }
            case "pledge_stat" -> {
                for (String friday : DateWindows.fridays(start, end)) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("end_date", friday);
                    List<Map<String, Object>> rows = pager.fetchAll(def, params, fetched);
                    if (rows.isEmpty()) {
                        // 周五无数据时回补前一天（手册 6.4）
                        String prev = LocalDate.parse(friday, DateWindows.fmt()).minusDays(1)
                                .format(DateWindows.fmt());
                        Map<String, Object> prevParams = new LinkedHashMap<>();
                        prevParams.put("end_date", prev);
                        rows = pager.fetchAll(def, prevParams, fetched);
                    }
                    if (!rows.isEmpty()) {
                        written.addAndGet(writer.writeUpsert(def, rows));
                    }
                }
            }
            case "report_rc" -> {
                // 1 次/分钟 + 10 次/天：仅回补近 90 天且只拉 1 页
                String rangeStart = DateWindows.maxDate(start,
                        DateWindows.format(LocalDate.now(clock).minusDays(90)));
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("start_date", rangeStart);
                params.put("end_date", end);
                List<Map<String, Object>> rows = pager.fetchAll(def, params, fetched);
                if (!rows.isEmpty()) {
                    written.addAndGet(writer.writeByMode(def, rows));
                } else {
                    writer.deleteByDateRange(def, "report_date", rangeStart, end);
                }
            }
            case "index_weight" -> {
                for (String indexCode : codeResolver.resolve(def)) {
                    // 000001.SH 等宽基 5 年 ≈ 16 万行，单次全区间分页必超 Tushare offset≤100000，按年切片
                    for (LocalDate[] window : DateWindows.yearSlices(start, end)) {
                        Map<String, Object> params = new LinkedHashMap<>();
                        params.put(def.paramName(), indexCode);
                        params.put("start_date", DateWindows.format(window[0]));
                        params.put("end_date", DateWindows.format(window[1]));
                        List<Map<String, Object>> rows = pager.fetchAll(def, params, fetched);
                        if (!rows.isEmpty()) {
                            written.addAndGet(writer.writeUpsert(def, rows));
                        }
                    }
                }
            }
            default -> throw new IllegalArgumentException("未实现的按期/公告日接口: " + def.tableName());
        }
    }

    // =====================================================================
    // 月窗口（PER_MONTH 的单窗口拉取，suspend_d 特殊降级在此）
    // =====================================================================

    /**
     * 拉取并写入一个日期窗口（整月或小片）的数据：suspend_d 超限降级、删插与普通 upsert 分流。
     */
    public void monthWindow(TableDef def, LocalDate windowStart, LocalDate windowEnd,
                            AtomicLong fetched, AtomicLong written) {
        String start = DateWindows.format(windowStart);
        String end = DateWindows.format(windowEnd);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("start_date", start);
        params.put("end_date", end);
        def.freq().ifPresent(freq -> params.put("freq", freq));
        if ("stock_suspend_d".equals(def.tableName())) {
            suspendMonth(def, params, start, end, fetched, written);
            return;
        }
        if (def.writeMode() == WriteMode.BLOCK_DELETE_INSERT) {
            List<Map<String, Object>> rows = pager.fetchAll(def, params, fetched);
            if (!rows.isEmpty()) {
                written.addAndGet(writer.writeByMode(def, rows));
            } else {
                // 回购等按公告日整块回补：空月也要清除旧块，避免上游更正后旧公告残留
                writer.deleteByDateRange(def, def.latestDateColumn(), start, end);
            }
        } else {
            pager.forEachPage(def, params, fetched, page -> written.addAndGet(writer.writeUpsert(def, page)));
        }
    }

    /** suspend_d：按月拆分；单月 offset 超 10 万时降级为 per-stock（ts_code + 月区间）。 */
    private void suspendMonth(TableDef def, Map<String, Object> monthParams, String monthStart,
                              String monthEnd, AtomicLong fetched, AtomicLong written) {
        TablePageFetcher.PageFetchResult result = pager.fetchWithOffsetLimit(def, monthParams, fetched);
        if (!result.offsetExceeded()) {
            if (!result.rows().isEmpty()) {
                written.addAndGet(writer.writeUpsert(def, result.rows()));
            }
            return;
        }
        log.warn("suspend_d 单月 {} offset 超过上限，降级为 per-stock", monthStart);
        for (String code : codeResolver.resolve(def)) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put(def.paramName(), code);
            params.put("start_date", monthStart);
            params.put("end_date", monthEnd);
            List<Map<String, Object>> rows = pager.fetchAll(def, params, fetched);
            if (!rows.isEmpty()) {
                written.addAndGet(writer.writeUpsert(def, rows));
            }
        }
    }
}
