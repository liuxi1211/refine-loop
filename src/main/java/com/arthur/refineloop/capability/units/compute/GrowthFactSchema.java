package com.arthur.refineloop.capability.units.compute;

/**
 * {@code calc_growth_screen} 的事实表契约：指标路径、单位口径、窗口常量。
 *
 * <p><b>口径说明</b>：镜像列 {@code fina_indicator} 只有同比类指标（{@code or_yoy}/
 * {@code dt_netprofit_yoy}），没有扣非净利绝对值与经营现金流——前者用同比代理
 * 「连续恶化」，后者由 {@code cashflow}/{@code income} 同报告期相补
 * （见 {@code docs/units/calc_growth_screen/SPEC.md} 的偏差记录）。
 */
public final class GrowthFactSchema {

    /** 单元 id（与 {@code @CapabilityUnit(id=...)} 及资源目录名一致）。 */
    public static final String UNIT_ID = "calc_growth_screen";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /** 事实 Schema 版本（随单元主版本冻结）。 */
    public static final String SCHEMA_VERSION = "v1.0";

    /* ---------------- 指标路径 ---------------- */

    public static final String REV_YOY = "growth.rev_yoy";
    public static final String NP_YOY = "growth.np_yoy";
    public static final String ACCELERATION = "growth.acceleration";
    public static final String OCF_NP_RATIO = "growth.ocf_np_ratio";
    public static final String ROE = "growth.roe";
    public static final String GROWTH_SCORE = "growth.growth_score";
    public static final String FORECAST_TYPE_CHANGE_MIN = "forecast_hint.p_change_min";
    public static final String FORECAST_TYPE_CHANGE_MAX = "forecast_hint.p_change_max";
    public static final String EXPRESS_YOY = "express_hint.yoy_net_profit";

    /* ---------------- 单位口径 ---------------- */

    /** 百分数口径（0~100 的百分数；同比/ROE 与 Tushare 原始口径一致直接透传）。 */
    public static final String UNIT_PCT = "pct";
    /** 比率口径（0~1）。 */
    public static final String UNIT_RATIO = "ratio";

    /* ---------------- payload 内的 data_status 取值 ---------------- */

    public static final String STATUS_OK = "ok";
    public static final String STATUS_DEGRADED = "degraded";
    public static final String STATUS_MISSING = "missing";

    /* ---------------- 计算常量 ---------------- */

    /** 报告期窗口（自然日）：约 8 个季度。 */
    public static final int WINDOW_NATURAL_DAYS = 900;

    /** 参与加速度计算的最近报告期数（本期 + 上期各一）。 */
    public static final int RECENT_PERIODS = 8;

    /** 报告期过期判定（自然日）：最新报告期早于「交易日 − 该值」视为过期（DEGRADED）。 */
    public static final int STALE_AFTER_DAYS = 400;

    private GrowthFactSchema() {
    }
}
