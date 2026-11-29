package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.config.ScoringProperties;
import com.arthur.refineloop.data.entity.CashflowEntity;
import com.arthur.refineloop.data.entity.ExpressEntity;
import com.arthur.refineloop.data.entity.FinaIndicatorEntity;
import com.arthur.refineloop.data.entity.ForecastEntity;
import com.arthur.refineloop.data.entity.IncomeEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 成长筛选事实表组装：把「最近报告期财务指标 + 现金流/利润 + 业绩披露」变成增长画像。
 *
 * <p><b>只产事实、不打分档结论</b>（沿估值单元纪律）：{@code growth_score} 是配置化口径的
 * 合成分（权重/上限来自 {@link ScoringProperties}，S1 与 S5 共用），不是「优秀/平庸」的判定。
 *
 * <p><b>缺失与降级</b>：
 * <ul>
 *   <li>无任何财务指标行 → {@code MISSING}；</li>
 *   <li>最新报告期早于过期线 → {@code DEGRADED} + notes（财报停更有风险）；</li>
 *   <li>缺本期或上期同比 → 加速度省略；分位归一分量缺 → 重归一并留痕。</li>
 * </ul>
 *
 * <p><b>notes 里不写数字</b>（沿 {@link ValuationFactBuilder} 同一纪律）。
 */
public final class GrowthFactBuilder {

    private static final int RATIO_SCALE = 4;
    /** 营收/扣非同比分量的权重（重归一基数，冻结口径见 SPEC）。 */
    private static final double W_REV = 0.3;
    private static final double W_NP = 0.3;
    private static final double W_ACCEL = 0.2;
    private static final double W_ROE = 0.2;

    private GrowthFactBuilder() {
    }

    /**
     * 单只标的的计算输入。
     *
     * @param tradeDate       交易日 {@code yyyyMMdd}
     * @param indicators      报告期窗口内的财务指标行（按 end_date 升序，最多取尾部 8 期）
     * @param cashflows       合并报表现金流行（按 end_date 升序）
     * @param incomes         合并报表利润行（按 end_date 升序）
     * @param forecast        最新业绩预告（按 end_date 最大取一）；可为 null
     * @param express         最新业绩快报（按 end_date 最大取一）；可为 null
     * @param scoringProperties 打分口径（成长分归一上限）
     */
    public record GrowthInput(String tsCode,
                              String tradeDate,
                              List<FinaIndicatorEntity> indicators,
                              List<CashflowEntity> cashflows,
                              List<IncomeEntity> incomes,
                              ForecastEntity forecast,
                              ExpressEntity express,
                              ScoringProperties scoringProperties) {

        public GrowthInput {
            indicators = indicators == null ? List.of() : List.copyOf(indicators);
            cashflows = cashflows == null ? List.of() : List.copyOf(cashflows);
            incomes = incomes == null ? List.of() : List.copyOf(incomes);
        }
    }

    /** 组装单只标的的成长事实。 */
    public static FactResult build(GrowthInput input) {
        List<FinaIndicatorEntity> indicators = input.indicators();
        if (indicators.isEmpty()) {
            return missingFact(input);
        }
        FinaIndicatorEntity latest = indicators.get(indicators.size() - 1);
        List<String> notes = new ArrayList<>(4);

        FactDataStatus status = FactDataStatus.COMPLETE;
        if (isStale(latest.getEndDate(), input.tradeDate())) {
            status = FactDataStatus.DEGRADED;
            notes.add("最新报告期距今过久，成长事实按过期数据降级");
        }

        Map<String, Object> growth = new LinkedHashMap<>();
        putPct(growth, "rev_yoy", latest.getOrYoy());
        putPct(growth, "np_yoy", latest.getDtNetprofitYoy());
        putPct(growth, "acceleration", acceleration(indicators));
        putRatio(growth, "ocf_np_ratio", ocfNpRatio(latest.getEndDate(), input, notes));
        putPct(growth, "roe", latest.getRoe());
        BigDecimal score = growthScore(latest, indicators, input.scoringProperties(), notes);
        putRatio(growth, "growth_score", score);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts_code", input.tsCode());
        payload.put("trade_date", input.tradeDate());
        payload.put("data_status", statusText(status));
        payload.put("growth", growth);
        putIfNotEmpty(payload, "forecast_hint", forecastBlock(input.forecast()));
        putIfNotEmpty(payload, "express_hint", expressBlock(input.express()));
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("latest_end_date", latest.getEndDate());
        window.put("periods", periodLeaf(BigDecimal.valueOf(indicators.size())));
        payload.put("window", window);
        payload.put("notes", List.copyOf(notes));
        return new FactResult(input.tsCode(), GrowthFactSchema.UNIT_ID, GrowthFactSchema.VERSION,
                GrowthFactSchema.SCHEMA_VERSION, status, payload, notes);
    }

