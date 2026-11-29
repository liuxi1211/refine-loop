package com.arthur.refineloop.capability.units.compute;

import java.math.BigDecimal;

/**
 * {@code screen_universe_baseline} 的事实表契约：过滤键、打分块、路径常量。
 *
 * <p>语义：硬过滤不通过 → {@code passed=false}（不参与打分）；通过 → 输出
 * {@code rank_score} 与逐因子 {@code score_detail}（可解释铁律）；缺因子 → data_gaps 留痕
 * 并用可得分量重归一。
 */
public final class BaselineFactSchema {

    /** 单元 id（与 {@code @CapabilityUnit(id=...)} 及资源目录名一致）。 */
    public static final String UNIT_ID = "screen_universe_baseline";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /** 事实 Schema 版本（随单元主版本冻结）。 */
    public static final String SCHEMA_VERSION = "v1.0";

    /* ---------------- 硬过滤键（filters{} 的键名） ---------------- */

    /** ST/*ST/退市整理（名称匹配 + list_status）。 */
    public static final String FILTER_ST = "st";
    /** 当日停牌（stock_suspend_d）。 */
    public static final String FILTER_SUSPENDED = "suspended";
    /** 上市年龄不足（自然日近似 250 交易日）。 */
    public static final String FILTER_LIST_AGE = "list_age";
    /** 当日成交额不足（daily.amount，千元→万元换算）。 */
    public static final String FILTER_AMOUNT = "amount";
    /** 流通市值不足（daily_basic.circ_mv，万元→亿元换算）。 */
    public static final String FILTER_CIRC_MV = "circ_mv";

    /* ---------------- payload 键 ---------------- */

    public static final String PASSED = "passed";
    public static final String RANK_SCORE = "rank_score";
    public static final String SCORE_DETAIL = "score_detail";
    public static final String FILTERS = "filters";
    public static final String WEIGHT_VERSION = "weight_version";

    /* ---------------- 打分因子键（score_detail{} 的键名） ---------------- */

    public static final String FACTOR_AMOUNT = "amount";
    public static final String FACTOR_TREND = "trend";
    public static final String FACTOR_GROWTH = "growth";
    public static final String FACTOR_VALUATION = "valuation";

    /* ---------------- 消费的同 run 单元事实来源 ---------------- */

    /** 趋势因子：{@code calc_trend_strength} 的 {@code trend.rs_percentile}（0-100）。 */
    public static final String TREND_UNIT_ID = "calc_trend_strength";
    /** 成长因子：{@code calc_growth_screen} 的 {@code growth.growth_score}（0-1）。 */
    public static final String GROWTH_UNIT_ID = "calc_growth_screen";
    /** 估值因子：{@code calc_valuation_percentile} 的 {@code percentile_3y.pe_ttm}（0-100，反向）。 */
    public static final String VALUATION_UNIT_ID = "calc_valuation_percentile";

    /* ---------------- 单位口径 ---------------- */

    /** 比率口径（0~1）。 */
    public static final String UNIT_RATIO = "ratio";

    /* ---------------- payload 内的 data_status 取值 ---------------- */

    public static final String STATUS_OK = "ok";
    public static final String STATUS_DEGRADED = "degraded";
    public static final String STATUS_MISSING = "missing";

    /** 排序分的数值精度（4 位）。 */
    public static final BigDecimal SCORE_SCALE = BigDecimal.valueOf(10000);

    private BaselineFactSchema() {
    }
}
