package com.arthur.refineloop.pipeline.trigger;

import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.common.util.JsonUtils;
import com.arthur.refineloop.data.entity.PipelineTriggerEntity;
import com.arthur.refineloop.data.mapper.PipelineTriggerMapper;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 触发队列的唯一读写口（pipeline_trigger）。
 *
 * <p>延迟重试（S0 不达标 → 30 分钟后唤醒）通过写入未来 {@code execute_at} 的 PENDING 触发实现；
 * 消费用乐观认领（PENDING → CONSUMED），重复轮询不会重复触发。
 */
@Slf4j
public class PipelineTriggerStore {

    private final PipelineTriggerMapper triggerMapper;
    private final Clock clock;

    public PipelineTriggerStore(PipelineTriggerMapper triggerMapper, Clock clock) {
        this.triggerMapper = triggerMapper;
        this.clock = clock;
    }

    /**
     * 写入一条触发。
     *
     * @param payload   触发参数（RETRY 触发携带 runId；可为 null）
     * @param executeAt 到期执行时间
     */
    public PipelineTriggerEntity enqueue(TriggerType type, String pipelineId,
                                         Map<String, Object> payload, LocalDateTime executeAt) {
        PipelineTriggerEntity entity = new PipelineTriggerEntity();
        entity.setTriggerId("T-" + UUID.randomUUID());
        entity.setTriggerType(type.name());
        entity.setPipelineId(pipelineId);
        entity.setPayload(payload == null || payload.isEmpty() ? null : JsonUtils.toJson(payload));
        entity.setExecuteAt(executeAt);
        entity.setStatus(TriggerStatus.PENDING.name());
        entity.setCreatedAt(DateTimes.now(clock));
        triggerMapper.insert(entity);
        log.info("[pipeline] 触发入队 triggerId={} type={} pipeline={} executeAt={}",
                entity.getTriggerId(), type, pipelineId, executeAt);
        return entity;
    }

    /** 拉取到期触发并认领（乐观更新，认领失败的记录跳过）。 */
    public List<PipelineTriggerEntity> consumeDue(LocalDateTime now, int limit) {
        List<PipelineTriggerEntity> claimed = new ArrayList<>();
        for (PipelineTriggerEntity entity : triggerMapper.selectDue(now, limit)) {
            if (triggerMapper.claim(entity.getId(), DateTimes.now(clock)) > 0) {
                claimed.add(entity);
            }
        }
        if (!claimed.isEmpty()) {
            log.info("[pipeline] 认领到期触发 {} 条", claimed.size());
        }
        return claimed;
    }

    /** 解析触发 payload（JSON 对象）。 */
    public Map<String, Object> parsePayload(PipelineTriggerEntity entity) {
        if (entity.getPayload() == null || entity.getPayload().isBlank()) {
            return Map.of();
        }
        return JsonUtils.parseMap(entity.getPayload());
    }
}
