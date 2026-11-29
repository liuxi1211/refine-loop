package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.data.entity.DailyBarEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 趋势强度事实表组装：把后复权收盘序列变成「均线站位 + 区间位置 + RS + 高点距离 + 收缩比」。
 *
 * <p><b>两阶段计算</b>（RS 是横截面指标）：{@link #measure} 先对每只标的算出原始度量
 * （含 {@code rs_ratio}），单元对全池的 {@code rs_ratio} 排序后再调 {@link #build} 补上
 * 池内经验分位 {@code rs_percentile}——分位必须看全池，单只股票无法自算。
 *
 * <p><b>复权口径</b>：全部收益类指标用后复权价（{@code close × adj_factor}）；
 * 复权因子缺失的行退化为未复权价并写 notes（比整只标的放弃计算更诚实）。
 *
 * <p><b>notes 里不写数字</b>（沿 {@link ValuationFactBuilder} 同一纪律）。
 */
public final class TrendFactBuilder {

    private static final int RATIO_SCALE = 4;

    private TrendFactBuilder() {
    }

    /**
     * 单只标的的计算输入。
     *
     * @param bars        窗口内日线行（按 trade_date 升序；adjFactor 可为 null）
     * @param indexReturn 基准指数同窗口收益（last/first − 1）；基准缺失为 null
     */
    public record TrendInput(String tsCode, List<DailyBarEntity> bars, BigDecimal indexReturn) {

        public TrendInput {
            bars = bars == null ? List.of() : List.copyOf(bars);
        }
    }

    /**
     * 单只标的的原始度量（不含横截面分位）。
     *
     * @param missing 缺失口径说明；非 null 时其余字段无意义（MISSING 事实）
     */
    public record TrendMeasures(FactDataStatus status,
                                List<String> notes,
                                String missingReason,
                                int sampleDays,
                                int maAboveCount,
                                int maCountBasis,
                                BigDecimal rangePosition,
                                BigDecimal rsRatio,
                                BigDecimal dist52wHigh,
                                BigDecimal contractionRatio) {

        static TrendMeasures missing(String reason) {
            return new TrendMeasures(FactDataStatus.MISSING, List.of(), reason, 0,
                    0, 0, null, null, null, null);
        }
    }

    /** 阶段一：逐标的原始度量（确定性的纯函数，无横截面依赖）。 */
    public static TrendMeasures measure(TrendInput input) {
        List<DailyBarEntity> bars = input.bars();
        if (bars.isEmpty() || lastClose(bars) == null) {
            return TrendMeasures.missing("窗口内 daily 缺行或收盘缺失，未输出趋势事实（禁止沿用历史窗口）");
        }
        int sampleDays = bars.size();
        if (sampleDays < TrendFactSchema.MIN_BARS) {
            return TrendMeasures.missing("窗口内交易日数不足以计算趋势框架，未输出趋势事实");
        }
        List<String> notes = new ArrayList<>(4);
        List<BigDecimal> adjCloses = adjustedCloses(bars, notes);

        FactDataStatus status = FactDataStatus.COMPLETE;
        if (sampleDays < TrendFactSchema.FULL_WINDOW_BARS) {
            status = FactDataStatus.DEGRADED;
            notes.add("窗口内交易日不足满窗，指标基于实际可得窗口计算");
        }

        // 均线站位：只对样本足够的周期计数，basis 让下游知道计数口径
        int maAbove = 0;
        int maBasis = 0;
        for (int period : TrendFactSchema.MA_PERIODS) {
            if (adjCloses.size() >= period) {
                maBasis++;
                if (TrendIndicators.closesAboveSma(adjCloses, period)) {
                    maAbove++;
                }
            }
        }

        BigDecimal rangePosition = rangePosition(adjCloses, notes);
        BigDecimal rsRatio = rsRatio(adjCloses, input.indexReturn(), notes);
        BigDecimal distHigh = distFromHigh(adjCloses);
        BigDecimal contraction = contractionRatio(bars, notes);

        return new TrendMeasures(status, notes, null, sampleDays,
                maAbove, maBasis, rangePosition, rsRatio, distHigh, contraction);
    }

    /** 阶段二：补上池内 RS 分位后组装事实。 */
    public static FactResult build(String tsCode, String tradeDate, TrendMeasures m,
                                   BigDecimal rsPercentile) {
        Map<String, Object> payload = new LinkedHashMap<>();
        List<String> notes = m.notes();
        if (m.status() == FactDataStatus.MISSING) {
            payload.put("ts_code", tsCode);
            payload.put("trade_date", tradeDate);
            payload.put("data_status", TrendFactSchema.STATUS_MISSING);
            payload.put("notes", List.copyOf(notes.isEmpty() ? List.of(m.missingReason()) : notes));
            return new FactResult(tsCode, TrendFactSchema.UNIT_ID, TrendFactSchema.VERSION,
                    TrendFactSchema.SCHEMA_VERSION, FactDataStatus.MISSING, payload,
                    List.copyOf(notes.isEmpty() ? List.of(m.missingReason()) : notes));
        }
        payload.put("ts_code", tsCode);
        payload.put("trade_date", tradeDate);
        payload.put("data_status", m.status() == FactDataStatus.DEGRADED
                ? TrendFactSchema.STATUS_DEGRADED : TrendFactSchema.STATUS_OK);
        payload.put("price_basis", "adjusted");

        Map<String, Object> trend = new LinkedHashMap<>();
        trend.put("ma_above_count", countLeaf(BigDecimal.valueOf(m.maAboveCount())));
        trend.put("ma_count_basis", countLeaf(BigDecimal.valueOf(m.maCountBasis())));
        putRatio(trend, "range_position", m.rangePosition());
        putRatio(trend, "rs_ratio", m.rsRatio());
        if (rsPercentile != null) {
            Map<String, Object> leaf = new LinkedHashMap<>(2);
            leaf.put("value", rsPercentile);
            leaf.put("unit", TrendFactSchema.UNIT_PCT);
            trend.put("rs_percentile", leaf);
        }
        putRatio(trend, "dist_52w_high", m.dist52wHigh());
        payload.put("trend", trend);

        Map<String, Object> volume = new LinkedHashMap<>();
        putRatio(volume, "contraction_ratio", m.contractionRatio());
        payload.put("volume", volume);

        Map<String, Object> window = new LinkedHashMap<>();
        window.put("sample_days", countLeaf(BigDecimal.valueOf(m.sampleDays())));
        payload.put("window", window);
        payload.put("notes", List.copyOf(notes));
        return new FactResult(tsCode, TrendFactSchema.UNIT_ID, TrendFactSchema.VERSION,
                TrendFactSchema.SCHEMA_VERSION, m.status(), payload, List.copyOf(notes));
    }

    // ================================================================ 各度量

    /** 后复权收盘序列；缺复权因子的行退化为未复权价并留痕。 */
    private static List<BigDecimal> adjustedCloses(List<DailyBarEntity> bars, List<String> notes) {
        List<BigDecimal> closes = new ArrayList<>(bars.size());
        boolean missingFactor = false;
        for (DailyBarEntity bar : bars) {
            if (bar.getClose() == null) {
                continue;
            }
            if (bar.getAdjFactor() == null) {
                missingFactor = true;
                closes.add(bar.getClose());
            } else {
                closes.add(bar.getClose().multiply(bar.getAdjFactor()));
            }
        }
        if (missingFactor) {
            notes.add("部分交易日缺复权因子，相应行按未复权价参与计算");
        }
        return closes;
    }

    /** 区间位置 = (last − min) / (max − min)；平台期（max == min）不适用。 */
    private static BigDecimal rangePosition(List<BigDecimal> adjCloses, List<String> notes) {
        BigDecimal min = adjCloses.get(0);
        BigDecimal max = adjCloses.get(0);
        for (BigDecimal close : adjCloses) {
            min = min.min(close);
            max = max.max(close);
        }
        BigDecimal span = max.subtract(min);
        if (span.signum() == 0) {
            notes.add("窗口内价格无波动，区间位置不适用");
            return null;
        }
        return adjCloses.get(adjCloses.size() - 1).subtract(min)
                .divide(span, RATIO_SCALE, RoundingMode.HALF_UP);
    }

    /** RS = 个股收益比 = (1 + 个股区间收益) / (1 + 基准区间收益)；基准缺失时不输出并留痕。 */
    private static BigDecimal rsRatio(List<BigDecimal> adjCloses, BigDecimal indexReturn,
                                      List<String> notes) {
        if (indexReturn == null) {
            notes.add("基准指数序列缺失，未输出相对强度");
            return null;
        }
        BigDecimal first = adjCloses.get(0);
        BigDecimal last = adjCloses.get(adjCloses.size() - 1);
        BigDecimal stockReturn = last.divide(first, RATIO_SCALE + 4, RoundingMode.HALF_UP);
        BigDecimal indexGrowth = BigDecimal.ONE.add(indexReturn);
        if (indexGrowth.signum() == 0) {
            notes.add("基准指数区间收益无效，未输出相对强度");
            return null;
        }
        return stockReturn.divide(indexGrowth, RATIO_SCALE, RoundingMode.HALF_UP);
    }

    /** 高点距离 = last / max − 1（含当日样本，因此恒 ≤ 0）。 */
    private static BigDecimal distFromHigh(List<BigDecimal> adjCloses) {
        BigDecimal max = adjCloses.get(0);
        for (BigDecimal close : adjCloses) {
            max = max.max(close);
        }
        return adjCloses.get(adjCloses.size() - 1).divide(max, RATIO_SCALE + 4, RoundingMode.HALF_UP)
                .subtract(BigDecimal.ONE)
                .setScale(RATIO_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 波动收缩比 = 近 4 周平均周振幅 / 前 4 周平均周振幅（&lt;1 表示收缩）。
     *
     * <p>周振幅 = (周内最高 − 周内最低) / 周内均价（未复权近似）；不足 8 个自然周不输出。
     */
    private static BigDecimal contractionRatio(List<DailyBarEntity> bars, List<String> notes) {
        Map<LocalDate, List<DailyBarEntity>> byWeek = new LinkedHashMap<>();
        for (DailyBarEntity bar : bars) {
            LocalDate date = DateTimes.parseCompactDate(bar.getTradeDate());
            LocalDate monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            byWeek.computeIfAbsent(monday, k -> new ArrayList<>()).add(bar);
        }
        List<BigDecimal> amps = new ArrayList<>(byWeek.size());
        for (List<DailyBarEntity> week : byWeek.values()) {
            BigDecimal high = null;
            BigDecimal low = null;
            BigDecimal closeSum = BigDecimal.ZERO;
            int closeCount = 0;
            for (DailyBarEntity bar : week) {
                if (bar.getHigh() != null) {
                    high = high == null ? bar.getHigh() : high.max(bar.getHigh());
                }
                if (bar.getLow() != null) {
                    low = low == null ? bar.getLow() : low.min(bar.getLow());
                }
                if (bar.getClose() != null) {
                    closeSum = closeSum.add(bar.getClose());
                    closeCount++;
                }
            }
            if (high != null && low != null && closeCount > 0) {
                BigDecimal meanClose = closeSum.divide(BigDecimal.valueOf(closeCount),
                        RATIO_SCALE + 4, RoundingMode.HALF_UP);
                if (meanClose.signum() > 0) {
                    amps.add(high.subtract(low).divide(meanClose, RATIO_SCALE + 4, RoundingMode.HALF_UP));
                }
            }
        }
        int need = TrendFactSchema.CONTRACTION_WEEKS;
        if (amps.size() < need) {
            notes.add("完整自然周数不足以计算波动收缩比");
            return null;
        }
        BigDecimal recentMean = mean(amps.subList(amps.size() - 4, amps.size()));
        BigDecimal priorMean = mean(amps.subList(amps.size() - need, amps.size() - 4));
        if (priorMean.signum() == 0) {
            notes.add("前期周振幅为零，波动收缩比不适用");
            return null;
        }
        return recentMean.divide(priorMean, RATIO_SCALE, RoundingMode.HALF_UP);
    }

    // ================================================================ 工具

    private static BigDecimal mean(List<BigDecimal> values) {
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal value : values) {
            sum = sum.add(value);
        }
        return sum.divide(BigDecimal.valueOf(values.size()), RATIO_SCALE + 4, RoundingMode.HALF_UP);
    }

    private static BigDecimal lastClose(List<DailyBarEntity> bars) {
        for (int i = bars.size() - 1; i >= 0; i--) {
            if (bars.get(i).getClose() != null) {
                return bars.get(i).getClose();
            }
        }
        return null;
    }

    private static void putRatio(Map<String, Object> target, String key, BigDecimal value) {
        if (value != null) {
            Map<String, Object> leaf = new LinkedHashMap<>(2);
            leaf.put("value", value);
            leaf.put("unit", TrendFactSchema.UNIT_RATIO);
            target.put(key, leaf);
        }
    }

    private static Map<String, Object> countLeaf(BigDecimal value) {
        Map<String, Object> leaf = new LinkedHashMap<>(2);
        leaf.put("value", value);
        leaf.put("unit", TrendFactSchema.UNIT_COUNT);
        return leaf;
    }
}
