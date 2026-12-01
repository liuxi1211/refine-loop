package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.units.compute.ValuationFactSchema;

/**
 * {@code interpret_valuation} 的判断契约常量：结论档位、口径枚举与降级阈值。
 *
 * <p>事实载荷不是本单元自产：{@code valuation_fact} 块整体来自上游
 * {@code calc_valuation_percentile} 的 payload（指标路径挂
 * {@code valuation_fact.} 前缀，即 {@link ValuationFactSchema} 常量加前缀），
 * {@code business_summary} 块来自单元6 {@code interpret_business_overview} 的结构化摘要
 * （定性上下文，不含可引用指标）。本类只定义判断侧的受控枚举与降级阈值（详案 5.5/5.7）。
 */
public final class ValuationInterpretSchema {

    /** 单元 id（与注解、prompt 资源目录名一致）。 */
    public static final String UNIT_ID = "interpret_valuation";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /* ---------------- conclusion 五档（估值位置） ---------------- */

    public static final String CONCLUSION_SIGNIFICANTLY_LOW = "明显偏低";
    public static final String CONCLUSION_LOW = "偏低";
    public static final String CONCLUSION_FAIR = "合理";
    public static final String CONCLUSION_HIGH = "偏高";
    public static final String CONCLUSION_SIGNIFICANTLY_HIGH = "明显偏高";

    /* ---------------- structured_summary.main_metric 受控枚举（供 T15 单元9 消费） ---------------- */

    public static final String MAIN_METRIC_PE = "PE";
    public static final String MAIN_METRIC_PS = "PS";
    public static final String MAIN_METRIC_PB = "PB";

    /* ---------------- 降级阈值（详案 5.5 位置判断 / 5.7 失效降级） ---------------- */

    /**
     * 亏损样本占比超过该阈值 → PE 口径标注「不适用」，解读改以 PS/PB 为主口径（详案 5.7）。
     */
    public static final double LOSS_RATIO_PE_UNUSABLE = 0.30;

    /**
     * 亏损样本占比超过该阈值（但未达 PE 不适用）→ 结论必须降级并说明（详案 5.5）。
     */
    public static final double LOSS_RATIO_DOWNGRADE = 0.10;

    /**
     * 分位窗口覆盖不足两年的最小交易日数（与上游 {@code ValuationFactSchema.MIN_SAMPLE_DAYS} 一致）。
     */
    public static final int MIN_SAMPLE_DAYS = ValuationFactSchema.MIN_SAMPLE_DAYS;

    /** 事实载荷前缀：上游估值 payload 挂在该键下（FactsUsageValidator 的路径以此开头）。 */
    public static final String FACT_BLOCK = "valuation_fact";

    /** 单元6 结构化摘要挂载键（定性上下文，不可被 facts_used 引用）。 */
    public static final String SUMMARY_BLOCK = "business_summary";

    private ValuationInterpretSchema() {
    }
}
