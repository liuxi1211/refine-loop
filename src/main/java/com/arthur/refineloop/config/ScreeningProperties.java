package com.arthur.refineloop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 初筛/红旗阈值配置（{@code screening.*}）。
 *
 * <p>全部阈值配置化的原因（T13 验收口径）：初筛与硬伤剔除的松紧直接决定 P1 池子的量级
 * （~5000 → ~800 → ~30-50），改阈值等于改筛选口径——必须能在不改代码、不重新理解单元实现
 * 的前提下调整与回滚。默认值即 docs/units 各 SPEC.md 冻结的 v1.0 口径；
 * 阈值调整不改变单元版本（口径没变，参数变了），但须在实施说明中记录。
 *
 * <p>单位约定：比例类一律百分数（与 Tushare 原始口径一致），金额类为万元、市值类为亿元，
 * 天数类为自然日（交易日近似见各字段注释）。
 */
@ConfigurationProperties(prefix = "screening")
public class ScreeningProperties {

    // ==================================================== S1 硬过滤（screen_universe_baseline）

    /** 当日成交额下限（万元）；{@code daily.amount} 为千元，单元内 ×10 换算后比对。 */
    private double minAmountWan = 3000;

    /** 流通市值下限（亿元）；{@code daily_basic.circ_mv} 为万元，单元内 /10000 换算后比对。 */
    private double minCircMvYi = 20;

    /**
     * 最小上市年龄（自然日）；「上市不足 250 个交易日」的自然日近似（一年约 244 个交易日）。
     *
     * <p>为什么不用 trade_cal 数交易日：那样会把「交易日历未回填」变成初筛单元失败，
     * 且全市场逐标的数交易日不可行；自然日近似确定、可单测，误差在一个季度内可接受。
     */
    private int minListAgeDays = 365;

    // ==================================================== S2 红旗（screen_financial_redflag）

    /** 质押比例红旗阈值（%）；最新一期 {@code pledge_stat.pledge_ratio} 超过即红旗。 */
    private double pledgeMaxRatio = 40;

    /** 未来解禁红旗阈值（%）：展望窗口内 {@code share_float.float_ratio} 合计超过即红旗。 */
    private double floatMaxRatio = 10;

    /** 解禁展望窗口（自然日），从交易日的次日起算（当日解禁已无法规避，不计入）。 */
    private int floatHorizonDays = 30;

    /** 股东户数激增红旗阈值（%）：最近两期环比增幅超过即红旗。 */
    private double holderNumGrowthMaxPct = 30;

    /** 连续亏损（扣非同比连续为负）的期数下限。 */
    private int lossStreakPeriods = 2;

    /** 审计意见白名单：精确命中等值即视为「无审计红旗」，其余非空意见均为非标红旗。 */
    private List<String> auditOkTypes = List.of("标准无保留意见");

    // ==================================================== 数据新鲜度（部分覆盖降级判定）

    /** 质押统计新鲜度（自然日）：最新报告期早于「交易日 − 该值」视为该标的无有效数据。 */
    private int pledgeFreshDays = 400;

    /** 审计意见新鲜度（自然日）；年报年频，窗口放宽到约 16 个月。 */
    private int auditFreshDays = 500;

    /** 股东户数新鲜度（自然日）。 */
    private int holderNumFreshDays = 200;

    /** 解禁数据覆盖率回看窗口（自然日）：近窗口内有任何解禁行即视为数据源在更新。 */
    private int floatFreshDays = 400;

    /** 财务指标（增长/亏损口径）新鲜度（自然日）。 */
    private int finaFreshDays = 400;

    public double getMinAmountWan() {
        return minAmountWan;
    }

    public void setMinAmountWan(double minAmountWan) {
        this.minAmountWan = minAmountWan;
    }

    public double getMinCircMvYi() {
        return minCircMvYi;
    }

    public void setMinCircMvYi(double minCircMvYi) {
        this.minCircMvYi = minCircMvYi;
    }

    public int getMinListAgeDays() {
        return minListAgeDays;
    }

    public void setMinListAgeDays(int minListAgeDays) {
        this.minListAgeDays = minListAgeDays;
    }

    public double getPledgeMaxRatio() {
        return pledgeMaxRatio;
    }

    public void setPledgeMaxRatio(double pledgeMaxRatio) {
        this.pledgeMaxRatio = pledgeMaxRatio;
    }

    public double getFloatMaxRatio() {
        return floatMaxRatio;
    }

    public void setFloatMaxRatio(double floatMaxRatio) {
        this.floatMaxRatio = floatMaxRatio;
    }

    public int getFloatHorizonDays() {
        return floatHorizonDays;
    }

    public void setFloatHorizonDays(int floatHorizonDays) {
        this.floatHorizonDays = floatHorizonDays;
    }

    public double getHolderNumGrowthMaxPct() {
        return holderNumGrowthMaxPct;
    }

    public void setHolderNumGrowthMaxPct(double holderNumGrowthMaxPct) {
        this.holderNumGrowthMaxPct = holderNumGrowthMaxPct;
    }

    public int getLossStreakPeriods() {
        return lossStreakPeriods;
    }

    public void setLossStreakPeriods(int lossStreakPeriods) {
        this.lossStreakPeriods = Math.max(2, lossStreakPeriods);
    }

    public List<String> getAuditOkTypes() {
        return auditOkTypes;
    }

    public void setAuditOkTypes(List<String> auditOkTypes) {
        this.auditOkTypes = auditOkTypes == null || auditOkTypes.isEmpty()
                ? List.of("标准无保留意见")
                : List.copyOf(auditOkTypes);
    }

    public int getPledgeFreshDays() {
        return pledgeFreshDays;
    }

    public void setPledgeFreshDays(int pledgeFreshDays) {
        this.pledgeFreshDays = pledgeFreshDays;
    }

    public int getAuditFreshDays() {
        return auditFreshDays;
    }

    public void setAuditFreshDays(int auditFreshDays) {
        this.auditFreshDays = auditFreshDays;
    }

    public int getHolderNumFreshDays() {
        return holderNumFreshDays;
    }

    public void setHolderNumFreshDays(int holderNumFreshDays) {
        this.holderNumFreshDays = holderNumFreshDays;
    }

    public int getFloatFreshDays() {
        return floatFreshDays;
    }

    public void setFloatFreshDays(int floatFreshDays) {
        this.floatFreshDays = floatFreshDays;
    }

    public int getFinaFreshDays() {
        return finaFreshDays;
    }

    public void setFinaFreshDays(int finaFreshDays) {
        this.finaFreshDays = finaFreshDays;
    }
}
