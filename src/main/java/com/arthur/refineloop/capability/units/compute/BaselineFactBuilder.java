package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.config.ScoringProperties;
import com.arthur.refineloop.data.entity.StockBasicEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 初筛基线事实表组装：硬过滤 → 池内因子打分（缺因子重归一）→ 可解释排序分。
 *
 * <p><b>两段语义</b>（方案拍板）：
 * <ol>
 *   <li>硬过滤（ST/停牌/上市年龄/成交额/流通市值）任一不过 → {@code passed=false}，
 *       不产出排序分（过滤明细进 {@code filters{}}）；行情/维表数据缺行导致「无法验证」的
 *       过滤项按<b>保守剔除</b>处理并留痕；</li>
 *   <li>通过者按共享权重（{@link ScoringProperties}，S1 与 S5 同源）对四因子加权：
 *       成交额（池内 min-max 归一）、趋势（rs_percentile/100）、成长（growth_score）、
 *       估值（pe 分位反向）；缺因子 → data_gaps 留痕并用可得分量重归一。</li>
 * </ol>
 *
 * <p><b>notes 里不写数字</b>（沿 {@link ValuationFactBuilder} 同一纪律）。
 */
public final class BaselineFactBuilder {

    private static final int SCORE_SCALE = 4;

    private BaselineFactBuilder() {
    }

    /**
     * 单只标的的计算输入。
     *
     * @param basic          stock_basic 维表行；池内不存在为 null（ST 过滤无法验证）
     * @param suspended      当日是否停牌
     * @param amountQian     当日成交额（千元）；缺行为 null
     * @param circMvWan      当日流通市值（万元）；缺行为 null
     * @param trendN         趋势因子（rs_percentile/100，0~1）；缺事实为 null
     * @param growthN        成长因子（growth_score，0~1）；缺事实为 null
     * @param valuationN     估值因子（1 − pe 分位/100，0~1）；缺事实为 null
     * @param amountMinQian  通过硬过滤的池内最小成交额（千元）；池内唯一通过者时等于 max
     * @param amountMaxQian  通过硬过滤的池内最大成交额（千元）
     */
    public record BaselineInput(String tsCode,
                                String tradeDate,
                                com.arthur.refineloop.config.ScreeningProperties screening,
                                StockBasicEntity basic,
                                boolean suspended,
                                BigDecimal amountQian,
                                BigDecimal circMvWan,
                                BigDecimal trendN,
                                BigDecimal growthN,
                                BigDecimal valuationN,
                                BigDecimal amountMinQian,
                                BigDecimal amountMaxQian,
                                ScoringProperties scoring) {
    }

