package com.arthur.refineloop.capability.units.compute;

/**
 * {@code calc_trend_strength} 的事实表契约：指标路径、单位口径、窗口常量。
 *
 * <p><b>复权口径</b>（与 {@code calc_key_levels} 相反）：收益/均线/区间位置都是「收益率口径」，
 * 必须用后复权价（{@code close × adj_factor}）剔除除权跳空，否则每次除权都会制造一次假跌幅。
 *
 * <p>RS（相对强度）是横截面指标：单元在一次批内对全池计算 {@code rs_ratio}，再算池内
 * 经验分位 {@code rs_percentile}——单看一只股票无法产生分位。
 */
public final class TrendFactSchema {

    /** 单元 id（与 {@code @CapabilityUnit(id=...)} 及资源目录名一致）。 */
    public static final String UNIT_ID = "calc_trend_strength";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /** 事实 Schema 版本（随单元主版本冻结）。 */
    public static final String SCHEMA_VERSION = "v1.0";

    /* ---------------- 指标路径 ---------------- */

    public static final String MA_ABOVE_COUNT = "trend.ma_above_count";
    public static final String MA_COUNT_BASIS = "trend.ma_count_basis";
    public static final String RANGE_POSITION = "trend.range_position";
    public static final String RS_RATIO = "trend.rs_ratio";
    public static final String RS_PERCENTILE = "trend.rs_percentile";
    public static final String DIST_52W_HIGH = "trend.dist_52w_high";
    public static final String CONTRACTION_RATIO = "volume.contraction_ratio";
    public static final String WINDOW_SAMPLE_DAYS = "window.sample_days";

    /* ---------------- 单位口径 ---------------- */

    /** 计数口径（均线站位数/可算均线数）。 */
    public static final String UNIT_COUNT = "个";
    /** 比率口径（0~1 或任意小数比值）。 */
    public static final String UNIT_RATIO = "ratio";
    /** 百分数口径（0~100）。 */
    public static final String UNIT_PCT = "pct";
    /** 交易日天数口径。 */
    public static final String UNIT_TRADE_DAYS = "交易日";

    /* ---------------- payload 内的 data_status 取值 ---------------- */

    public static final String STATUS_OK = "ok";
    public static final String STATUS_DEGRADED = "degraded";
    public static final String STATUS_MISSING = "missing";

    /* ---------------- 计算常量 ---------------- */

    /** 历史窗口（自然日）：约 250 个交易日 + 节假日余量。 */
    public static final int WINDOW_NATURAL_DAYS = 400;

    /** 满窗交易日数（RS 与四均线全口径所需）。 */
    public static final int FULL_WINDOW_BARS = 250;

    /** 最小可用交易日数：低于该值连趋势框架都不可算（MISSING）。 */
    public static final int MIN_BARS = 60;

    /** 均线周期（交易日）：MA20/60/120/250。 */
    public static final int[] MA_PERIODS = {20, 60, 120, 250};

    /** 周振幅收缩比的周数：近 4 周对前 4 周。 */
    public static final int CONTRACTION_WEEKS = 8;

    private TrendFactSchema() {
    }
}
