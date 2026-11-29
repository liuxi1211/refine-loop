package com.arthur.refineloop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 因子权重与打分口径配置（{@code scoring.*}）。
 *
 * <p><b>口径一致铁律</b>：S1 初筛排序（{@code screen_universe_baseline}）与 S5 精排共用
 * <b>同一份配置源</b>——两个阶段各写一套权重必然漂移，且漂移后无法解释「为什么初筛第一的
 * 精排掉到最后」。
 *
 * <p><b>weight_version</b>：权重表的版本号，随事实输出（{@code score_detail}）落库。
 * 换权重 = 换排序口径 = 换方法版本（能力详案 9.1），必须升 weight_version 并在实施说明记录；
 * 「方法版本强校验」（拒绝消费与配置不符版本的事实）属 T16 的 L2 事实门槛，T13 只落字段。
 */
@ConfigurationProperties(prefix = "scoring")
public class ScoringProperties {

    /** 权重表版本号，落进 baseline 事实的 {@code weight_version} 字段。 */
    private String weightVersion = "v1.0";

    // ==================================================== S1 初筛排序权重（screen_universe_baseline）

    /** 流动性因子权重：当日成交额的池内 min-max 标准化分。 */
    private double weightAmount = 0.25;

    /** 趋势因子权重：{@code calc_trend_strength.rs_percentile}（0-100 → 0-1）。 */
    private double weightTrend = 0.25;

    /** 成长因子权重：{@code calc_growth_screen.growth_score}（0-1）。 */
    private double weightGrowth = 0.25;

    /** 估值因子权重：{@code calc_valuation_percentile.percentile_3y.pe_ttm} 反向（1 − 分位/100）。 */
    private double weightValuation = 0.25;

    // ==================================================== 成长分（calc_growth_screen.growth_score）归一上限

    /** 营收同比满分上限（%）：≥ 该值记 1 分，负值记 0 分。 */
    private double growthRevCapPct = 30;

    /** 扣非净利同比满分上限（%）。 */
    private double growthNpCapPct = 30;

    /** 增长加速度满分区间（±pct）：加速度落在 [-cap, +cap] 线性映射到 [0,1]。 */
    private double growthAccelCapPct = 15;

    /** ROE 满分上限（%）。 */
    private double growthRoeCapPct = 15;

    public String getWeightVersion() {
        return weightVersion;
    }

    public void setWeightVersion(String weightVersion) {
        this.weightVersion = weightVersion == null || weightVersion.isBlank()
                ? "v1.0" : weightVersion.trim();
    }

    public double getWeightAmount() {
        return weightAmount;
    }

    public void setWeightAmount(double weightAmount) {
        this.weightAmount = nonNegative(weightAmount);
    }

    public double getWeightTrend() {
        return weightTrend;
    }

    public void setWeightTrend(double weightTrend) {
        this.weightTrend = nonNegative(weightTrend);
    }

    public double getWeightGrowth() {
        return weightGrowth;
    }

    public void setWeightGrowth(double weightGrowth) {
        this.weightGrowth = nonNegative(weightGrowth);
    }

    public double getWeightValuation() {
        return weightValuation;
    }

    public void setWeightValuation(double weightValuation) {
        this.weightValuation = nonNegative(weightValuation);
    }

    public double getGrowthRevCapPct() {
        return growthRevCapPct;
    }

    public void setGrowthRevCapPct(double growthRevCapPct) {
        this.growthRevCapPct = positive(growthRevCapPct);
    }

    public double getGrowthNpCapPct() {
        return growthNpCapPct;
    }

    public void setGrowthNpCapPct(double growthNpCapPct) {
        this.growthNpCapPct = positive(growthNpCapPct);
    }

    public double getGrowthAccelCapPct() {
        return growthAccelCapPct;
    }

    public void setGrowthAccelCapPct(double growthAccelCapPct) {
        this.growthAccelCapPct = positive(growthAccelCapPct);
    }

    public double getGrowthRoeCapPct() {
        return growthRoeCapPct;
    }

    public void setGrowthRoeCapPct(double growthRoeCapPct) {
        this.growthRoeCapPct = positive(growthRoeCapPct);
    }

    /** 四因子权重之和（重归一的分母）。 */
    public double totalWeight() {
        return weightAmount + weightTrend + weightGrowth + weightValuation;
    }

    private static double nonNegative(double value) {
        return value < 0 ? 0 : value;
    }

    private static double positive(double value) {
        return value <= 0 ? 1 : value;
    }
}