    /** 组装单只标的的初筛事实（每只池内标的都必须产出一行）。 */
    public static FactResult build(BaselineInput input) {        ScoringProperties scoring = input.scoring();
        List<String> notes = new ArrayList<>(4);
        Map<String, Object> filters = new LinkedHashMap<>();

        boolean st = checkSt(input, filters, notes);
        filters.put(BaselineFactSchema.FILTER_SUSPENDED, !input.suspended());
        boolean listAge = checkListAge(input, filters, notes);
        boolean amount = checkAmount(input, filters, notes);
        boolean circMv = checkCircMv(input, filters, notes);

        boolean passed = st && !input.suspended() && listAge && amount && circMv;
        long unverified = notes.stream().filter(note -> note.contains("无法验证")).count();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts_code", input.tsCode());
        payload.put("trade_date", input.tradeDate());
        payload.put(BaselineFactSchema.PASSED, passed);
        payload.put(BaselineFactSchema.FILTERS, filters);
        FactDataStatus status = unverified > 0 ? FactDataStatus.DEGRADED : FactDataStatus.COMPLETE;

        if (passed) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put(BaselineFactSchema.WEIGHT_VERSION, scoring.getWeightVersion());
            BigDecimal score = weightedScore(input, detail, notes);
            if (score != null) {
                Map<String, Object> scoreLeaf = new LinkedHashMap<>(2);
                scoreLeaf.put("value", score);
                scoreLeaf.put("unit", BaselineFactSchema.UNIT_RATIO);
                payload.put(BaselineFactSchema.RANK_SCORE, scoreLeaf);
            }
            payload.put(BaselineFactSchema.SCORE_DETAIL, detail);
            if (notes.stream().anyMatch(note -> note.contains("重归一"))) {
                status = FactDataStatus.DEGRADED;
            }
        }
        payload.put("data_status", statusText(status));
        payload.put("notes", List.copyOf(notes));
        return new FactResult(input.tsCode(), BaselineFactSchema.UNIT_ID, BaselineFactSchema.VERSION,
                BaselineFactSchema.SCHEMA_VERSION, status, payload, notes);
    }

    /** 阶段一预判：与 {@link #build} 相同的硬过滤语义，返回是否通过（不产出事实）。 */
    static boolean passesHardFilters(BaselineInput input) {
        Map<String, Object> filters = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>(2);
        boolean st = checkSt(input, filters, notes);
        boolean listAge = checkListAge(input, filters, notes);
        boolean amount = checkAmount(input, filters, notes);
        boolean circMv = checkCircMv(input, filters, notes);
        return st && !input.suspended() && listAge && amount && circMv;
    }

    // ================================================================ 硬过滤

    /** ST/*ST/退市整理：名称含 ST 或「退」，或非在市状态。 */
    private static boolean checkSt(BaselineInput input, Map<String, Object> filters,
                                   List<String> notes) {
        StockBasicEntity basic = input.basic();
        if (basic == null) {
            filters.put(BaselineFactSchema.FILTER_ST, false);
            notes.add("维表缺行，ST 过滤无法验证，按保守剔除处理");
            return false;
        }
        boolean flagged = (basic.getName() != null
                && (basic.getName().toUpperCase().contains("ST") || basic.getName().contains("退")))
                || (basic.getListStatus() != null && !"L".equals(basic.getListStatus()));
        filters.put(BaselineFactSchema.FILTER_ST, !flagged);
        return !flagged;
    }

    /** 上市年龄：list_date 距交易日的自然日数 ≥ 配置值（「250 交易日」的自然日近似）。 */
    private static boolean checkListAge(BaselineInput input, Map<String, Object> filters,
                                        List<String> notes) {
        StockBasicEntity basic = input.basic();
        if (basic == null || basic.getListDate() == null) {
            filters.put(BaselineFactSchema.FILTER_LIST_AGE, false);
            if (basic != null) {
                notes.add("上市日期缺失，上市年龄过滤无法验证，按保守剔除处理");
            }
            return false;
        }
        LocalDate listed = DateTimes.parseCompactDate(basic.getListDate());
        LocalDate trade = DateTimes.parseCompactDate(input.tradeDate());
        boolean ok = ChronoUnit.DAYS.between(listed, trade) >= input.screening().getMinListAgeDays();
        filters.put(BaselineFactSchema.FILTER_LIST_AGE, ok);
        return ok;
    }

    /** 当日成交额：daily.amount（千元）换算万元后 ≥ 配置下限；缺行按保守剔除。 */
    private static boolean checkAmount(BaselineInput input, Map<String, Object> filters,
                                       List<String> notes) {
        BigDecimal amountQian = input.amountQian();
        if (amountQian == null) {
            filters.put(BaselineFactSchema.FILTER_AMOUNT, false);
            notes.add("当日行情缺行，成交额过滤无法验证，按保守剔除处理");
            return false;
        }
        BigDecimal amountWan = amountQian.divide(BigDecimal.TEN, 2, RoundingMode.HALF_UP);
        boolean ok = amountWan.compareTo(BigDecimal.valueOf(input.screening().getMinAmountWan())) >= 0;
        filters.put(BaselineFactSchema.FILTER_AMOUNT, ok);
        return ok;
    }

    /** 流通市值：circ_mv（万元）换算亿元后 ≥ 配置下限；缺行按保守剔除。 */
    private static boolean checkCircMv(BaselineInput input, Map<String, Object> filters,
                                       List<String> notes) {
        BigDecimal circMvWan = input.circMvWan();
        if (circMvWan == null) {
            filters.put(BaselineFactSchema.FILTER_CIRC_MV, false);
            notes.add("当日指标缺行，流通市值过滤无法验证，按保守剔除处理");
            return false;
        }
        BigDecimal circMvYi = circMvWan.divide(BigDecimal.valueOf(10_000), 2, RoundingMode.HALF_UP);
        boolean ok = circMvYi.compareTo(BigDecimal.valueOf(input.screening().getMinCircMvYi())) >= 0;
        filters.put(BaselineFactSchema.FILTER_CIRC_MV, ok);
        return ok;
    }

    // ================================================================ 打分

    /** 加权排序分：可得因子按共享权重重归一；缺因子留痕。 */
    private static BigDecimal weightedScore(BaselineInput input, Map<String, Object> detail,
                                            List<String> notes) {
        ScoringProperties scoring = input.scoring();
        double weighted = 0;
        double weightSum = 0;

        BigDecimal amountN = amountNorm(input);
        weighted += accumulate(detail, BaselineFactSchema.FACTOR_AMOUNT, amountN,
                scoring.getWeightAmount());
        weightSum += amountN != null ? scoring.getWeightAmount() : 0;

        weighted += accumulate(detail, BaselineFactSchema.FACTOR_TREND, input.trendN(),
                scoring.getWeightTrend());
        weightSum += input.trendN() != null ? scoring.getWeightTrend() : 0;

        weighted += accumulate(detail, BaselineFactSchema.FACTOR_GROWTH, input.growthN(),
                scoring.getWeightGrowth());
        weightSum += input.growthN() != null ? scoring.getWeightGrowth() : 0;

        weighted += accumulate(detail, BaselineFactSchema.FACTOR_VALUATION, input.valuationN(),
                scoring.getWeightValuation());
        weightSum += input.valuationN() != null ? scoring.getWeightValuation() : 0;

        if (input.trendN() == null) {
            notes.add("缺趋势因子（同 run 无趋势事实或基准缺失），排序分按可得分量重归一");
        }
        if (input.growthN() == null) {
            notes.add("缺成长因子（同 run 无成长事实），排序分按可得分量重归一");
        }
        if (input.valuationN() == null) {
            notes.add("缺估值因子（同 run 无估值事实），排序分按可得分量重归一");
        }
        if (weightSum <= 0) {
            notes.add("全部因子缺失，排序分不可计算");
            return null;
        }
        return BigDecimal.valueOf(weighted).divide(BigDecimal.valueOf(weightSum),
                SCORE_SCALE, RoundingMode.HALF_UP);
    }

    private static double accumulate(Map<String, Object> detail, String name, BigDecimal value,
                                     double weight) {
        if (value == null || weight <= 0) {
            return 0;
        }
        Map<String, Object> leaf = new LinkedHashMap<>(2);
        leaf.put("value", value);
        leaf.put("unit", BaselineFactSchema.UNIT_RATIO);
        detail.put(name, leaf);
        return weight * value.doubleValue();
    }

    /** 成交额池内 min-max 归一；无法区分（max == min）时不参与打分（不给无差别满分）。 */
    private static BigDecimal amountNorm(BaselineInput input) {
        if (input.amountQian() == null || input.amountMinQian() == null) {
            return null;
        }
        BigDecimal span = input.amountMaxQian().subtract(input.amountMinQian());
        if (span.signum() == 0) {
            return null;
        }
        return input.amountQian().subtract(input.amountMinQian())
                .divide(span, SCORE_SCALE, RoundingMode.HALF_UP);
    }

    // ================================================================ 工具

    private static String statusText(FactDataStatus status) {
        return switch (status) {
            case COMPLETE -> BaselineFactSchema.STATUS_OK;
            case DEGRADED -> BaselineFactSchema.STATUS_DEGRADED;
            case MISSING -> BaselineFactSchema.STATUS_MISSING;
        };
    }
}
