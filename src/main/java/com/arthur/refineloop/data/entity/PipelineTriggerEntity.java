package com.arthur.refineloop.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 流水线层-触发队列（表 {@code pipeline_trigger}，每分钟轮询消费）。
 *
 * <p>不继承 {@link BaseEntity}：该表无 {@code updated_at} 列。
 */
@Getter
@Setter
@TableName("pipeline_trigger")
public class PipelineTriggerEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String triggerId;
    /** SCHEDULED / MANUAL / RETRY */
    private String triggerType;
    private String pipelineId;
    /** 触发参数 JSON（如 RETRY 触发携带 runId） */
    private String payload;
    private LocalDateTime executeAt;
    /** PENDING / CONSUMED / EXPIRED */
    private String status;
    private LocalDateTime consumedAt;
    private LocalDateTime createdAt;
}
