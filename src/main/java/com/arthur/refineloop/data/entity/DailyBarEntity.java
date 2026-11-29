package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 日线行情投影（表 {@code daily}，{@code LEFT JOIN adj_factor}）。
 *
 * <p>与 {@link DailyBasicEntity} 同为「能力单元只读投影」：完整列契约由
 * {@code TushareTableRegistry} 与 {@code db/schema.sql} 维护，这里只映射
 * T13 计算单元（{@code calc_key_levels}/{@code calc_trend_strength}/
 * {@code screen_universe_baseline}）需要的列。不用于写入。
 *
 * <p>单位口径（见 {@code db/schema.sql} 列注释）：价格为元，{@code amount} 为<b>千元</b>，
 * {@code adjFactor} 为复权因子（LEFT JOIN，缺行时为 null——后复权价由使用方
 * {@code close × adjFactor} 自行计算并显式处理缺失）。
 */
@Getter
@Setter
public class DailyBarEntity {

    /** 股票代码，如 {@code 000001.SZ}。 */
    private String tsCode;

    /** 交易日 {@code yyyyMMdd}。 */
    private String tradeDate;

    /** 开盘价（元）。 */
    private BigDecimal open;

    /** 最高价（元）。 */
    private BigDecimal high;

    /** 最低价（元）。 */
    private BigDecimal low;

    /** 收盘价（元，不复权口径）。 */
    private BigDecimal close;

    /** 昨收价（元）；TR/ATR 计算需要。 */
    private BigDecimal preClose;

    /** 成交额（千元）。 */
    private BigDecimal amount;

    /** 复权因子；{@code daily} 有行而 {@code adj_factor} 缺行时为 null。 */
    private BigDecimal adjFactor;
}
