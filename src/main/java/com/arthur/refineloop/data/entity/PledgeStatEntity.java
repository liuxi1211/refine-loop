package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 股权质押统计投影（表 {@code pledge_stat}）：{@code screen_financial_redflag} 的质押比例口径。
 *
 * <p>{@code pledgeRatio} 为质押比例（%，Tushare 原始口径）。不用于写入。
 */
@Getter
@Setter
public class PledgeStatEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 统计截止日（报告期）{@code yyyyMMdd}。 */
    private String endDate;

    /** 质押比例（%）。 */
    private BigDecimal pledgeRatio;
}
