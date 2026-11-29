package com.arthur.refineloop.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 流水线层-编排运行（表 {@code pipeline_run}，run_id 唯一）。
 *
 * <p>不继承 {@link BaseEntity}：该表无 {@code updated_at} 列（状态流转直接覆写业务列），
 * 与 {@code IngestLogEntity} 同款历史口径。
 */
@Getter
@Setter
@TableName("pipeline_run")
public class PipelineRunEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String runId;
    /** 流水线 id（P1 等，≤8 位） */
    private String pipelineId;
    /** 交易日 yyyyMMdd */
    private String tradeDate;
    /** SCHEDULED / MANUAL / RETRY */
    private String triggerType;
    /** PENDING / RUNNING / SUCCESS / FAILED / RETRY_WAIT / INTERRUPTED */
    private String status;
    /** RETRY_WAIT 的唤醒时间（S0 门禁重试窗口） */
    private LocalDateTime retryWaitUntil;
    private Integer itemTotal;
    private Integer itemSuccess;
    private Integer itemFailed;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private String errorMsg;
    /** 池收缩过程快照（JSON：阶段 → 池名/进/出/留） */
    private String poolMeta;
    private LocalDateTime createdAt;
}
