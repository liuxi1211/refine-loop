package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.runtime.validation.FactMetrics;
import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.support.ScreeningFixtures;
import com.arthur.refineloop.capability.support.ValuationFixtures;
import com.arthur.refineloop.config.JudgmentProperties;
import com.arthur.refineloop.data.mapper.DailyMapper;
import com.arthur.refineloop.data.mapper.IndexDailyMapper;
import com.arthur.refineloop.support.SchemaTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T13 验收：{@code calc_trend_strength} 的正常/边界/缺失用例 + 分页与横截面分位断言。
 *
 * <p>行情夹具为「指数从 100 线性到 109.96、强势股涨幅严格大于指数、同步股与指数同幅」——
 * RS 比率与池内分位全部手算可核。
 */
@DisplayName("calc_trend_strength：BATCH 趋势强度（后复权 + RS 横截面）")
class CalcTrendStrengthUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String INDEX = "000300.SH";
    private static final String STRONG = "000001.SZ";
    private static final String SYNC = "000002.SZ";

    private JdbcTemplate jdbc;
    private CalcTrendStrengthUnit unit;
    private JudgmentProperties judgmentProperties;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        judgmentProperties = new JudgmentProperties();
        unit = newUnit(CalcTrendStrengthUnit.DEFAULT_PAGE_SIZE);
    }

    @Test
    @DisplayName("正常窗口：四均线全站上、区间位置 1、RS 比率与池内分位手算可核")
    void computesTrendForFullWindow() {
        seedMarket(250);

        BatchFactResult result = compute(STRONG, SYNC);
        assertThat(result.size()).isEqualTo(2);

        FactResult strong = factOf(result, STRONG);
        assertThat(strong.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(strong.payload()).containsEntry("price_basis", "adjusted")
                .containsEntry("data_status", "ok");
        // 严格上升序列：四条均线全部站上
        assertThat(metricValue(strong, TrendFactSchema.MA_ABOVE_COUNT)).isEqualByComparingTo("4");
        assertThat(metricValue(strong, TrendFactSchema.MA_COUNT_BASIS)).isEqualByComparingTo("4");
        // 收盘即窗口最高：区间位置 1，高点距离 0
        assertThat(metricValue(strong, TrendFactSchema.RANGE_POSITION)).isEqualByComparingTo("1");
        assertThat(metricValue(strong, TrendFactSchema.DIST_52W_HIGH)).isEqualByComparingTo("0");
        // rs_ratio = (1 + 0.498) / (1 + 0.0996) = 1.3623
        assertThat(metricValue(strong, TrendFactSchema.RS_RATIO)).isEqualByComparingTo("1.3623");
        // 池内两样本，强势股是最大值 → 分位 100
        assertThat(metricValue(strong, TrendFactSchema.RS_PERCENTILE)).isEqualByComparingTo("100.00");
        assertThat(metricUnit(strong, TrendFactSchema.RS_PERCENTILE)).isEqualTo("pct");

        FactResult sync = factOf(result, SYNC);
        // 同步股：rs_ratio = 1.0000，池内分位 50
        assertThat(metricValue(sync, TrendFactSchema.RS_RATIO)).isEqualByComparingTo("1.0");
        assertThat(metricValue(sync, TrendFactSchema.RS_PERCENTILE)).isEqualByComparingTo("50.00");
        // 上升趋势中，后期周振幅（相对均值）小于前期 → 收缩比 < 1 且可算
        assertThat(metricValue(sync, TrendFactSchema.CONTRACTION_RATIO)).isNotNull().isLessThan(BigDecimal.ONE);
        assertThat(metricValue(sync, TrendFactSchema.WINDOW_SAMPLE_DAYS)).isEqualByComparingTo("250");
    }

    @Test
    @DisplayName("窗口不足满窗：DEGRADED，均线只对可算周期计数（basis 如实标注）")
    void degradesWhenWindowShorterThanFull() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 100);
        seedIndex(dates);
        seedStock(SYNC, dates, "10", "0.004");

        FactResult fact = single(compute(SYNC));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(fact.payload()).containsEntry("data_status", "degraded");
        // 100 根只够 MA20/MA60
        assertThat(metricValue(fact, TrendFactSchema.MA_ABOVE_COUNT)).isEqualByComparingTo("2");
        assertThat(metricValue(fact, TrendFactSchema.MA_COUNT_BASIS)).isEqualByComparingTo("2");
        assertThat(metricValue(fact, TrendFactSchema.WINDOW_SAMPLE_DAYS)).isEqualByComparingTo("100");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("不足满窗"));
    }

    @Test
    @DisplayName("窗口过短（低于最小可用值）：MISSING，不输出指标块")
    void marksMissingWhenBarsBelowMinimum() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 50);
        seedIndex(dates);
        seedStock(SYNC, dates, "10", "0.004");

        FactResult fact = single(compute(SYNC));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.MISSING);
        assertThat(fact.payload()).containsEntry("data_status", "missing")
                .doesNotContainKeys("trend", "volume", "window");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("不足以计算"));
    }

    @Test
    @DisplayName("整段缺行：MISSING，不沿用历史窗口")
    void marksMissingWhenNoBars() {
        ValuationFixtures.stock(jdbc, STRONG, "无行情");
        FactResult fact = single(compute(STRONG));
        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.MISSING);
        assertThat(fact.payload()).doesNotContainKey("trend");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("缺行"));
    }

    @Test
    @DisplayName("基准缺失：RS 比率与分位不输出并留痕，其余指标照常（COMPLETE）")
    void omitsRsWhenBenchmarkMissing() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 250);
        seedStock(SYNC, dates, "10", "0.004");

        FactResult fact = single(compute(SYNC));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(metricValue(fact, TrendFactSchema.RS_RATIO)).isNull();
        assertThat(metricValue(fact, TrendFactSchema.RS_PERCENTILE)).isNull();
        assertThat(fact.payload().get("trend")).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> trend = (Map<String, Object>) fact.payload().get("trend");
        assertThat(trend).doesNotContainKeys("rs_ratio", "rs_percentile");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("基准指数序列缺失"));
    }

    @Test
    @DisplayName("复权因子部分缺失：相应行按未复权价参与计算并留痕")
    void notesMissingAdjustmentFactor() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 250);
        seedIndex(dates);
        seedStock(SYNC, dates, "10", "0.004");
        // 抹掉一部分复权因子
        jdbc.update("DELETE FROM adj_factor WHERE ts_code = ? AND trade_date <= ?",
                SYNC, dates.get(10));

        FactResult fact = single(compute(SYNC));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("复权因子"));
    }

    @Test
    @DisplayName("平台期：区间位置不适用（省略并留痕），均线站位为零")
    void omitsRangePositionWhenFlat() {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 250);
        seedIndex(dates);
        seedStock(SYNC, dates, "10", "0");

        FactResult fact = single(compute(SYNC));

        assertThat(metricValue(fact, TrendFactSchema.RANGE_POSITION)).isNull();
        assertThat(metricValue(fact, TrendFactSchema.MA_ABOVE_COUNT)).isEqualByComparingTo("0");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("区间位置不适用"));
    }

    @Test
    @DisplayName("分页：页大小 1 与整池计算结果一致（分位不受分页影响）")
    void paginationDoesNotChangePercentiles() {
        seedMarket(250);
        BatchFactResult paged = newUnit(1).computeBatch(
                new FactContext(TRADE_DATE, "run-t13"), StockPool.of("TEST", List.of(STRONG, SYNC)));

        FactResult strong = factOf(paged, STRONG);
        assertThat(metricValue(strong, TrendFactSchema.RS_PERCENTILE)).isEqualByComparingTo("100.00");
        assertThat(metricValue(strong, TrendFactSchema.RS_RATIO)).isEqualByComparingTo("1.3623");
    }

    @Test
    @DisplayName("空池：返回空结果，不报错")
    void emptyPoolYieldsEmptyResult() {
        assertThat(unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"),
                StockPool.of("EMPTY", List.of())).size()).isZero();
    }

    @Test
    @DisplayName("窗口起点：交易日往前推 400 个自然日")
    void windowStartIsFixedNaturalDays() {
        assertThat(CalcTrendStrengthUnit.windowStart("20261126")).isEqualTo("20251022");
    }

    // ================================================================ 夹具

    private void seedMarket(int days) {
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, days);
        seedIndex(dates);
        seedStock(STRONG, dates, "10", "0.02");
        seedStock(SYNC, dates, "10", "0.004");
    }

    /** 指数从 100 线性到 100 + 0.04×(n−1)（250 日 = 109.96，区间收益 0.0996）。 */
    private void seedIndex(List<String> dates) {
        List<Object[]> batch = new ArrayList<>(dates.size());
        for (int i = 0; i < dates.size(); i++) {
            batch.add(new Object[]{INDEX, dates.get(i),
                    BigDecimal.valueOf(100).add(BigDecimal.valueOf(0.04).multiply(BigDecimal.valueOf(i)))});
        }
        jdbc.batchUpdate("INSERT INTO index_daily (ts_code, trade_date, close) VALUES (?, ?, ?)", batch);
    }

    /** 个股后复权因子恒 1，收盘从 base 线性上升。 */
    private void seedStock(String tsCode, List<String> dates, String base, String step) {
        ScreeningFixtures.dailySeries(jdbc, tsCode, dates, base, step, "0.10", "1.0");
    }

    private CalcTrendStrengthUnit newUnit(int pageSize) {
        return new CalcTrendStrengthUnit(
                SchemaTestSupport.mapper(jdbc, DailyMapper.class),
                SchemaTestSupport.mapper(jdbc, IndexDailyMapper.class),
                judgmentProperties, pageSize);
    }

    private BatchFactResult compute(String... codes) {
        return unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"), StockPool.of("TEST", List.of(codes)));
    }

    private static FactResult single(BatchFactResult result) {
        assertThat(result.size()).isEqualTo(1);
        return result.facts().get(0);
    }

    private static FactResult factOf(BatchFactResult result, String tsCode) {
        return result.facts().stream()
                .filter(f -> tsCode.equals(f.tsCode()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未产出标的 " + tsCode + " 的事实"));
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
