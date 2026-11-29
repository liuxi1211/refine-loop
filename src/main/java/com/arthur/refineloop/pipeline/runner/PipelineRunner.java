package com.arthur.refineloop.pipeline.runner;

import com.arthur.refineloop.capability.runtime.FactStore;
import com.arthur.refineloop.capability.runtime.UnitRegistry;
import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.ComputeUnit;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.common.util.JsonUtils;
import com.arthur.refineloop.data.entity.PipelineRunEntity;
import com.arthur.refineloop.data.entity.PipelineTriggerEntity;
import com.arthur.refineloop.pipeline.PipelineErrorCode;
import com.arthur.refineloop.pipeline.dsl.GateResult;
import com.arthur.refineloop.pipeline.dsl.PipelineDefinition;
import com.arthur.refineloop.pipeline.dsl.StageDefinition;
import com.arthur.refineloop.pipeline.dsl.StageGate;
import com.arthur.refineloop.pipeline.dsl.StageType;
import com.arthur.refineloop.pipeline.dsl.StageUnitSpec;
import com.arthur.refineloop.pipeline.run.PipelineRunItemStore;
import com.arthur.refineloop.pipeline.run.PipelineRunStore;
import com.arthur.refineloop.pipeline.run.RunItemStatus;
import com.arthur.refineloop.pipeline.run.RunStatus;
import com.arthur.refineloop.pipeline.trigger.PipelineTriggerStore;
import com.arthur.refineloop.pipeline.trigger.TriggerType;
import com.arthur.refineloop.config.PipelineProperties;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 流水线唯一解释器：DSL 只是声明，所有流水线的阶段语义、池推导、失败语义与进度上报都在这里。
 *
 * <p><b>失败语义</b>（架构 §4.3）：
 * <ul>
 *   <li>整线级——S0 门禁不达标：run 置 RETRY_WAIT + 写 30 分钟延迟 RETRY 触发（不占线程睡眠），
 *       超 22:00 截止仍不达标 → FAILED + error 日志告警；总时长超上限（不含 S0 等待窗口）→ FAILED；</li>
 *   <li>标的级——单标的存档/执行失败只记 run_item FAILED，其余标的继续。</li>
 * </ul>
 *
 * <p><b>互斥</b>：同 pipeline_id 至多一个 RUNNING run，重复触发直接拒绝（5001）。
 * <p><b>续跑</b>：RETRY 触发 payload 携带 runId 时复用原 run（RETRY_WAIT/INTERRUPTED → RUNNING），
 * per-stock 阶段按 run_item DONE 跳过已完成标的；S0 等待窗口不计入 2h 上限（每段执行重置 started_at）。
 */
@Slf4j
public class PipelineRunner {

    private final PipelineRegistry pipelineRegistry;
    private final UnitRegistry unitRegistry;
    private final PipelineRunStore runStore;
    private final PipelineRunItemStore itemStore;
    private final PipelineTriggerStore triggerStore;
    private final FactStore factStore;
    private final PoolManager poolManager;
    private final PerStockExecutor perStockExecutor;
    private final PipelineProperties properties;
    private final Clock clock;
    private final ExecutorService runExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public PipelineRunner(PipelineRegistry pipelineRegistry,
                          UnitRegistry unitRegistry,
                          PipelineRunStore runStore,
                          PipelineRunItemStore itemStore,
                          PipelineTriggerStore triggerStore,
                          FactStore factStore,
                          PoolManager poolManager,
                          PerStockExecutor perStockExecutor,
                          PipelineProperties properties,
                          Clock clock) {
        this.pipelineRegistry = pipelineRegistry;
        this.unitRegistry = unitRegistry;
        this.runStore = runStore;
        this.itemStore = itemStore;
        this.triggerStore = triggerStore;
        this.factStore = factStore;
        this.poolManager = poolManager;
        this.perStockExecutor = perStockExecutor;
        this.properties = properties;
        this.clock = clock;
    }

    // ================================================================ 触发入口

    /** 触发一次新运行（异步执行）；同流水线已有 RUNNING 运行时拒绝。 */
    public PipelineRunEntity trigger(String pipelineId, String tradeDate, TriggerType triggerType) {
        PipelineDefinition definition = pipelineRegistry.require(pipelineId);
        PipelineRunEntity running = runStore.findRunningByPipelineId(pipelineId);
        if (running != null) {
            throw ApiException.conflict("流水线 " + pipelineId + " 已有运行中的编排 runId="
                    + running.getRunId() + "，拒绝重复触发");
        }
        String date = tradeDate == null ? poolManager.latestOpenTradeDate(today()) : tradeDate;
        PipelineRunEntity run = runStore.create(pipelineId, date, triggerType,
                poolManager.universe().size());
        log.info("[pipeline] 触发运行 {}（{}，{} 个阶段，tradeDate={}）",
                run.getRunId(), definition.name(), definition.stages().size(), date);
        submit(run);
        return run;
    }

