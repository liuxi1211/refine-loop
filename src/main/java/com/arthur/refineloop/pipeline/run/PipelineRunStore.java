package com.arthur.refineloop.pipeline.run;

import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.data.entity.PipelineRunEntity;
import com.arthur.refineloop.data.mapper.PipelineRunMapper;
import com.arthur.refineloop.pipeline.PipelineErrorCode;
import com.arthur.refineloop.pipeline.trigger.TriggerType;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 编排运行的唯一读写口（pipeline_run）。
 *
 * <p>不变量：run_id 由 {@link RunIdGenerator} 分配且唯一；状态流转只经本类，
 * 终态（SUCCESS/FAILED/INTERRUPTED）不可再变更（由调用方保证不重复流转）。
 */
@Slf4j
public class PipelineRunStore {

    private final PipelineRunMapper runMapper;
    private final RunIdGenerator idGenerator;
    private final Clock clock;

    public PipelineRunStore(PipelineRunMapper runMapper, RunIdGenerator idGenerator, Clock clock) {
        this.runMapper = runMapper;
        this.idGenerator = idGenerator;
        this.clock = clock;
    }

    /** 创建一次运行：状态 RUNNING、started_at 即刻。 */
    public PipelineRunEntity create(String pipelineId, String tradeDate, TriggerType triggerType, int itemTotal) {
        PipelineRunEntity entity = new PipelineRunEntity();
        entity.setRunId(idGenerator.next(tradeDate, pipelineId));
        entity.setPipelineId(pipelineId);
        entity.setTradeDate(tradeDate);
        entity.setTriggerType(triggerType.name());
        entity.setStatus(RunStatus.RUNNING.name());
        entity.setItemTotal(itemTotal);
        entity.setItemSuccess(0);
        entity.setItemFailed(0);
        LocalDateTime now = DateTimes.now(clock);
        entity.setStartedAt(now);
        entity.setCreatedAt(now);
        runMapper.insert(entity);
        log.info("[pipeline] 运行创建 runId={} pipeline={} tradeDate={} trigger={}",
                entity.getRunId(), pipelineId, tradeDate, triggerType);
        return entity;
    }

    /** 按 run_id 取运行；不存在抛 5003。 */
    public PipelineRunEntity requireByRunId(String runId) {
        PipelineRunEntity entity = runMapper.selectByRunId(runId);
        if (entity == null) {
            throw ApiException.of(PipelineErrorCode.RUN_NOT_FOUND, "流水线运行不存在：" + runId);
        }
        return entity;
    }

    /** 同流水线的运行中记录；无则返回 null（互斥依据）。 */
    public PipelineRunEntity findRunningByPipelineId(String pipelineId) {
        return runMapper.selectRunningByPipelineId(pipelineId);
    }

    /** 重启恢复扫描：RUNNING / RETRY_WAIT 的运行。 */
    public List<PipelineRunEntity> findInterruptible() {
        return runMapper.selectInterruptible();
    }

    /** 通用状态流转（不带原因）。 */
    public void markStatus(PipelineRunEntity run, RunStatus status) {
        markStatus(run, status, null);
    }

    /**
     * 状态流转 + 可选原因；RETRY_WAIT 需同时给唤醒时间。
     */
    public void markStatus(PipelineRunEntity run, RunStatus status, String errorMsg) {
        markStatus(run, status, errorMsg, null);
    }

    public void markStatus(PipelineRunEntity run, RunStatus status, String errorMsg,
                           LocalDateTime retryWaitUntil) {
        run.setStatus(status.name());
        run.setErrorMsg(truncate(errorMsg));
        run.setRetryWaitUntil(retryWaitUntil);
        if (status == RunStatus.SUCCESS || status == RunStatus.FAILED) {
            run.setFinishedAt(DateTimes.now(clock));
        }
        runMapper.updateById(run);
        log.info("[pipeline] 运行状态流转 runId={} -> {}{}",
                run.getRunId(), status, errorMsg == null ? "" : "（" + errorMsg + "）");
    }

    /** 更新标的级计数器与池快照。 */
    public void updateProgress(PipelineRunEntity run, int itemSuccess, int itemFailed, String poolMetaJson) {
        run.setItemSuccess(itemSuccess);
        run.setItemFailed(itemFailed);
        run.setPoolMeta(poolMetaJson);
        runMapper.updateById(run);
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= 1024 ? message : message.substring(0, 1021) + "...";
    }
}
