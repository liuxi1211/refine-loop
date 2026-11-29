package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 指数日线投影（表 {@code index_daily}）：{@code calc_trend_strength} 的基准指数序列。
 *
 * <p>指数不做复权（无除权概念），只映射收盘序列。不用于写入。
 */
@Getter
@Setter
public class IndexDailyEntity {

    /** 指数代码，如 {@code 000300.SH}。 */
    private String tsCode;

    /** 交易日 {@code yyyyMMdd}。 */
    private String tradeDate;

    /** 收盘点位。 */
    private BigDecimal close;
}
