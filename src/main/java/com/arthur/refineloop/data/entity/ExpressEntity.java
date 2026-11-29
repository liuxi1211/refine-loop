package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 业绩快报投影（表 {@code express}）：{@code calc_growth_screen} 的披露口径。
 *
 * <p>{@code yoyNetProfit} 为快报净利同比（%）。不用于写入。
 */
@Getter
@Setter
public class ExpressEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 公告日期 {@code yyyyMMdd}。 */
    private String annDate;

    /** 快报报告期 {@code yyyyMMdd}。 */
    private String endDate;

    /** 净利润同比（%）。 */
    private BigDecimal yoyNetProfit;
}
