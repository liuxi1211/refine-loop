package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.support.ScreeningFixtures;
import com.arthur.refineloop.capability.support.ValuationFixtures;
import com.arthur.refineloop.config.ScreeningProperties;
import com.arthur.refineloop.data.mapper.FinaAuditMapper;
import com.arthur.refineloop.data.mapper.FinaIndicatorMapper;
import com.arthur.refineloop.data.mapper.PledgeStatMapper;
import com.arthur.refineloop.data.mapper.ShareFloatMapper;
import com.arthur.refineloop.data.mapper.StkHolderNumberMapper;
import com.arthur.refineloop.support.SchemaTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T13 验收：{@code screen_financial_redflag} 的五类红旗、部分覆盖降级与边界用例。
 */
@DisplayName("screen_financial_redflag：S2 硬伤剔除")
class ScreenFinancialRedflagUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String CODE = "000001.SZ";

    private JdbcTemplate jdbc;
    private ScreenFinancialRedflagUnit unit;
    private ScreeningProperties properties;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        properties = new ScreeningProperties();
        unit = newUnit(ScreenFinancialRedflagUnit.DEFAULT_PAGE_SIZE);
    }

    @Test
    @DisplayName("五类红旗全命中：passed=false，红旗逐项含类型与数据日期")
    void flagsAllFiveRedFlags() {
        ValuationFixtures.stock(jdbc, CODE, "问题股");
        ScreeningFixtures.pledgeStat(jdbc, CODE, "20260930", "50");
        ScreeningFixtures.shareFloat(jdbc, CODE, "20261210", "15");
        ScreeningFixtures.finaAudit(jdbc, CODE, "20251231", "20260330", "带强调事项段的无保留意见");
        ScreeningFixtures.finaIndicator(jdbc, CODE, "20260630", "5", "10", "-8");
        ScreeningFixtures.finaIndicator(jdbc, CODE, "20260930", "5", "10", "-5");
        ScreeningFixtures.holderNumber(jdbc, CODE, "20260630", "1000");
        ScreeningFixtures.holderNumber(jdbc, CODE, "20260930", "1400");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(fact.payload()).containsEntry(RedFlagFactSchema.PASSED, false)
                .containsEntry("data_status", "ok");
        Set<String> types = typesOf(fact);
        assertThat(types).containsExactlyInAnyOrder(
                RedFlagFactSchema.FLAG_PLEDGE_HIGH,
                RedFlagFactSchema.FLAG_SHARE_FLOAT_NEAR,
                RedFlagFactSchema.FLAG_AUDIT_NON_STANDARD,
                RedFlagFactSchema.FLAG_CONSECUTIVE_DECLINE,
                RedFlagFactSchema.FLAG_HOLDER_NUM_SURGE);
        assertThat(new HashSet<>(coverageOf(fact).values()))
                .containsOnly(RedFlagFactSchema.COVERED_CHECKED);
        assertThat(fact.notes()).isEmpty();
    }

    @Test
    @DisplayName("全部干净：passed=true，无红旗")
    void passesCleanStock() {
        seedClean(CODE);

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.COMPLETE);
        assertThat(fact.payload()).containsEntry(RedFlagFactSchema.PASSED, true);
        assertThat(fact.payload().get(RedFlagFactSchema.RED_FLAGS)).isEqualTo(List.of());
        assertThat(new HashSet<>(coverageOf(fact).values()))
                .containsOnly(RedFlagFactSchema.COVERED_CHECKED);
    }

    @Test
    @DisplayName("阈值边界：恰好在阈值上不触发红旗（严格大于）")
    void thresholdIsStrict() {
        ValuationFixtures.stock(jdbc, CODE, "边界股");
        ScreeningFixtures.pledgeStat(jdbc, CODE, "20260930", "40");
        ScreeningFixtures.shareFloat(jdbc, CODE, "20261210", "10");
        ScreeningFixtures.finaAudit(jdbc, CODE, "20251231", "20260330", "标准无保留意见");
        ScreeningFixtures.finaIndicator(jdbc, CODE, "20260630", "5", "10", "0");
        ScreeningFixtures.finaIndicator(jdbc, CODE, "20260930", "5", "10", "0");
        ScreeningFixtures.holderNumber(jdbc, CODE, "20260630", "1000");
        ScreeningFixtures.holderNumber(jdbc, CODE, "20260930", "1300");

        FactResult fact = single(compute(CODE));

        assertThat(fact.payload()).containsEntry(RedFlagFactSchema.PASSED, true);
        assertThat(typesOf(fact)).isEmpty();
    }

    @Test
    @DisplayName("部分覆盖降级：质押数据缺失 → 该项未检，其余照判（DEGRADED）")
    void degradesWhenPledgeMissing() {
        seedClean(CODE);
        // 不造质押数据
        jdbc.update("DELETE FROM pledge_stat WHERE ts_code = ?", CODE);

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(fact.payload()).containsEntry(RedFlagFactSchema.PASSED, true);
        assertThat(coverageOf(fact)).containsEntry("pledge", RedFlagFactSchema.COVERED_MISSING);
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("质押"));
    }

    @Test
    @DisplayName("解禁覆盖：有近期记录但未来窗口无解禁 → 已检且无红旗")
    void floatCheckedWithoutUpcoming() {
        seedClean(CODE);
        jdbc.update("DELETE FROM share_float WHERE ts_code = ?", CODE);
        ScreeningFixtures.shareFloat(jdbc, CODE, "20260110", "5");

        FactResult fact = single(compute(CODE));

        assertThat(coverageOf(fact)).containsEntry("share_float", RedFlagFactSchema.COVERED_CHECKED);
        assertThat(typesOf(fact)).isEmpty();
    }

    @Test
    @DisplayName("解禁数据源整表无记录 → 未检并留痕")
    void floatUncoveredWhenSourceEmpty() {
        seedClean(CODE);
        jdbc.update("DELETE FROM share_float WHERE ts_code = ?", CODE);

        FactResult fact = single(compute(CODE));

        assertThat(coverageOf(fact)).containsEntry("share_float", RedFlagFactSchema.COVERED_MISSING);
        assertThat(fact.notes()).anySatisfy(note -> assertThat(note).contains("解禁"));
    }

    @Test
    @DisplayName("报告期不足两期：连续亏损未检；审计意见为空：审计未检")
    void partialCoverageAcrossSources() {
        ValuationFixtures.stock(jdbc, CODE, "数据稀疏股");
        ScreeningFixtures.pledgeStat(jdbc, CODE, "20260930", "10");
        ScreeningFixtures.shareFloat(jdbc, CODE, "20260110", "5");
        ScreeningFixtures.finaAudit(jdbc, CODE, "20251231", "20260330", "");
        ScreeningFixtures.finaIndicator(jdbc, CODE, "20260930", "5", "10", "-5");
        ScreeningFixtures.holderNumber(jdbc, CODE, "20260930", "1000");

        FactResult fact = single(compute(CODE));

        assertThat(fact.dataStatus()).isEqualTo(FactDataStatus.DEGRADED);
        assertThat(fact.payload()).containsEntry(RedFlagFactSchema.PASSED, true);
        Map<String, Object> coverage = coverageOf(fact);
        assertThat(coverage).containsEntry("fina_indicator", RedFlagFactSchema.COVERED_MISSING)
                .containsEntry("audit", RedFlagFactSchema.COVERED_MISSING)
                .containsEntry("holder_number", RedFlagFactSchema.COVERED_MISSING)
                .containsEntry("pledge", RedFlagFactSchema.COVERED_CHECKED)
                .containsEntry("share_float", RedFlagFactSchema.COVERED_CHECKED);
    }

    @Test
    @DisplayName("分页：页大小 2、池 3 只时不重不漏且不跨页串数据")
    void pagesDoNotMixStocks() {
        unit = newUnit(2);
        String[] codes = {"000001.SZ", "000002.SZ", "000003.SZ"};
        for (String code : codes) {
            seedClean(code);
        }
        // 第二只把最新一期质押改成红旗，验证页间不串
        jdbc.update("DELETE FROM pledge_stat WHERE ts_code = ?", codes[1]);
        ScreeningFixtures.pledgeStat(jdbc, codes[1], "20260930", "88");

        BatchFactResult result = unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"),
                StockPool.of("TEST", List.of(codes)));

        assertThat(result.size()).isEqualTo(3);
        assertThat(factOf(result, codes[0]).payload()).containsEntry(RedFlagFactSchema.PASSED, true);
        assertThat(factOf(result, codes[1]).payload()).containsEntry(RedFlagFactSchema.PASSED, false);
        assertThat(factOf(result, codes[2]).payload()).containsEntry(RedFlagFactSchema.PASSED, true);
    }

    @Test
    @DisplayName("空池：返回空结果，不报错")
    void emptyPoolYieldsEmptyResult() {
        assertThat(unit.computeBatch(new FactContext(TRADE_DATE, "run-t13"),
                StockPool.of("EMPTY", List.of())).size()).isZero();
    }

    // ================================================================ 夹具

    /** 一只五源齐全且干净的标的（阈值内）。 */
    private void seedClean(String tsCode) {
        ValuationFixtures.stock(jdbc, tsCode, "干净股");
        ScreeningFixtures.pledgeStat(jdbc, tsCode, "20260930", "10");
        ScreeningFixtures.shareFloat(jdbc, tsCode, "20261210", "5");
        ScreeningFixtures.finaAudit(jdbc, tsCode, "20251231", "20260330", "标准无保留意见");
        ScreeningFixtures.finaIndicator(jdbc, tsCode, "20260630", "10", "15", "8");
        ScreeningFixtures.finaIndicator(jdbc, tsCode, "20260930", "11", "18", "10");
        ScreeningFixtures.holderNumber(jdbc, tsCode, "20260630", "1000");
        ScreeningFixtures.holderNumber(jdbc, tsCode, "20260930", "1050");
    }

    private ScreenFinancialRedflagUnit newUnit(int pageSize) {
        return new ScreenFinancialRedflagUnit(
                SchemaTestSupport.mapper(jdbc, PledgeStatMapper.class),
                SchemaTestSupport.mapper(jdbc, ShareFloatMapper.class),
                SchemaTestSupport.mapper(jdbc, FinaAuditMapper.class),
                SchemaTestSupport.mapper(jdbc, FinaIndicatorMapper.class),
                SchemaTestSupport.mapper(jdbc, StkHolderNumberMapper.class),
                properties, pageSize);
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

    @SuppressWarnings("unchecked")
    private static Set<String> typesOf(FactResult fact) {
        Object flags = fact.payload().get(RedFlagFactSchema.RED_FLAGS);
        return ((List<Map<String, Object>>) flags).stream()
                .map(item -> (String) item.get("type"))
                .collect(Collectors.toCollection(HashSet::new));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> coverageOf(FactResult fact) {
        return (Map<String, Object>) fact.payload().get(RedFlagFactSchema.COVERAGE);
    }
}