    /** 续跑一个中断/等待中的运行（RETRY 触发入口）；终态运行拒绝。 */
    public PipelineRunEntity resume(String runId) {
        PipelineRunEntity run = runStore.requireByRunId(runId);
        RunStatus status = RunStatus.valueOf(run.getStatus());
        if (status == RunStatus.SUCCESS || status == RunStatus.FAILED) {
            throw ApiException.conflict("运行已是终态，拒绝续跑：" + runId + "（" + status + "）");
        }
        PipelineRunEntity running = runStore.findRunningByPipelineId(run.getPipelineId());
        if (running != null && !running.getRunId().equals(runId)) {
            throw ApiException.of(PipelineErrorCode.RUN_CONFLICT,
                    "流水线 " + run.getPipelineId() + " 已有运行中的编排，拒绝续跑 " + runId);
        }
        submit(run);
        return run;
    }

    /** 消费一条触发：RETRY 触发带 runId 走续跑，否则触发新运行。 */
    public void consumeTrigger(PipelineTriggerEntity trigger) {
        TriggerType type = TriggerType.valueOf(trigger.getTriggerType());
        Map<String, Object> payload = triggerStore.parsePayload(trigger);
        Object runId = payload.get("runId");
        if (type == TriggerType.RETRY && runId != null) {
            resume(String.valueOf(runId));
            return;
        }
        String tradeDate = payload.get("tradeDate") == null ? null : String.valueOf(payload.get("tradeDate"));
        trigger(trigger.getPipelineId(), tradeDate, type);
    }

    /** 同步执行（测试/CLI 用）：不经过异步提交与互斥检查。 */
    public void executeSync(String runId) {
        execute(runStore.requireByRunId(runId));
    }

    private void submit(PipelineRunEntity run) {
        CompletableFuture.runAsync(() -> execute(run), runExecutor).exceptionally(ex -> {
            log.error("[pipeline] 运行执行异常退出 runId={}", run.getRunId(), ex);
            return null;
        });
    }

    // ================================================================ 执行状态机

    private void execute(PipelineRunEntity run) {
        try {
            run.setStartedAt(DateTimes.now(clock));
            runStore.markStatus(run, RunStatus.RUNNING);
            PipelineDefinition definition = pipelineRegistry.require(run.getPipelineId());
            List<PoolManager.PoolSnapshot> snapshots = new ArrayList<>();
            StockPool pool = null;
            for (StageDefinition stage : definition.stages()) {
                if (stage.isGate()) {
                    GateStep step = handleGate(run, definition, stage);
                    if (step == GateStep.STOPPED) {
                        return;
                    }
                    continue;
                }
                pool = executeStage(run, definition, stage, pool, snapshots);
                if (exceededDeadline(run)) {
                    runStore.markStatus(run, RunStatus.FAILED,
                            "流水线总时长超过 " + properties.getMaxDurationMinutes() + " 分钟上限");
                    return;
                }
            }
            finish(run);
        } catch (RuntimeException e) {
            log.error("[pipeline] 运行失败 runId={}", run.getRunId(), e);
            runStore.markStatus(run, RunStatus.FAILED, e.getMessage());
        }
    }

    private GateStep handleGate(PipelineRunEntity run, PipelineDefinition definition,
                                StageDefinition stage) {
        StageGate gate = stage.gate();
        GateResult result = gate.check(new StageGate.GateContext(
                definition.pipelineId(), run.getRunId(), run.getTradeDate()));
        if (result.passed()) {
            return GateStep.CONTINUE;
        }
        String reasons = String.join("; ", result.reasons());
        if (isBeforeDailyDeadline()) {
            LocalDateTime retryAt = DateTimes.now(clock).plusMinutes(properties.getRetryDelayMinutes());
            runStore.markStatus(run, RunStatus.RETRY_WAIT, "S0 门禁不达标：" + reasons, retryAt);
            triggerStore.enqueue(TriggerType.RETRY, run.getPipelineId(),
                    Map.of("runId", run.getRunId()), retryAt);
            return GateStep.STOPPED;
        }
        // 超过当日截止仍不达标：挂起告警（error 日志，无人值守场景由值班/心跳简报兜底）
        log.error("[pipeline] S0 门禁超过当日截止 {} 仍不达标，运行终态 FAILED runId={} reasons={}",
                properties.getDailyDeadline(), run.getRunId(), reasons);
        runStore.markStatus(run, RunStatus.FAILED, "S0 门禁超截止仍不达标：" + reasons);
        return GateStep.STOPPED;
    }

