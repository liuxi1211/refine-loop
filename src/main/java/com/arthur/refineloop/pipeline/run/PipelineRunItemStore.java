package com.arthur.refineloop.pipeline.run;

import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.data.entity.PipelineRunItemEntity;
import com.arthur.refineloop.data.mapper.PipelineRunItemMapper;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 标的 × 阶段执行明细的唯一读写口（pipeline_run_item）。
 *
 * <p>粒度：一行 = {@code (run_id, stage, ts_code)}；重复写入按主键更新（断点续跑的幂等基础）。
 */
@Slf4j
public class PipelineRunItemStore {

    private final PipelineRunItemMapper itemMapper;
    private final Clock clock;

    public PipelineRunItemStore(PipelineRunItemMapper itemMapper, Clock clock) {
        this.itemMapper = itemMapper;
        this.clock = clock;
    }

    /** 某阶段已完成的标的集合（续跑跳过依据）。 */
    public Set<String> findDoneTsCodes(String runId, String stage) {
        return itemMapper.selectByRunAndStage(runId, stage).stream()
                .filter(item -> RunItemStatus.DONE.name().equals(item.getStatus()))
                .map(PipelineRunItemEntity::getTsCode)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 写入/更新一条标的明细：存在则更新状态字段，不存在则插入。
     *
     * @param factSummary 事实/产出简要摘要（JSON，可为 null）
     * @param degraded    是否降级产出
     */
    public void save(String runId, String stage, String tsCode, String unitId, RunItemStatus status,
                     String factSummary, boolean degraded, long durationMs, String errorMsg) {
        PipelineRunItemEntity entity = itemMapper.selectByRunAndStageAndTsCode(runId, stage, tsCode);
        boolean isNew = entity == null;
        if (isNew) {
            entity = new PipelineRunItemEntity();
            entity.setRunId(runId);
            entity.setTsCode(tsCode);
            entity.setStage(stage);
            entity.setCreatedAt(DateTimes.now(clock));
        }
        entity.setUnitId(unitId);
        entity.setStatus(status.name());
        entity.setFactSummary(factSummary);
        entity.setDegraded(degraded ? 1 : 0);
        entity.setDurationMs(durationMs);
        entity.setErrorMsg(truncate(errorMsg));
        if (isNew) {
            itemMapper.insert(entity);
        } else {
            itemMapper.updateById(entity);
        }
    }

    /** 某次运行的全部明细（运维排查/测试断言）。 */
    public List<PipelineRunItemEntity> findByRunId(String runId) {
        return itemMapper.selectByRunId(runId);
    }

    /** 某次运行某阶段的全部明细。 */
    public List<PipelineRunItemEntity> findByRunAndStage(String runId, String stage) {
        return itemMapper.selectByRunAndStage(runId, stage);
    }

    /** 统计某次运行的明细状态计数。 */
    public long countByStatus(String runId, RunItemStatus status) {
        return itemMapper.selectByRunId(runId).stream()
                .filter(item -> status.name().equals(item.getStatus()))
                .count();
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= 1024 ? message : message.substring(0, 1021) + "...";
    }
}
