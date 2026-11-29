package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.data.entity.DailyBarEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 关键档位事实表组装：把未复权日线序列变成「支撑/阻力 + ATR 止损 + 收缩区间」载荷。
 *
 * <p><b>价格口径</b>：全部价格用未复权原始价（{@code price_basis=unadjusted}）——档位与止损
 * 是给下游挂单/风控用的，必须与实际盘面一致；除权导致的跳空属盘面事实，不修正。
 *
 * <p><b>缺失与降级</b>：
 * <ul>
 *   <li>窗口内日线缺行 → {@code MISSING}，只保留身份字段，绝不沿用更早的档位；</li>
 *   <li>行数不足满窗（{@code <60}）→ {@code DEGRADED}，仍输出可算指标并注明实际窗口；</li>
 *   <li>行数不足最小可用值（{@code <20}）→ {@code MISSING}（20 日高低点已不可算）；</li>
 *   <li>现价不高于两倍 ATR（止损位非正）→ 止损价不输出 + 注明边界豁免（能力详案 §9）。</li>
 * </ul>
 *
 * <p><b>notes 里不写数字</b>（沿 {@link ValuationFactBuilder} 同一纪律）：notes 会进 prompt，
 * 裸数字会被正文数字扫描判失败；窗口大小已由 {@code window.sample_days} 指标承担。
 */
public final class KeyLevelsFactBuilder {

    private static final int PRICE_SCALE = 4;

    private KeyLevelsFactBuilder() {
    }

    /**
     * 单只标的的计算输入。
     *
     * @param tsCode    股票代码
     * @param tradeDate 交易日 {@code yyyyMMdd}
     * @param bars      窗口内的日线行（按 trade_date 升序，未复权）
     */
    public record KeyLevelsInput(String tsCode, String tradeDate, List<DailyBarEntity> bars) {

        public KeyLevelsInput {
            bars = bars == null ? List.of() : List.copyOf(bars);
        }
    }

    /** 组装单只标的关键档位事实。 */
    public static FactResult build(KeyLevelsInput input) {
        List<DailyBarEntity> bars = input.bars();
        DailyBarEntity last = bars.isEmpty() ? null : bars.get(bars.size() - 1);
        if (last == null || last.getClose() == null) {
            return missingFact(input, "窗口内 daily 缺行或收盘缺失，未输出关键档位（禁止沿用历史档位）");
        }
        int sampleDays = bars.size();
        List<String> notes = new ArrayList<>(2);

        FactDataStatus status;
        if (sampleDays < KeyLevelsFactSchema.MIN_BARS) {
            return missingFact(input, "窗口内交易日数不足以计算 20 日高低点，未输出关键档位");
        } else if (sampleDays < KeyLevelsFactSchema.FULL_WINDOW_BARS) {
            status = FactDataStatus.DEGRADED;
            notes.add("窗口内交易日不足满窗，档位基于实际可得窗口计算");
        } else {
            status = FactDataStatus.COMPLETE;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts_code", input.tsCode());
        payload.put("trade_date", input.tradeDate());
        payload.put("data_status", status == FactDataStatus.DEGRADED
                ? KeyLevelsFactSchema.STATUS_DEGRADED : KeyLevelsFactSchema.STATUS_OK);
        payload.put("price_basis", KeyLevelsFactSchema.PRICE_BASIS);
        payload.put("levels", levelsBlock(bars));
        putIfNotEmpty(payload, "volatility", volatilityBlock(bars, last, notes));
        payload.put("contraction", contractionBlock(bars));
        payload.put("window", windowBlock(sampleDays));
        payload.put("notes", List.copyOf(notes));
        return new FactResult(input.tsCode(), KeyLevelsFactSchema.UNIT_ID,
                KeyLevelsFactSchema.VERSION, KeyLevelsFactSchema.SCHEMA_VERSION, status, payload, notes);
    }

    // ================================================================ 各区块

    /** 20 日高低点：support = 窗口内最低价，resistance = 窗口内最高价（未复权）。 */
    private static Map<String, Object> levelsBlock(List<DailyBarEntity> bars) {
        List<DailyBarEntity> window = tail(bars, KeyLevelsFactSchema.LOOKBACK_LEVELS);
        BigDecimal support = minOf(window, DailyBarEntity::getLow);
        BigDecimal resistance = maxOf(window, DailyBarEntity::getHigh);
        Map<String, Object> block = new LinkedHashMap<>();
        putLeaf(block, "support_20d", support);
        putLeaf(block, "resistance_20d", resistance);
        return block;
    }

    /**
     * 波动率块：ATR14（简单平均真实波幅）与二倍 ATR 止损价。
     *
     * <p>TR 用昨收计算（缺昨收退化为高低价差）；止损 = 收盘 − 倍数 × ATR，
     * 止损非正（现价不高于两倍 ATR）时豁免输出并注明——该价位没有风控意义。
     */
    private static Map<String, Object> volatilityBlock(List<DailyBarEntity> bars,
                                                       DailyBarEntity last, List<String> notes) {
        List<BigDecimal> trs = new ArrayList<>(bars.size());
        for (DailyBarEntity bar : bars) {
            BigDecimal tr = trueRange(bar);
            if (tr != null) {
                trs.add(tr);
            }
        }
        if (trs.size() < KeyLevelsFactSchema.LOOKBACK_ATR) {
            return Map.of();
        }
        BigDecimal atr = mean(trs.subList(trs.size() - KeyLevelsFactSchema.LOOKBACK_ATR, trs.size()));
        Map<String, Object> block = new LinkedHashMap<>();
        putLeaf(block, "atr14", atr);
        BigDecimal stop = last.getClose()
                .subtract(atr.multiply(BigDecimal.valueOf(KeyLevelsFactSchema.ATR_MULTIPLIER)));
        if (stop.signum() <= 0) {
            notes.add("现价不高于两倍 ATR，二倍 ATR 止损位无效，按边界豁免不输出止损价");
        } else {
            putLeaf(block, "stop_loss_2atr", stop);
        }
        return block;
    }

    /** 波动收缩区间：近 10 日最高/最低价的上下沿。 */
    private static Map<String, Object> contractionBlock(List<DailyBarEntity> bars) {
        List<DailyBarEntity> window = tail(bars, KeyLevelsFactSchema.LOOKBACK_CONTRACTION);
        Map<String, Object> block = new LinkedHashMap<>();
        putLeaf(block, "low", minOf(window, DailyBarEntity::getLow));
        putLeaf(block, "high", maxOf(window, DailyBarEntity::getHigh));
        return block;
    }

    private static Map<String, Object> windowBlock(int sampleDays) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("sample_days", priceLeaf(BigDecimal.valueOf(sampleDays),
                KeyLevelsFactSchema.UNIT_TRADE_DAYS));
        return block;
    }

