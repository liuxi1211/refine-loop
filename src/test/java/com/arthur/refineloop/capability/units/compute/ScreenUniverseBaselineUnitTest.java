package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.runtime.validation.FactMetrics;
import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.support.ScreeningFixtures;
import com.arthur.refineloop.capability.support.ValuationFixtures;
import com.arthur.refineloop.config.ScreeningProperties;
import com.arthur.refineloop.config.ScoringProperties;
import com.arthur.refineloop.data.mapper.DailyBasicMapper;
import com.arthur.refineloop.data.mapper.DailyMapper;
import com.arthur.refineloop.data.mapper.StockBasicMapper;
import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.data.mapper.UnitFactMapper;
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
 * T13 验收：{@code screen_universe_baseline} 的硬过滤、缺因子重归一与分页用例。
 *
 * <p>夹具：两只通过者（成交额 1 亿 / 2 亿）、ST、停牌、次新、小额、小市值、缺行情各一只，
 * 过滤明细与排序分手算可核。
 */
@DisplayName("screen_universe_baseline：S1 末尾过滤 + 初筛排序")
class ScreenUniverseBaselineUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String RUN = "run-t13";
    private static final String GOOD = "000001.SZ";
    private static final String BIG = "000002.SZ";

    private JdbcTemplate jdbc;
    private ScreenUniverseBaselineUnit unit;
    private ScreeningProperties screening;
    private ScoringProperties scoring;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        screening = new ScreeningProperties();
        scoring = new ScoringProperties();
        unit = newUnit(ScreenUniverseBaselineUnit.DEFAULT_PAGE_SIZE);
    }

    @Test
    @DisplayName("全池扫描：过滤明细逐项可核，通过者按四因子加权排序")
    void filtersAndScoresWholePool() {
        seedGood(GOOD, "100000");
        seedGood(BIG, "200000");
        ValuationFixtures.stock(jdbc, "600001.SH", "ST 差");
        ValuationFixtures.stock(jdbc, "600002.SH", "停牌股");
        ScreeningFixtures.suspend(jdbc, "600002.SH", TRADE_DATE, "S");
        jdbc.update("INSERT INTO stock_basic (ts_code, symbol, name, market, exchange, list_status, list_date) "
                + "VALUES ('600003.SH', '600003', '次新股', '主板', 'SSE', 'L', '20260601')");
        ValuationFixtures.stock(jdbc, "600004.SH", "小额股");
        ScreeningFixtures.dailyBar(jdbc, "600004.SH", TRADE_DATE, "10", "10", "10", "10", "10", "10000");
        ScreeningFixtures.dailyBasic(jdbc, "600004.SH", TRADE_DATE, "300000");
        ValuationFixtures.stock(jdbc, "600005.SH", "小市值股");
        ScreeningFixtures.dailyBar(jdbc, "600005.SH", TRADE_DATE, "10", "10", "10", "10", "10", "100000");
        ScreeningFixtures.dailyBasic(jdbc, "600005.SH", TRADE_DATE, "100000");
        seedRunFacts(GOOD, "80", "0.6", "20");
        seedRunFacts(BIG, "80", "0.6", "20");

        BatchFactResult result = compute(GOOD, BIG, "600001.SH", "600002.SH",
                "600003.SH", "600004.SH", "600005.SH");
        assertThat(result.size()).isEqualTo(7);

        FactResult good = factOf(result, GOOD);
        assertThat(good.payload()).containsEntry(BaselineFactSchema.PASSED, true)
                .containsEntry("data_status", "ok");
        assertThat(filtersOf(good)).containsEntry(BaselineFactSchema.FILTER_ST, true)
                .containsEntry(BaselineFactSchema.FILTER_SUSPENDED, true)
                .containsEntry(BaselineFactSchema.FILTER_LIST_AGE, true)
                .containsEntry(BaselineFactSchema.FILTER_AMOUNT, true)
                .containsEntry(BaselineFactSchema.FILTER_CIRC_MV, true);
        // amount 归一 0；trend 0.8；growth 0.6；valuation 1−0.2=0.8 → 均分 0.25 → 0.55
        assertThat(metricValue(good, BaselineFactSchema.RANK_SCORE)).isEqualByComparingTo("0.55");
        assertThat(metricUnit(good, BaselineFactSchema.RANK_SCORE)).isEqualTo("ratio");
        // 权重版本落进 score_detail（可解释铁律）
        assertThat(detailOf(good)).containsEntry(BaselineFactSchema.WEIGHT_VERSION, "v1.0");
        Map<String, Object> detail = detailOf(good);
        assertThat(detail.get(BaselineFactSchema.FACTOR_AMOUNT)).isNotNull();
        assertThat(metricValue(good, BaselineFactSchema.SCORE_DETAIL + ".trend"))
                .isEqualByComparingTo("0.8");
        assertThat(metricValue(good, BaselineFactSchema.SCORE_DETAIL + ".valuation"))
                .isEqualByComparingTo("0.8");

        // 成交额最大者归一为 1 → 排序分 0.80
        FactResult big = factOf(result, BIG);
        assertThat(metricValue(big, BaselineFactSchema.RANK_SCORE)).isEqualByComparingTo("0.80");

        // 各硬伤逐项
        assertThat(factOf(result, "600001.SH").payload()).containsEntry(BaselineFactSchema.PASSED, false);
        assertThat(filtersOf(factOf(result, "600001.SH"))).containsEntry(BaselineFactSchema.FILTER_ST, false);
        FactResult suspended = factOf(result, "600002.SH");
        assertThat(suspended.payload()).containsEntry(BaselineFactSchema.PASSED, false);
        assertThat(filtersOf(suspended)).containsEntry(BaselineFactSchema.FILTER_SUSPENDED, false);
        FactResult recent = factOf(result, "600003.SH");
        assertThat(filtersOf(recent)).containsEntry(BaselineFactSchema.FILTER_LIST_AGE, false);
        FactResult poor = factOf(result, "600004.SH");
        assertThat(filtersOf(poor)).containsEntry(BaselineFactSchema.FILTER_AMOUNT, false);
        FactResult tiny = factOf(result, "600005.SH");
        assertThat(filtersOf(tiny)).containsEntry(BaselineFactSchema.FILTER_CIRC_MV, false);
        // 未通过者不产排序分
        assertThat(metricValue(factOf(result, "600001.SH"), BaselineFactSchema.RANK_SCORE)).isNull();
    }

    @Test
    @DisplayName("缺行情：成交额与市值无法验证 → 保守剔除 + DEGRADED")
    void conservativelyRejectsWhenQuoteMissing() {
        ValuationFixtures.stock(jdbc, GOOD, "无行情股");

        FactResult fact = single(compute(GOOD));

        assertThat(fact.payload()).containsEntry(BaselineFactSchema.PASSED, false);
        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(filtersOf(fact)).containsEntry(BaselineFactSchema.FILTER_AMOUNT, false)
                .containsEntry(BaselineFactSchema.FILTER_CIRC_MV, false);
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("无法验证"));
    }

    @Test
    @DisplayName("缺因子重归一：只有趋势事实时排序分 = 趋势值，且留痕（DEGRADED）")
    void renormalizesWhenFactorsMissing() {
        seedGood(GOOD, "100000");
        seedRunFacts(GOOD, "80", null, null);

        FactResult fact = single(compute(GOOD));

        assertThat(fact.payload()).containsEntry(BaselineFactSchema.PASSED, true);
        assertThat(metricValue(fact, BaselineFactSchema.RANK_SCORE)).isEqualByComparingTo("0.8");
        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("重归一"));
        assertThat(detailOf(fact)).doesNotContainKey(BaselineFactSchema.FACTOR_GROWTH);
    }

    @Test
    @DisplayName("同 run 无任何事实：排序分不输出，仍通过硬过滤（DEGRADED）")
    void omitsScoreWhenNoRunFacts() {
        seedGood(GOOD, "100000");

        FactResult fact = single(compute(GOOD));

        assertThat(fact.payload()).containsEntry(BaselineFactSchema.PASSED, true);
        assertThat(metricValue(fact, BaselineFactSchema.RANK_SCORE)).isNull();
        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("全部因子缺失"));
    }

    @Test
    @DisplayName("同单元多版本事实：取 id 最大（最新）一行")
    void prefersLatestFactVersion() {
        seedGood(GOOD, "100000");
        seedRunFacts(GOOD, "20", null, null);
        // 更晚插入的新版本事实（id 更大）
        seedRunFact(GOOD, "calc_trend_strength", "v2.0", """
                {"trend": {"rs_percentile": {"value": 90, "unit": "pct"}}}""");

        FactResult fact = single(compute(GOOD));

        assertThat(metricValue(fact, BaselineFactSchema.SCORE_DETAIL + ".trend"))
                .isEqualByComparingTo("0.9");
    }

    @Test
    @DisplayName("空 runId：读不到同 run 事实，按缺因子降级，不报错")
    void toleratesBlankRunId() {
        seedGood(GOOD, "100000");

        BatchFactResult result = unit.computeBatch(new FactContext(TRADE_DATE, ""),
                StockPool.of("TEST", List.of(GOOD)));

        FactResult fact = result.facts().get(0);
        assertThat(fact.payload()).containsEntry(BaselineFactSchema.PASSED, true);
        assertThat(metricValue(fact, BaselineFactSchema.RANK_SCORE)).isNull();
    }

    @Test
    @DisplayName("分页：页大小 1 的结果与整池一致（归一不受分页影响）")
    void paginationDoesNotChangeScores() {
        seedGood(GOOD, "100000");
        seedGood(BIG, "200000");
        seedRunFacts(GOOD, "80", "0.6", "20");
        seedRunFacts(BIG, "80", "0.6", "20");

        BatchFactResult paged = newUnit(1).computeBatch(
                new FactContext(TRADE_DATE, RUN), StockPool.of("TEST", List.of(GOOD, BIG)));

        assertThat(metricValue(factOf(paged, GOOD), BaselineFactSchema.RANK_SCORE))
                .isEqualByComparingTo("0.55");
        assertThat(metricValue(factOf(paged, BIG), BaselineFactSchema.RANK_SCORE))
                .isEqualByComparingTo("0.80");
    }

    @Test
    @DisplayName("空池：返回空结果，不报错")
    void emptyPoolYieldsEmptyResult() {
        assertThat(unit.computeBatch(new FactContext(TRADE_DATE, RUN),
                StockPool.of("EMPTY", List.of())).size()).isZero();
    }

    // ================================================================ 夹具

    /** 一只通过全部硬过滤的标的（成交额=amount 千元，流通市值 30 亿）。 */
    private void seedGood(String tsCode, String amountQian) {
        ValuationFixtures.stock(jdbc, tsCode, "好股" + tsCode);
        ScreeningFixtures.dailyBar(jdbc, tsCode, TRADE_DATE, "10", "10", "10", "10", "10", amountQian);
        ScreeningFixtures.dailyBasic(jdbc, tsCode, TRADE_DATE, "300000");
    }

    /** 写同 run 的三个单元事实（version v1.0；null 表示不写该单元）。 */
    private void seedRunFacts(String tsCode, String trendPct, String growthScore, String pePct) {
        if (trendPct != null) {
            seedRunFact(tsCode, BaselineFactSchema.TREND_UNIT_ID, "v1.0",
                    "{\"trend\": {\"rs_percentile\": {\"value\": " + trendPct + ", \"unit\": \"pct\"}}}");
        }
        if (growthScore != null) {
            seedRunFact(tsCode, BaselineFactSchema.GROWTH_UNIT_ID, "v1.0",
                    "{\"growth\": {\"growth_score\": {\"value\": " + growthScore + ", \"unit\": \"ratio\"}}}");
        }
        if (pePct != null) {
            seedRunFact(tsCode, BaselineFactSchema.VALUATION_UNIT_ID, "v1.0",
                    "{\"percentile_3y\": {\"pe_ttm\": {\"value\": " + pePct + ", \"unit\": \"pct\"}}}");
        }
    }

    private void seedRunFact(String tsCode, String unitId, String version, String payload) {
        jdbc.update("INSERT INTO unit_fact (run_id, unit_id, unit_version, schema_version, ts_code, "
                        + "trade_date, payload, data_status, notes) VALUES (?, ?, ?, 'v1.0', ?, ?, ?, "
                        + "'COMPLETE', '[]')",
                RUN, unitId, version, tsCode, TRADE_DATE, payload);
    }

    private ScreenUniverseBaselineUnit newUnit(int pageSize) {
        return new ScreenUniverseBaselineUnit(
                SchemaTestSupport.mapper(jdbc, StockBasicMapper.class),
                SchemaTestSupport.mapper(jdbc, DailyMapper.class),
                SchemaTestSupport.mapper(jdbc, DailyBasicMapper.class),
                SchemaTestSupport.mapper(jdbc, TushareLookupMapper.class),
                SchemaTestSupport.mapper(jdbc, UnitFactMapper.class),
                screening, scoring, pageSize);
    }

    private BatchFactResult compute(String... codes) {
        return unit.computeBatch(new FactContext(TRADE_DATE, RUN), StockPool.of("TEST", List.of(codes)));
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> filtersOf(FactResult fact) {
        return (Map<String, Object>) fact.payload().get(BaselineFactSchema.FILTERS);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> detailOf(FactResult fact) {
        return (Map<String, Object>) fact.payload().get(BaselineFactSchema.SCORE_DETAIL);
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
