package com.arthur.refineloop.capability.units.compute;

/**
 * {@code screen_financial_redflag} 的事实表契约：红旗类型、覆盖状态、路径常量。
 *
 * <p>语义：任一红旗 → {@code passed=false}；红旗是布尔判定（不是指标叶子），
 * 每条红旗携带类型、数据日期与不含数字的说明。
 *
 * <p><b>部分覆盖降级</b>（详案 7.3）：某数据源整表缺数/过期 → 该项检查无法执行，
 * 记 {@code coverage} 对应源为 {@code PARTIAL/MISSING} 并在 notes 说明，判定只基于已检项。
 */
public final class RedFlagFactSchema {

    /** 单元 id（与 {@code @CapabilityUnit(id=...)} 及资源目录名一致）。 */
    public static final String UNIT_ID = "screen_financial_redflag";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /** 事实 Schema 版本（随单元主版本冻结）。 */
    public static final String SCHEMA_VERSION = "v1.0";

    /* ---------------- 红旗类型 ---------------- */

    /** 质押比例超阈值（pledge_stat）。 */
    public static final String FLAG_PLEDGE_HIGH = "PLEDGE_HIGH";
    /** 展望窗口内解禁占比超阈值（share_float）。 */
    public static final String FLAG_SHARE_FLOAT_NEAR = "SHARE_FLOAT_NEAR";
    /** 审计意见非标（fina_audit）。 */
    public static final String FLAG_AUDIT_NON_STANDARD = "AUDIT_NON_STANDARD";
    /** 扣非净利连续为负增长（fina_indicator 同比代理）。 */
    public static final String FLAG_CONSECUTIVE_DECLINE = "CONSECUTIVE_DECLINE";
    /** 股东户数环比激增（stk_holdernumber）。 */
    public static final String FLAG_HOLDER_NUM_SURGE = "HOLDER_NUM_SURGE";

    /* ---------------- 覆盖状态 ---------------- */

    /** 池内全部标的的数据均可检。 */
    public static final String COVERED_CHECKED = "checked";
    /** 部分标的的数据缺失/过期（该项记 partial 进 notes）。 */
    public static final String COVERED_PARTIAL = "partial";
    /** 整个数据源在该池无有效数据。 */
    public static final String COVERED_MISSING = "missing";

    /* ---------------- payload 键 ---------------- */

    public static final String PASSED = "passed";
    public static final String RED_FLAGS = "red_flags";
    public static final String COVERAGE = "coverage";

    /* ---------------- payload 内的 data_status 取值 ---------------- */

    public static final String STATUS_OK = "ok";
    public static final String STATUS_DEGRADED = "degraded";
    public static final String STATUS_MISSING = "missing";

    private RedFlagFactSchema() {
    }
}
