package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

/**
 * 财务审计意见投影（表 {@code fina_audit}）：{@code screen_financial_redflag} 的审计非标口径。
 *
 * <p>{@code auditResult} 为意见类型全文（如「标准无保留意见」），白名单比对由单元按配置执行。
 * 不用于写入。
 */
@Getter
@Setter
public class FinaAuditEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 报告期 {@code yyyyMMdd}。 */
    private String endDate;

    /** 公告日期 {@code yyyyMMdd}。 */
    private String annDate;

    /** 审计意见（原文全文）。 */
    private String auditResult;
}
