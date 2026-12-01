package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 资产负债表投影（表 {@code balancesheet}）：{@code interpret_fundamental_quality} 的
 * 流动性风险口径（流动比率 = 流动资产 / 流动负债）。
 *
 * <p>固定 {@code report_type='1'}（合并报表）——该表按 {@code (ts_code, end_date, report_type)}
 * 幂等，混入单季/调整表会重复计数。金额单位 = 元。不用于写入。
 */
@Getter
@Setter
public class BalancesheetEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 报告期 {@code yyyyMMdd}。 */
    private String endDate;

    /** 流动资产合计（元）。 */
    private BigDecimal totalCurAssets;

    /** 流动负债合计（元）。 */
    private BigDecimal totalCurLiab;
}
