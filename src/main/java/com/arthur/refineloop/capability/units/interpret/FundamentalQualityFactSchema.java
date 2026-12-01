package com.arthur.refineloop.capability.units.interpret;

/**
 * {@code interpret_fundamental_quality} 的事实载荷契约：指标路径、单位口径、结论档位与枚举常量。
 *
 * <p><b>增长质量三问</b>（详案 `growth_quality_check` skill 的代码化拆分）：
 * ①真实性——经营现金流对净利润的覆盖（{@code quality.ocf_np_*}）；
 * ②可持续性——同比与加速度（{@code growth.*_accel}）+ ROE；
 * ③风险——资产负债率、流动比率、毛利率趋势与业绩预告（{@code risk.*} + {@code forecast_hint}）。
 *
 * <p>所有可引用数字（含加速度、现金流覆盖比这类差值/比值）都由 {@link FundamentalQualityFactAssembler}
 * 代码计算成指标叶子，模型只引用不自算。
 */
public final class FundamentalQualityFactSchema {

    /** 单元 id（与注解、prompt 资源目录名一致）。 */
    public static final String UNIT_ID = "interpret_fundamental_quality";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /* ---------------- 指标路径（FactMetrics 摊平后的引用名） ---------------- */

    public static final String OR_YOY_LATEST = "growth.or_yoy_latest";
    public static final String OR_YOY_PREV = "growth.or_yoy_prev";
    public static final String NP_YOY_LATEST = "growth.np_yoy_latest";
    public static final String NP_YOY_PREV = "growth.np_yoy_prev";
    /** 同比加速度（本期同比 − 上期同比，pct；正值 = 增长加速）。 */
    public static final String OR_YOY_ACCEL = "growth.or_yoy_accel";
    public static final String NP_YOY_ACCEL = "growth.np_yoy_accel";
    public static final String ROE_LATEST = "growth.roe_latest";

    /** 经营现金流净额 / 净利润（ratio，同一报告期合并报表）。 */
    public static final String OCF_NP_LATEST = "quality.ocf_np_latest";
    public static final String OCF_NP_PREV = "quality.ocf_np_prev";
    public static final String GROSS_MARGIN_LATEST = "quality.gross_margin_latest";
    public static final String GROSS_MARGIN_PREV = "quality.gross_margin_prev";

    public static final String DEBT_RATIO_LATEST = "risk.debt_ratio_latest";
    public static final String DEBT_RATIO_PREV = "risk.debt_ratio_prev";
    /** 流动比率 = 流动资产 / 流动负债（ratio）。 */
    public static final String CURRENT_RATIO_LATEST = "risk.current_ratio_latest";
    public static final String CURRENT_RATIO_PREV = "risk.current_ratio_prev";

    /** 业绩预告净利变动下限/上限（%，无预告或区间缺失时缺席）。 */
    public static final String FORECAST_CHANGE_MIN = "forecast_hint.change_min";
    public static final String FORECAST_CHANGE_MAX = "forecast_hint.change_max";

    /* ---------------- 单位口径 ---------------- */

    public static final String UNIT_PCT = "pct";
    public static final String UNIT_RATIO = "ratio";

    /* ---------------- conclusion 五档（增长质量） ---------------- */

    public static final String CONCLUSION_EXCELLENT = "优";
    public static final String CONCLUSION_GOOD = "良";
    public static final String CONCLUSION_MEDIUM = "中";
    public static final String CONCLUSION_WEAK = "弱";
    public static final String CONCLUSION_BAD = "差";

    /* ---------------- structured_summary 受控枚举（供 T15 单元9 消费） ---------------- */

    public static final String GM_TREND_RISING = "rising";
    public static final String GM_TREND_STABLE = "stable";
    public static final String GM_TREND_FALLING = "falling";
    public static final String GM_TREND_UNKNOWN = "unknown";

    /** 财务窗口长度（自然年）：覆盖最近 8~12 个报告期，两年加速度对比足够。 */
    public static final int WINDOW_YEARS = 3;

    private FundamentalQualityFactSchema() {
    }
}
