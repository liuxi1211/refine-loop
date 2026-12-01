package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 财务指标投影（表 {@code fina_indicator}）：{@code calc_growth_screen} 与
 * {@code screen_financial_redflag} 的增长/亏损口径。
 *
 * <p>单位口径：{@code roe} 为 %，{@code or_yoy}/{@code dt_netprofit_yoy} 为同比 %。
 * 注意镜像列<b>没有</b>「扣非净利绝对值/经营现金流」，这两项分别由
 * {@code dt_netprofit_yoy}（同比代理）与 {@code cashflow}/{@code income} 表承担，
 * 见 {@code docs/units/calc_growth_screen/SPEC.md} 的偏差记录。不用于写入。
 */
@Getter
@Setter
public class FinaIndicatorEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 报告期 {@code yyyyMMdd}（季末）。 */
    private String endDate;

    /** 净资产收益率（%）。 */
    private BigDecimal roe;

    /** 营业收入同比增长（%）。 */
    private BigDecimal orYoy;

    /** 扣非净利润同比增长（%）。 */
    private BigDecimal dtNetprofitYoy;

    /** 毛利率（%）——{@code interpret_fundamental_quality} 的毛利趋势口径，其余调用方不映射（恒为 null）。 */
    private BigDecimal grossprofitMargin;

    /** 资产负债率（%）——{@code interpret_fundamental_quality} 的杠杆风险口径，其余调用方不映射（恒为 null）。 */
    private BigDecimal debtToAssets;
}
