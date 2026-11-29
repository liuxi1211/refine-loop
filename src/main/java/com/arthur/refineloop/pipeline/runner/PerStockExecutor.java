package com.arthur.refineloop.pipeline.runner;

import com.arthur.refineloop.capability.runtime.FactStore;
import com.arthur.refineloop.capability.runtime.UnitRegistry;
import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.InterpretResult;
import com.arthur.refineloop.capability.spi.InterpretUnit;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.common.util.JsonUtils;
import com.arthur.refineloop.data.entity.PipelineRunEntity;
import com.arthur.refineloop.pipeline.dsl.PipelineDefinition;
import com.arthur.refineloop.pipeline.dsl.StageDefinition;
import com.arthur.refineloop.pipeline.dsl.StageUnitSpec;
import com.arthur.refineloop.pipeline.run.PipelineRunItemStore;
import com.arthur.refineloop.pipeline.run.RunItemStatus;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/**
 * per-stock 并行阶段执行器：每标的虚拟线程 + Semaphore 限流，阶段内单元串行。
 *
 * <p><b>结构化摘要通道</b>：先跑完的 interpret 单元的结构化摘要可被后续单元的 prompt 消费——
 * 每只标的持有一个 {@link FactBundle.Builder}，单元按声明顺序执行：seal 出只读视图 → interpret →
 * 若判断块含 {@code structured_summary} 则包装为事实放回 builder（同一 Builder 可重复 seal）。
 *
 * <p><b>失败语义</b>：单标的异常只记 run_item FAILED，不中断其余标的（标的级失败）；
 * L3 校验失败不在这里出现——单元模板内部已转机械降级判断，degraded 照常 DONE 存档。
 */
@Slf4j
public class PerStockExecutor {

    /** 结构化摘要通道的判断块键。 */
    public static final String SUMMARY_KEY = "structured_summary";

    private final UnitRegistry unitRegistry;
    private final FactStore factStore;
    private final PipelineRunItemStore itemStore;
    private final JudgmentEmitService judgmentEmitService;
    private final int maxConcurrency;

    public PerStockExecutor(UnitRegistry unitRegistry,
                            FactStore factStore,
                            PipelineRunItemStore itemStore,
                            JudgmentEmitService judgmentEmitService,
                            int maxConcurrency) {
        this.unitRegistry = unitRegistry;
        this.factStore = factStore;
        this.itemStore = itemStore;
        this.judgmentEmitService = judgmentEmitService;
        this.maxConcurrency = maxConcurrency;
    }

    /**
     * 执行一个 per-stock 阶段。
     *
     * @return 阶段产出概要（done/failed 计数，供测试与进度上报）
     */
    public StageOutcome execute(StageDefinition stage, PipelineDefinition definition,
                                PipelineRunEntity run, StockPool pool) {
        Set<String> done = itemStore.findDoneTsCodes(run.getRunId(), stage.stageId());
        List<String> pending = pool.tsCodes().stream().filter(code -> !done.contains(code)).toList();
        log.info("[pipeline] per-stock 阶段开始 stage={} pool={} 跳过已完成={} 待执行={}",
                stage.stageId(), pool.size(), done.size(), pending.size());
        Semaphore semaphore = new Semaphore(Math.min(stage.concurrency(), maxConcurrency));
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Callable<Void>> tasks = pending.stream()
                    .map(tsCode -> (Callable<Void>) () -> {
                        semaphore.acquire();
                        try {
                            executeStock(stage, definition, run, tsCode);
                        } finally {
                            semaphore.release();
                        }
                        return null;
                    })
                    .toList();
            executor.invokeAll(tasks);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("per-stock 阶段被中断：" + stage.stageId(), e);
        } finally {
            executor.shutdownNow();
        }
        return StageOutcome.of(itemStore, run.getRunId(), stage.stageId());
    }

    private void executeStock(StageDefinition stage, PipelineDefinition definition,
                              PipelineRunEntity run, String tsCode) {
        long start = System.currentTimeMillis();
        String runId = run.getRunId();
        String lastUnitId = null;
        try {
            FactBundle.Builder builder = FactBundle.builder(tsCode, run.getTradeDate(), runId)
                    .putAll(factStore.findByTradeDateAndTsCode(runId, run.getTradeDate(), tsCode));
            boolean degraded = false;
            for (StageUnitSpec spec : stage.units()) {
                lastUnitId = spec.unitId();
                InterpretResult result = interpretOnce(spec, builder, runId, tsCode);
                degraded = result.degraded();
                if (spec.emitsJudgment()) {
                    judgmentEmitService.emit(definition, runId, builder.seal(), result);
                }
            }
            itemStore.save(runId, stage.stageId(), tsCode, lastUnitId, RunItemStatus.DONE,
                    factSummary(run, tsCode), degraded,
                    System.currentTimeMillis() - start, null);
        } catch (RuntimeException e) {
            log.warn("[pipeline] 标的级失败 stage={} stock={} unit={} msg={}",
                    stage.stageId(), tsCode, lastUnitId, e.getMessage());
            itemStore.save(runId, stage.stageId(), tsCode, lastUnitId, RunItemStatus.FAILED,
                    null, false, System.currentTimeMillis() - start, e.getMessage());
        }
    }

    private InterpretResult interpretOnce(StageUnitSpec spec, FactBundle.Builder builder,
                                          String runId, String tsCode) {
        UnitRegistry.Entry entry = unitRegistry.require(spec.unitId());
        FactBundle view = builder.seal();
        InterpretResult result = ((InterpretUnit) entry.instance()).interpret(view);
        putStructuredSummary(builder, entry, result, tsCode);
        log.debug("[pipeline] interpret 完成 runId={} unit={} stock={} degraded={}",
                runId, spec.unitId(), tsCode, result.degraded());
        return result;
    }

    /** 结构化摘要通道：后续单元可消费先跑完单元的摘要（包装为事实放回 builder）。 */
    private void putStructuredSummary(FactBundle.Builder builder, UnitRegistry.Entry entry,
                                      InterpretResult result, String tsCode) {
        Object summary = result.judgmentBlock().get(SUMMARY_KEY);
        if (!(summary instanceof Map<?, ?> summaryMap) || summaryMap.isEmpty()) {
            return;
        }
        builder.put(new FactResult(tsCode, entry.unitId(), entry.version(),
                entry.version(), FactDataStatus.COMPLETE, copyOf(summaryMap), List.of()));
    }

    private Map<String, Object> copyOf(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return copy;
    }

    private String factSummary(PipelineRunEntity run, String tsCode) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("runId", run.getRunId());
        summary.put("tradeDate", run.getTradeDate());
        summary.put("tsCode", tsCode);
        return JsonUtils.toJson(summary);
    }

    /** 阶段产出概要（按阶段统计，非整 run）。 */
    public record StageOutcome(int done, int failed) {

        static StageOutcome of(PipelineRunItemStore itemStore, String runId, String stageId) {
            List<com.arthur.refineloop.data.entity.PipelineRunItemEntity> items =
                    itemStore.findByRunAndStage(runId, stageId);
            int done = 0;
            int failed = 0;
            for (var item : items) {
                if (RunItemStatus.DONE.name().equals(item.getStatus())) {
                    done++;
                } else if (RunItemStatus.FAILED.name().equals(item.getStatus())) {
                    failed++;
                }
            }
            return new StageOutcome(done, failed);
        }
    }
}