    // ================================================================ 工具

    private static BigDecimal trueRange(DailyBarEntity bar) {
        if (bar.getHigh() == null || bar.getLow() == null) {
            return null;
        }
        BigDecimal range = bar.getHigh().subtract(bar.getLow());
        BigDecimal preClose = bar.getPreClose();
        if (preClose == null) {
            return range;
        }
        BigDecimal highMinusPre = bar.getHigh().subtract(preClose).abs();
        BigDecimal lowMinusPre = bar.getLow().subtract(preClose).abs();
        BigDecimal max = range.max(highMinusPre).max(lowMinusPre);
        return max;
    }

    private static BigDecimal mean(List<BigDecimal> values) {
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal value : values) {
            sum = sum.add(value);
        }
        return sum.divide(BigDecimal.valueOf(values.size()), PRICE_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal minOf(List<DailyBarEntity> bars,
                                    java.util.function.Function<DailyBarEntity, BigDecimal> getter) {
        BigDecimal min = null;
        for (DailyBarEntity bar : bars) {
            BigDecimal value = getter.apply(bar);
            if (value != null && (min == null || value.compareTo(min) < 0)) {
                min = value;
            }
        }
        return min;
    }

    private static BigDecimal maxOf(List<DailyBarEntity> bars,
                                    java.util.function.Function<DailyBarEntity, BigDecimal> getter) {
        BigDecimal max = null;
        for (DailyBarEntity bar : bars) {
            BigDecimal value = getter.apply(bar);
            if (value != null && (max == null || value.compareTo(max) > 0)) {
                max = value;
            }
        }
        return max;
    }

    private static <T> List<T> tail(List<T> values, int count) {
        return values.size() <= count ? values : values.subList(values.size() - count, values.size());
    }

    private static void putLeaf(Map<String, Object> target, String key, BigDecimal value) {
        if (value != null) {
            target.put(key, priceLeaf(value, KeyLevelsFactSchema.UNIT_YUAN));
        }
    }

    private static Map<String, Object> priceLeaf(BigDecimal value, String unit) {
        Map<String, Object> leaf = new LinkedHashMap<>(2);
        leaf.put("value", value);
        leaf.put("unit", unit);
        return leaf;
    }

    private static void putIfNotEmpty(Map<String, Object> target, String key, Map<String, Object> block) {
        if (block != null && !block.isEmpty()) {
            target.put(key, block);
        }
    }

    private static FactResult missingFact(KeyLevelsFactBuilder.KeyLevelsInput input, String note) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts_code", input.tsCode());
        payload.put("trade_date", input.tradeDate());
        payload.put("data_status", KeyLevelsFactSchema.STATUS_MISSING);
        payload.put("price_basis", KeyLevelsFactSchema.PRICE_BASIS);
        payload.put("notes", List.of(note));
        return new FactResult(input.tsCode(), KeyLevelsFactSchema.UNIT_ID,
                KeyLevelsFactSchema.VERSION, KeyLevelsFactSchema.SCHEMA_VERSION,
                FactDataStatus.MISSING, payload, List.of(note));
    }
}
