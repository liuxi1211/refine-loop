package com.arthur.refineloop.capability.units.compute;

/**
 * {@code calc_key_levels} 的事实表契约：指标路径、单位口径、窗口常量。
 *
 * <p><b>不复权口径</b>（与 {@code calc_trend_strength} 相反）：档位价位/止损位是给下游
 * 挂单与风控用的，必须与实际盘面价格一致——复权价会因除权因子偏移而无法直接挂单，
 * 因此 payload 固定声明 {@code price_basis=unadjusted}。
 *
 * <p>路径生成规则同 {@link ValuationFactSchema}：嵌套键点号连接，只有含 {@code value}
 * 的 Map 是指标叶子。
 */
public final class KeyLevelsFactSchema {

    /** 单元 id（与 {@code @CapabilityUnit(id=...)} 及资源目录名一致）。 */
    public static final String UNIT_ID = "calc_key_levels";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /** 事实 Schema 版本（随单元主版本冻结）。 */
    public static final String SCHEMA_VERSION = "v1.0";

    /* ---------------- 指标路径 ---------------- */

    public static final String LEVELS_SUPPORT = "levels.support_20d";
    public static final String LEVELS_RESISTANCE = "levels.resistance_20d";
    public static final String VOLATILITY_ATR = "volatility.atr14";
    public static final String VOLATILITY_STOP_LOSS = "volatility.stop_loss_2atr";
    public static final String CONTRACTION_LOW = "contraction.low";
    public static final String CONTRACTION_HIGH = "contraction.high";
    public static final String WINDOW_SAMPLE_DAYS = "window.sample_days";

    /* ---------------- 单位口径 ---------------- */

    /** 价格口径：元（未复权）。 */
    public static final String UNIT_YUAN = "元";
    /** 交易日天数口径。 */
    public static final String UNIT_TRADE_DAYS = "交易日";

    /* ---------------- payload 内的 data_status 取值 ---------------- */

    public static final String STATUS_OK = "ok";
    public static final String STATUS_DEGRADED = "degraded";
    public static final String STATUS_MISSING = "missing";

    /* ---------------- 计算常量 ---------------- */

    /** 价格基准声明（不复权）。 */
    public static final String PRICE_BASIS = "unadjusted";

    /** 历史窗口（自然日）：约 88 个交易日，覆盖满窗交易日数 + 节假日余量。 */
    public static final int WINDOW_NATURAL_DAYS = 130;

    /** 满窗交易日数：窗口内达到该行数才输出完整事实（COMPLETE）。 */
    public static final int FULL_WINDOW_BARS = 60;

    /** 最小可用交易日数：低于该值连 20 日高低点都不可算（MISSING）。 */
    public static final int MIN_BARS = 20;

    /** 20 日高低点回看（交易日）。 */
    public static final int LOOKBACK_LEVELS = 20;

    /** ATR 回看（交易日，简单平均真实波幅）。 */
    public static final int LOOKBACK_ATR = 14;

    /** 波动收缩区间回看（交易日）。 */
    public static final int LOOKBACK_CONTRACTION = 10;

    /** 止损倍数：止损 = 收盘 − 该值 × ATR。 */
    public static final int ATR_MULTIPLIER = 2;

    private KeyLevelsFactSchema() {
    }
}
