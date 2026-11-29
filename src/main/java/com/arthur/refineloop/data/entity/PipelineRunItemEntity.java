package com.arthur.refineloop.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 流水线层-编排内单个标的执行明细（表 {@code pipeline_run_item}）。
 *
 * <p>粒度为一行 = {@code (run_id, stage, ts_code)}；{@code unit_id} 记该标的在该阶段
 * 最后执行/失败的单元。续跑按本表 DONE 状态跳过已完成标的（断点恢复的最小粒度）。
 *
 * <p>不继承 {@link BaseEntity}：该表无 {@code updated_at} 列。
 */
@Getter
@Setter
@TableName("pipeline_run_item")
public class PipelineRunItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String runId;
    private String tsCode;
    private String unitId;
    /** 阶段 id（S0~S5） */
    private String stage;
    /** PENDING / RUNNING / DONE / FAILED / SKIPPED */
    private String status;
    /** 该标的事实/产出的简要摘要（JSON） */
    private String factSummary;
    private Integer degraded;
    private Long durationMs;
    private String errorMsg;
    private LocalDateTime createdAt;
}
