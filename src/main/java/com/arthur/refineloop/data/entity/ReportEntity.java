package com.arthur.refineloop.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 报告层-报告元数据（表 {@code report}，正文在磁盘，T18 落地）。
 *
 * <p>T12 仅由流水线 emitJudgment 写占位元数据行（判断存档要求 {@code report_id NOT NULL}）：
 * 正常判断 status=READY、降级判断 status=DEGRADED、正文与 file_path 为空，T18 报告模块落地后改为真实归档。
 *
 * <p>不继承 {@link BaseEntity}：该表无 {@code updated_at} 列。
 */
@Getter
@Setter
@TableName("report")
public class ReportEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String reportNo;
    private String runId;
    private String tsCode;
    /** 交易日 yyyyMMdd */
    private String tradeDate;
    /** 报告类型（如 P1_REPORT / JUDGMENT_DEGRADED） */
    private String reportType;
    private String title;
    private String filePath;
    /** READY / DEGRADED */
    private String status;
    private LocalDateTime createdAt;
}
