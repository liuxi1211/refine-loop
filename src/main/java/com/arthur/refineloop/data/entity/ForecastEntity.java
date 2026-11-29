package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 业绩预告投影（表 {@code forecast}）：{@code calc_growth_screen} 的披露口径。
 *
 * <p>{@code pChangeMin/Max} 为预告净利同比区间（%，Tushare 原始口径）。不用于写入。
 */
@Getter
@Setter
public class ForecastEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 公告日期 {@code yyyyMMdd}。 */
    private String annDate;

    /** 预告报告期 {@code yyyyMMdd}。 */
    private String endDate;

    /** 预告类型（预增/预减/扭亏等原文）。 */
    private String type;

    /** 预告净利同比下限（%）。 */
    private BigDecimal pChangeMin;

    /** 预告净利同比上限（%）。 */
    private BigDecimal pChangeMax;
}