    // ================================================================ 各度量

    /** 增长加速度 = 本期扣非同比 − 上期扣非同比（缺上期为 null）。 */
    private static BigDecimal acceleration(List<FinaIndicatorEntity> indicators) {
        if (indicators.size() < 2) {
            return null;
        }
        BigDecimal current = indicators.get(indicators.size() - 1).getDtNetprofitYoy();
        BigDecimal previous = indicators.get(indicators.size() - 2).getDtNetprofitYoy();
        if (current == null || previous == null) {
            return null;
        }
        return current.subtract(previous);
    }

    /** 盈利质量 = 同报告期（合并报表）经营现金流净额 / 净利润；分母非正不适用。 */
    private static BigDecimal ocfNpRatio(String endDate, GrowthInput input, List<String> notes) {
        BigDecimal ocf = null;
        for (CashflowEntity row : input.cashflows()) {
            if (endDate.equals(row.getEndDate()) && row.getNCashflowAct() != null) {
                ocf = row.getNCashflowAct();
            }
        }
        BigDecimal income = null;
        for (IncomeEntity row : input.incomes()) {
            if (endDate.equals(row.getEndDate()) && row.getNIncome() != null) {
                income = row.getNIncome();
            }
        }
        if (ocf == null || income == null) {
            notes.add("现金流或利润表同期数据缺失，未输出盈利质量比率");
            return null;
        }
        if (income.signum() <= 0) {
            notes.add("同期净利润非正，盈利质量比率不适用");
            return null;
        }
        return ocf.divide(income, RATIO_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 成长合成分（0~1）：四个分量各自按配置上限截断归一，缺分量重归一。
     *
     * <p>分量与权重（冻结口径）：营收同比（权重 0.3，cap 营收上限）、扣非同比（0.3，cap 扣非上限）、
     * 加速度（0.2，[−cap, +cap] 线性映射）、ROE（0.2，cap ROE 上限）。
     */
    private static BigDecimal growthScore(FinaIndicatorEntity latest,
                                          List<FinaIndicatorEntity> indicators,
                                          ScoringProperties scoring, List<String> notes) {
        double weighted = 0;
        double weightSum = 0;
        BigDecimal revYoy = latest.getOrYoy();
        if (revYoy != null) {
            weighted += W_REV * capped(revYoy.doubleValue(), scoring.getGrowthRevCapPct());
            weightSum += W_REV;
        }
        BigDecimal npYoy = latest.getDtNetprofitYoy();
        if (npYoy != null) {
            weighted += W_NP * capped(npYoy.doubleValue(), scoring.getGrowthNpCapPct());
            weightSum += W_NP;
        }
        BigDecimal accel = acceleration(indicators);
        if (accel != null) {
            double cap = scoring.getGrowthAccelCapPct();
            double normalized = clamp(accel.doubleValue(), -cap, cap);
            weighted += W_ACCEL * ((normalized + cap) / (2 * cap));
            weightSum += W_ACCEL;
        }
        BigDecimal roe = latest.getRoe();
        if (roe != null) {
            weighted += W_ROE * capped(roe.doubleValue(), scoring.getGrowthRoeCapPct());
            weightSum += W_ROE;
        }
        if (weightSum == 0) {
            notes.add("同比与 ROE 全部缺失，成长分不可计算");
            return null;
        }
        if (weightSum < W_REV + W_NP + W_ACCEL + W_ROE) {
            notes.add("部分成长分量缺失，成长分按可得分量重归一");
        }
        return BigDecimal.valueOf(weighted / weightSum).setScale(RATIO_SCALE, RoundingMode.HALF_UP);
    }

    /** 分量归一：负值记 0，超过上限记 1。 */
    private static double capped(double value, double cap) {
        return clamp(value, 0, cap) / cap;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    // ================================================================ 披露块

    private static Map<String, Object> forecastBlock(ForecastEntity forecast) {
        if (forecast == null) {
            return Map.of();
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", forecast.getType());
        putPct(block, "p_change_min", forecast.getPChangeMin());
        putPct(block, "p_change_max", forecast.getPChangeMax());
        block.put("end_date", forecast.getEndDate());
        return block;
    }

    private static Map<String, Object> expressBlock(ExpressEntity express) {
        if (express == null) {
            return Map.of();
        }
        Map<String, Object> block = new LinkedHashMap<>();
        putPct(block, "yoy_net_profit", express.getYoyNetProfit());
        block.put("end_date", express.getEndDate());
        return block;
    }

    // ================================================================ 工具

    private static boolean isStale(String endDate, String tradeDate) {
        LocalDate report = com.arthur.refineloop.common.util.DateTimes.parseCompactDate(endDate);
        LocalDate trade = com.arthur.refineloop.common.util.DateTimes.parseCompactDate(tradeDate);
        return java.time.temporal.ChronoUnit.DAYS.between(report, trade) > GrowthFactSchema.STALE_AFTER_DAYS;
    }

    private static void putPct(Map<String, Object> target, String key, BigDecimal value) {
        putLeaf(target, key, value, GrowthFactSchema.UNIT_PCT);
    }

    private static void putRatio(Map<String, Object> target, String key, BigDecimal value) {
        putLeaf(target, key, value, GrowthFactSchema.UNIT_RATIO);
    }

    private static void putLeaf(Map<String, Object> target, String key, BigDecimal value, String unit) {
        if (value != null) {
            Map<String, Object> leaf = new LinkedHashMap<>(2);
            leaf.put("value", value);
            leaf.put("unit", unit);
            target.put(key, leaf);
        }
    }

    private static Map<String, Object> periodLeaf(BigDecimal value) {
        Map<String, Object> leaf = new LinkedHashMap<>(2);
        leaf.put("value", value);
        leaf.put("unit", "期");
        return leaf;
    }

    private static String statusText(FactDataStatus status) {
        return switch (status) {
            case COMPLETE -> GrowthFactSchema.STATUS_OK;
            case DEGRADED -> GrowthFactSchema.STATUS_DEGRADED;
            case MISSING -> GrowthFactSchema.STATUS_MISSING;
        };
    }

    private static FactResult missingFact(GrowthInput input) {
        List<String> notes = List.of("报告期窗口内无财务指标行，未输出成长事实");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts_code", input.tsCode());
        payload.put("trade_date", input.tradeDate());
        payload.put("data_status", GrowthFactSchema.STATUS_MISSING);
        payload.put("notes", notes);
        return new FactResult(input.tsCode(), GrowthFactSchema.UNIT_ID, GrowthFactSchema.VERSION,
                GrowthFactSchema.SCHEMA_VERSION, FactDataStatus.MISSING, payload, notes);
    }

    private static void putIfNotEmpty(Map<String, Object> target, String key, Map<String, Object> block) {
        if (block != null && !block.isEmpty()) {
            target.put(key, block);
        }
    }
}
