package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.runtime.validation.FactMetrics;
import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.support.ScreeningFixtures;
import com.arthur.refineloop.capability.support.ValuationFixtures;
import com.arthur.refineloop.config.ScoringProperties;
import com.arthur.refineloop.data.mapper.CashflowMapper;
import com.arthur.refineloop.data.mapper.ExpressMapper;
import com.arthur.refineloop.data.mapper.FinaIndicatorMapper;
import com.arthur.refineloop.data.mapper.ForecastMapper;
import com.arthur.refineloop.data.mapper.IncomeMapper;
import com.arthur.refineloop.support.SchemaTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T13 验收：{@code calc_growth_screen} 的正常/边界/缺失用例。
 *
 * <p>夹具口径：三期报告（扣非同比 10→12→15、营收同比 20→25→30、ROE 12→13→14），
 * 加速度 = 15 − 12 = 3；成长分默认上限下手算可核 = 0.7567。
 */
@DisplayName("calc_growth_screen：BATCH 成长筛选")
class CalcGrowthScreenUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String CODE = "000001.SZ";

    private JdbcTemplate jdbc;
    private CalcGrowthScreenUnit unit;
    private ScoringProperties scoring;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        scoring = new ScoringProperties();
        unit = newUnit(CalcGrowthScreenUnit.DEFAULT_PAGE_SIZE);
    }

    @Test
    @DisplayName("正常三期：同比、加速度、盈利质量、ROE、成长分逐数值可核；披露提示在位")
    void computesGrowthForThreePeriods() {
        ValuationFixtures.stock(jdbc, CODE, "成长股");
        fina(CODE, "20260331", "12", "20", "12");
        fina(CODE, "20260630", "13", "25", "12");
        fina(CODE, "20260930", "14", "30", "15");
        ScreeningFixtures.cashflow(jdbc, CODE, "20260930", "800");
        ScreeningFixtures.income(jdbc, CODE, "20260930", "1000");
        ScreeningFixtures.forecast(jdbc, CODE, "20260930", "20261020", "预增", "20", "40");
        ScreeningFixtures.express(jdbc, CODE, "20260930", "20261015", "18");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(fact.payload()).containsEntry("data_status", "ok");
        assertThat(metricValue(fact, GrowthFactSchema.REV_YOY)).isEqualByComparingTo("30");
        assertThat(metricValue(fact, GrowthFactSchema.NP_YOY)).isEqualByComparingTo("15");
        assertThat(metricValue(fact, GrowthFactSchema.ACCELERATION)).isEqualByComparingTo("3");
        assertThat(metricValue(fact, GrowthFactSchema.OCF_NP_RATIO)).isEqualByComparingTo("0.8");
        assertThat(metricValue(fact, GrowthFactSchema.ROE)).isEqualByComparingTo("14");
        // 0.3×1 + 0.3×0.5 + 0.2×0.6 + 0.2×(14/15) = 0.7567
        assertThat(metricValue(fact, GrowthFactSchema.GROWTH_SCORE)).isEqualByComparingTo("0.7567");
        assertThat(metricUnit(fact, GrowthFactSchema.GROWTH_SCORE)).isEqualTo("ratio");
        assertThat(metricValue(fact, GrowthFactSchema.FORECAST_TYPE_CHANGE_MIN)).isEqualByComparingTo("20");
        assertThat(metricValue(fact, GrowthFactSchema.FORECAST_TYPE_CHANGE_MAX)).isEqualByComparingTo("40");
        assertThat(metricValue(fact, GrowthFactSchema.EXPRESS_YOY)).isEqualByComparingTo("18");
        assertThat(fact.payload().get("forecast_hint")).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = (Map<String, Object>) fact.payload().get("forecast_hint");
        assertThat(forecast).containsEntry("type", "预增");
        assertThat(fact.notes()).isEmpty();
    }

    @Test
    @DisplayName("无财务指标行：MISSING，不输出 growth 块")
    void marksMissingWhenNoIndicators() {
        ValuationFixtures.stock(jdbc, CODE, "无财报");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.MISSING);
        assertThat(fact.payload()).containsEntry("data_status", "missing").doesNotContainKey("growth");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("无财务指标"));
    }

    @Test
    @DisplayName("最新报告期过期：DEGRADED 并留痕")
    void degradesWhenLatestPeriodStale() {
        ValuationFixtures.stock(jdbc, CODE, "停更股");
        fina(CODE, "20240930", "10", "5", "8");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("过期"));
        assertThat(metricValue(fact, GrowthFactSchema.ROE)).isEqualByComparingTo("10");
    }

    @Test
    @DisplayName("仅一期报告：加速度省略，成长分按可得分量重归一并留痕")
    void renormalizesWhenAccelerationMissing() {
        ValuationFixtures.stock(jdbc, CODE, "新股");
        fina(CODE, "20260930", "14", "30", "15");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(metricValue(fact, GrowthFactSchema.ACCELERATION)).isNull();
        // (0.3×1 + 0.3×0.5 + 0.2×(14/15)) / 0.8 = 0.7958
        assertThat(metricValue(fact, GrowthFactSchema.GROWTH_SCORE)).isEqualByComparingTo("0.7958");
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("重归一"));
    }

    @Test
    @DisplayName("同期净利润非正：盈利质量比率不适用并留痕")
    void omitsOcfRatioWhenIncomeNegative() {
        ValuationFixtures.stock(jdbc, CODE, "亏损股");
        fina(CODE, "20260930", "14", "30", "15");
        ScreeningFixtures.cashflow(jdbc, CODE, "20260930", "800");
        ScreeningFixtures.income(jdbc, CODE, "20260930", "-500");

        FactResult fact = single(compute(CODE));

        assertThat(metricValue(fact, GrowthFactSchema.OCF_NP_RATIO)).isNull();
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("净利润非正"));
    }

    @Test
    @DisplayName("现金流量表缺行：盈利质量比率省略并留痕，其余照常")
    void omitsOcfRatioWhenCashflowMissing() {
        ValuationFixtures.stock(jdbc, CODE, "缺现金流");
        fina(CODE, "20260930", "14", "30", "15");
        ScreeningFixtures.income(jdbc, CODE, "20260930", "1000");

        FactResult fact = single(compute(CODE));

        assertThat(metricValue(fact, GrowthFactSchema.OCF_NP_RATIO)).isNull();
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("现金流"));
        // 单期报告：加速度缺失 → 重归一 (0.3×1 + 0.3×0.5 + 0.2×(14/15)) / 0.8
        assertThat(metricValue(fact, GrowthFactSchema.GROWTH_SCORE)).isEqualByComparingTo("0.7958");
    }

    @Test
    @DisplayName("分页：页大小 2、池 3 只时不重不漏且不跨页串数据")
    void pagesDoNotMixStocks() {
        unit = newUnit(2);
        String[] codes = {"000001.SZ", "000002.SZ", "000003.SZ"};
        for (int i = 0; i < codes.length; i++) {
            ValuationFixtures.stock(jdbc, codes[i], "标的" + i);
            fina(codes[i], "20260930", "14", "30", String.valueOf(10 + i));
        }

        BatchFactResult result = unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"),
                StockPool.of("TEST", List.of(codes)));

        assertThat(result.size()).isEqualTo(3);
        for (int i = 0; i < codes.length; i++) {
            FactResult fact = factOf(result, codes[i]);
            assertThat(metricValue(fact, GrowthFactSchema.NP_YOY)).isEqualByComparingTo(String.valueOf(10 + i));
        }
    }

    @Test
    @DisplayName("空池：返回空结果，不报错")
    void emptyPoolYieldsEmptyResult() {
        assertThat(unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"),
                StockPool.of("EMPTY", List.of())).size()).isZero();
    }

    @Test
    @DisplayName("窗口起点：交易日往前推 900 个自然日（约 8 个季度）")
    void windowStartIsFixedNaturalDays() {
        assertThat(CalcGrowthScreenUnit.windowStart("20261126")).isEqualTo("20240609");
    }

    // ================================================================ 夹具

    private CalcGrowthScreenUnit newUnit(int pageSize) {
        return new CalcGrowthScreenUnit(
                SchemaTestSupport.mapper(jdbc, FinaIndicatorMapper.class),
                SchemaTestSupport.mapper(jdbc, CashflowMapper.class),
                SchemaTestSupport.mapper(jdbc, IncomeMapper.class),
                SchemaTestSupport.mapper(jdbc, ForecastMapper.class),
                SchemaTestSupport.mapper(jdbc, ExpressMapper.class),
                scoring, pageSize);
    }

    private void fina(String tsCode, String endDate, String roe, String orYoy, String dtYoy) {
        ScreeningFixtures.finaIndicator(jdbc, tsCode, endDate, roe, orYoy, dtYoy);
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
