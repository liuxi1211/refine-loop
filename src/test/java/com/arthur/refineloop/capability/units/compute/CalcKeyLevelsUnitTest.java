package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.runtime.validation.FactMetrics;
import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.support.ScreeningFixtures;
import com.arthur.refineloop.capability.support.ValuationFixtures;
import com.arthur.refineloop.data.mapper.DailyMapper;
import com.arthur.refineloop.support.SchemaTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T13 验收：{@code calc_key_levels} 的正常/边界/缺失用例 + 分页与口径断言。
 *
 * <p>断言一律走 {@link FactMetrics} 的指标路径（下游与 L3 校验看到的就是这条路径）。
 */
@DisplayName("calc_key_levels：BATCH 关键档位（未复权）")
class CalcKeyLevelsUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String CODE = "000001.SZ";

    private JdbcTemplate jdbc;
    private CalcKeyLevelsUnit unit;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        unit = newUnit(CalcKeyLevelsUnit.DEFAULT_PAGE_SIZE);
    }

    @Test
    @DisplayName("正常窗口：20 日高低点、ATR14、二倍 ATR 止损、收缩区间逐数值可核")
    void computesLevelsForFullWindow() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 80);
        // 收盘 10 → 10.79×0.01 等差；最后 20 日振幅手算可核
        ScreeningFixtures.dailySeries(jdbc, CODE, dates, "10", "0.01", "0.50", "1.0");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(fact.payload()).containsEntry("price_basis", "unadjusted")
                .containsEntry("data_status", "ok");
        // 最后 20 日：收盘 10.60..10.79，振幅 ±0.5 → support = 10.60-0.50 = 10.10，resistance = 10.79+0.50 = 11.29
        assertThat(metricValue(fact, KeyLevelsFactSchema.LEVELS_SUPPORT)).isEqualByComparingTo("10.10");
        assertThat(metricValue(fact, KeyLevelsFactSchema.LEVELS_RESISTANCE)).isEqualByComparingTo("11.29");
        assertThat(metricUnit(fact, KeyLevelsFactSchema.LEVELS_SUPPORT)).isEqualTo("元");
        // 近 10 日收缩区间：收盘 10.70..10.79 → low = 10.20，high = 11.29
        assertThat(metricValue(fact, KeyLevelsFactSchema.CONTRACTION_LOW)).isEqualByComparingTo("10.20");
        assertThat(metricValue(fact, KeyLevelsFactSchema.CONTRACTION_HIGH)).isEqualByComparingTo("11.29");
        // ATR14：最后 14 日每日 TR = high − low = 1.00（昨收差小于高低差）→ ATR = 1.00
        assertThat(metricValue(fact, KeyLevelsFactSchema.VOLATILITY_ATR)).isEqualByComparingTo("1.0");
        // 止损 = 最后收盘 10.79 − 2×1.00 = 8.79
        assertThat(metricValue(fact, KeyLevelsFactSchema.VOLATILITY_STOP_LOSS)).isEqualByComparingTo("8.79");
        assertThat(metricValue(fact, KeyLevelsFactSchema.WINDOW_SAMPLE_DAYS)).isEqualByComparingTo("80");
        assertThat(fact.notes()).isEmpty();
    }

    @Test
    @DisplayName("ATR 用昨收计算真实波幅：跳空高开时 TR 取高开幅度")
    void trueRangeRespectsGapOpen() {
        // 79 天平稳 + 最后一天跳空：昨收 10.78，高 15，低 14，收 14.5 → TR = max(1, |15-10.78|, |14-10.78|) = 4.22
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 80);
        ScreeningFixtures.dailySeries(jdbc, CODE, dates.subList(0, 79), "10", "0.01", "0.10", "1.0");
        ScreeningFixtures.dailyBar(jdbc, CODE, TRADE_DATE, "14.5", "15", "14", "14.5", "10.78", "100000");

        FactResult fact = single(compute(CODE));

        // 最后 13 天 TR = 0.2，最后一天 4.22 → ATR = (13×0.2 + 4.22)/14
        BigDecimal expected = BigDecimal.valueOf(13L).multiply(BigDecimal.valueOf(0.2))
                .add(BigDecimal.valueOf(4.22))
                .divide(BigDecimal.valueOf(14), 4, java.math.RoundingMode.HALF_UP);
        assertThat(metricValue(fact, KeyLevelsFactSchema.VOLATILITY_ATR)).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("边界豁免：现价不高于两倍 ATR 时止损价不输出并留痕")
    void omitsStopLossWhenPriceBelowTwoAtr() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 80);
        // 振幅 ±30：最后收盘约 10.79，ATR = 60 → 止损 = 10.79 − 120 < 0
        ScreeningFixtures.dailySeries(jdbc, CODE, dates, "10", "0.01", "30", "1.0");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(metricValue(fact, KeyLevelsFactSchema.VOLATILITY_ATR)).isEqualByComparingTo("60");
        assertThat(metricValue(fact, KeyLevelsFactSchema.VOLATILITY_STOP_LOSS)).isNull();
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("边界豁免"));
    }

    @Test
    @DisplayName("窗口不足满窗：DEGRADED，仍输出基于实际窗口的档位")
    void degradesWhenWindowShorterThanFull() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 40);
        ScreeningFixtures.dailySeries(jdbc, CODE, dates, "10", "0.01", "0.50", "1.0");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(fact.payload()).containsEntry("data_status", "degraded");
        assertThat(metricValue(fact, KeyLevelsFactSchema.WINDOW_SAMPLE_DAYS)).isEqualByComparingTo("40");
        // 20 日窗口 = 后 20 根 K 线：min close 10.20 → support = 9.70
        assertThat(metricValue(fact, KeyLevelsFactSchema.LEVELS_SUPPORT)).isEqualByComparingTo("9.70");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("不足满窗"));
    }

    @Test
    @DisplayName("窗口过短（低于最小可用值）：MISSING 且不输出任何指标块")
    void marksMissingWhenBarsBelowMinimum() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 15);
        ScreeningFixtures.dailySeries(jdbc, CODE, dates, "10", "0.01", "0.50", "1.0");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.MISSING);
        assertThat(fact.payload()).containsEntry("data_status", "missing")
                .doesNotContainKeys("levels", "volatility", "contraction", "window");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("不足以计算"));
    }

    @Test
    @DisplayName("窗口内整段缺行：MISSING，不沿用历史档位")
    void marksMissingWhenNoBars() {
        ValuationFixtures.stock(jdbc, CODE, "无行情");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.MISSING);
        assertThat(fact.payload()).doesNotContainKey("levels");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("缺行"));
    }

    @Test
    @DisplayName("分页：页大小 2、池 5 只时不重不漏且不跨页串数据")
    void pagesDoNotMixStocks() {
        unit = newUnit(2);
        String[] codes = {"000001.SZ", "000002.SZ", "000003.SZ", "000004.SZ", "000005.SZ"};
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 80);
        for (int i = 0; i < codes.length; i++) {
            ValuationFixtures.stock(jdbc, codes[i], "标的" + i);
            ScreeningFixtures.dailySeries(jdbc, codes[i], dates,
                    String.valueOf(10 + i), "0.01", "0.50", "1.0");
        }

        BatchFactResult result = unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"),
                StockPool.of("TEST", List.of(codes)));

        assertThat(result.size()).isEqualTo(5);
        for (int i = 0; i < codes.length; i++) {
            String code = codes[i];
            FactResult fact = result.facts().stream()
                    .filter(f -> code.equals(f.tsCode()))
                    .findFirst().orElseThrow();
            assertThat(metricValue(fact, KeyLevelsFactSchema.LEVELS_SUPPORT))
                    .isEqualByComparingTo(BigDecimal.valueOf(10 + i).subtract(BigDecimal.valueOf(0.5))
                            .add(BigDecimal.valueOf(0.60)));
        }
    }

    @Test
    @DisplayName("空池：返回空结果，不报错")
    void emptyPoolYieldsEmptyResult() {
        assertThat(unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"),
                StockPool.of("EMPTY", List.of())).size()).isZero();
    }

    @Test
    @DisplayName("窗口起点：交易日往前推 130 个自然日")
    void windowStartIsFixedNaturalDays() {
        assertThat(CalcKeyLevelsUnit.windowStart("20261126")).isEqualTo("20260719");
        assertThat(CalcKeyLevelsUnit.windowStart("20240301")).isEqualTo("20231023");
    }

    @Test
    @DisplayName("非法页大小：构造期即拒绝")
    void rejectsNonPositivePageSize() {
        assertThatThrownBy(() -> newUnit(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pageSize");
    }

    // ================================================================ 夹具

    private CalcKeyLevelsUnit newUnit(int pageSize) {
        return new CalcKeyLevelsUnit(SchemaTestSupport.mapper(jdbc, DailyMapper.class), pageSize);
    }

    private BatchFactResult compute(String... codes) {
        return unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"), StockPool.of("TEST", List.of(codes)));
    }

    private static FactResult single(BatchFactResult result) {
        assertThat(result.size()).isEqualTo(1);
        return result.facts().get(0);
    }

    private static BigDecimal metricValue(FactResult fact, String path) {
        FactMetrics.Metric metric = FactMetrics.flatten(fact.payload()).get(path);
        return metric == null ? null : metric.value();
    }

    private static String metricUnit(FactResult fact, String path) {
        FactMetrics.Metric metric = FactMetrics.flatten(fact.payload()).get(path);
        return metric == null ? null : metric.unit();
    }
}