    private StockPool executeStage(PipelineRunEntity run, PipelineDefinition definition,
                                   StageDefinition stage, StockPool input,
                                   List<PoolManager.PoolSnapshot> snapshots) {
        StockPool pool = input == null ? poolManager.universe() : input;
        if (stage.type() == StageType.PER_STOCK_PARALLEL) {
            perStockExecutor.execute(stage, definition, run, pool);
            recordPoolSnapshot(snapshots, poolManager.derive(stage, pool, List.of()));
            persistProgress(run, snapshots, stage);
            log.info("[pipeline] 阶段完成 runId={} stage={} type={} 标的={}",
                    run.getRunId(), stage.stageId(), stage.type(), pool.size());
            return pool;
        }
        List<FactResult> facts = runBatchUnits(run, stage, pool);
        PoolManager.Derivation derivation = poolManager.derive(stage, pool, facts);
        recordPoolSnapshot(snapshots, derivation);
        persistProgress(run, snapshots, stage);
        log.info("[pipeline] 阶段完成 runId={} stage={} type={} 输入={} 输出={}",
                run.getRunId(), stage.stageId(), stage.type(), pool.size(), derivation.pool().size());
        return derivation.pool();
    }

    private void recordPoolSnapshot(List<PoolManager.PoolSnapshot> snapshots,
                                    PoolManager.Derivation derivation) {
        snapshots.add(derivation.snapshot());
    }

    /** 池级批量阶段：单元级并行（每个单元一次执行处理整个池），单元内分页读数由单元自己负责。 */
    private List<FactResult> runBatchUnits(PipelineRunEntity run, StageDefinition stage, StockPool pool) {
        List<CompletableFuture<List<FactResult>>> futures = stage.units().stream()
                .map(spec -> CompletableFuture.supplyAsync(
                        () -> runBatchUnit(run, stage, spec, pool), runExecutor))
                .toList();
        List<FactResult> facts = new ArrayList<>();
        for (CompletableFuture<List<FactResult>> future : futures) {
            facts.addAll(future.join());
        }
        return facts;
    }

    private List<FactResult> runBatchUnit(PipelineRunEntity run, StageDefinition stage,
                                          StageUnitSpec spec, StockPool pool) {
        long start = System.currentTimeMillis();
        UnitRegistry.Entry entry = unitRegistry.require(spec.unitId());
        BatchFactResult batch = ((ComputeUnit) entry.instance())
                .computeBatch(new FactContext(run.getTradeDate(), run.getRunId()), pool);
        List<FactResult> facts = batch.facts();
        factStore.saveAll(run.getRunId(), run.getTradeDate(), facts);
        log.info("[pipeline] 批量单元完成 runId={} stage={} unit={} 池={} 事实={}",
                run.getRunId(), stage.stageId(), spec.unitId(), pool.size(), facts.size());
        for (String tsCode : pool.tsCodes()) {
            itemStore.save(run.getRunId(), stage.stageId(), tsCode, spec.unitId(),
                    RunItemStatus.DONE, null, false, System.currentTimeMillis() - start, null);
        }
        return facts;
    }

    private void persistProgress(PipelineRunEntity run, List<PoolManager.PoolSnapshot> snapshots,
                                 StageDefinition stage) {
        Map<String, Object> poolMeta = new LinkedHashMap<>();
        for (PoolManager.PoolSnapshot snapshot : snapshots) {
            poolMeta.put(snapshot.stageId(), snapshot.toMap());
        }
        runStore.updateProgress(run,
                (int) itemStore.countByStatus(run.getRunId(), RunItemStatus.DONE),
                (int) itemStore.countByStatus(run.getRunId(), RunItemStatus.FAILED),
                JsonUtils.toJson(poolMeta));
    }

    private void finish(PipelineRunEntity run) {
        runStore.markStatus(run, RunStatus.SUCCESS);
        log.info("[pipeline] 运行完成 runId={} success={} failed={}",
                run.getRunId(), run.getItemSuccess(), run.getItemFailed());
    }

    private boolean exceededDeadline(PipelineRunEntity run) {
        if (run.getStartedAt() == null) {
            return false;
        }
        return Duration.between(run.getStartedAt(), DateTimes.now(clock)).toMinutes()
                >= properties.getMaxDurationMinutes();
    }

    private boolean isBeforeDailyDeadline() {
        return DateTimes.now(clock).toLocalTime().isBefore(properties.getDailyDeadline());
    }

    private String today() {
        return DateTimes.now(clock).toLocalDate().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
    }

    private enum GateStep { CONTINUE, STOPPED }
}
