package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.runtime.llm.LlmCallResult;
import com.arthur.refineloop.capability.runtime.llm.LlmCallSpec;
import com.arthur.refineloop.capability.runtime.llm.LlmInvoker;
import com.arthur.refineloop.capability.runtime.llm.PromptTemplateLoader;
import com.arthur.refineloop.capability.runtime.validation.ClasspathTagVocabulary;
import com.arthur.refineloop.capability.runtime.validation.ValidationChain;
import com.arthur.refineloop.capability.runtime.validation.ValidationValidators;
import com.arthur.refineloop.capability.runtime.validation.rule.JudgmentRuleRegistry;
import com.arthur.refineloop.capability.runtime.validation.rule.JudgmentRuleSetLoader;
import com.arthur.refineloop.capability.runtime.validation.validators.FactsUsageValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.JudgmentRuleValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.ReportNumberScanner;
import com.arthur.refineloop.capability.runtime.validation.validators.SchemaValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.TagVocabularyValidator;
import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.capability.spi.InterpretResult;
import com.arthur.refineloop.capability.support.InterpretFixtures;
import com.arthur.refineloop.capability.support.ScreeningFixtures;
import com.arthur.refineloop.support.SchemaTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T14 验收：{@code interpret_fundamental_quality} 的载荷装配（真实 SQLite + 真实 Mapper）
 * 与解读生命周期（mock LLM + 真实 L3 校验链 + 真实 prompt/Schema/rules 资源）。
 *
 * <p>夹具口径：三期财务指标（扣非同比 10→12→15 加速度 3；营收同比 20→25→30 加速度 5；
 * ROE 14；毛利率 30→29 承压；负债率 45→50 上升），现金流覆盖 0.60→0.80，
 * 流动比率 2.00→1.50，业绩预告「预增 20~40」——全部手算可核。
 */
@DisplayName("interpret_fundamental_quality：财务质量")
class InterpretFundamentalQualityUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String CODE = "000001.SZ";

    private JdbcTemplate jdbc;
    private FundamentalQualityFactAssembler assembler;
    private LlmInvoker invoker;
    private InterpretFundamentalQualityUnit unit;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        assembler = new FundamentalQualityFactAssembler(
                SchemaTestSupport.mapper(jdbc, com.arthur.refineloop.data.mapper.FinaIndicatorMapper.class),
                SchemaTestSupport.mapper(jdbc, com.arthur.refineloop.data.mapper.IncomeMapper.class),
                SchemaTestSupport.mapper(jdbc, com.arthur.refineloop.data.mapper.CashflowMapper.class),
                SchemaTestSupport.mapper(jdbc, com.arthur.refineloop.data.mapper.BalancesheetMapper.class),
                SchemaTestSupport.mapper(jdbc, com.arthur.refineloop.data.mapper.ForecastMapper.class));
        invoker = mock(LlmInvoker.class);
        unit = new InterpretFundamentalQualityUnit(invoker, new PromptTemplateLoader(), realChain(),
                (tradeDate, days) -> "20261203", assembler);
    }

    @Test
    @DisplayName("增长质量三问全量：加速度、现金流覆盖、毛利率/负债率/流动比率、预告逐数值可核")
    void assemblesThreeQuestions() {
        fina();
        ScreeningFixtures.income(jdbc, CODE, "20260630", "1000");
        ScreeningFixtures.income(jdbc, CODE, "20260930", "1000");
        ScreeningFixtures.income(jdbc, CODE, "20251231", "900");
        ScreeningFixtures.cashflow(jdbc, CODE, "20260630", "600");
        ScreeningFixtures.cashflow(jdbc, CODE, "20260930", "800");
        InterpretFixtures.balancesheet(jdbc, CODE, "20260630", "2000", "1000");
        InterpretFixtures.balancesheet(jdbc, CODE, "20260930", "1500", "1000");
        ScreeningFixtures.forecast(jdbc, CODE, "20260930", "20261020", "预增", "20", "40");

        Map<String, Object> payload = assembler.assemble(bundle());

        @SuppressWarnings("unchecked")
        Map<String, Object> growth = (Map<String, Object>) payload.get("growth");
        assertThat(metric(growth, "or_yoy_latest")).isEqualByComparingTo("30");
        assertThat(metric(growth, "or_yoy_prev")).isEqualByComparingTo("25");
        assertThat(metric(growth, "or_yoy_accel")).isEqualByComparingTo("5");
        assertThat(metric(growth, "np_yoy_latest")).isEqualByComparingTo("15");
        assertThat(metric(growth, "np_yoy_accel")).isEqualByComparingTo("3");
        assertThat(metric(growth, "roe_latest")).isEqualByComparingTo("14");

        @SuppressWarnings("unchecked")
        Map<String, Object> quality = (Map<String, Object>) payload.get("quality");
        assertThat(metric(quality, "ocf_np_latest")).isEqualByComparingTo("0.8");
        assertThat(metric(quality, "ocf_np_prev")).isEqualByComparingTo("0.6");
        assertThat(metric(quality, "gross_margin_latest")).isEqualByComparingTo("28");
        assertThat(metric(quality, "gross_margin_prev")).isEqualByComparingTo("29");

        @SuppressWarnings("unchecked")
        Map<String, Object> risk = (Map<String, Object>) payload.get("risk");
        assertThat(metric(risk, "debt_ratio_latest")).isEqualByComparingTo("50");
        assertThat(metric(risk, "debt_ratio_prev")).isEqualByComparingTo("45");
        assertThat(metric(risk, "current_ratio_latest")).isEqualByComparingTo("1.5");
        assertThat(metric(risk, "current_ratio_prev")).isEqualByComparingTo("2.0");

        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = (Map<String, Object>) payload.get("forecast_hint");
        assertThat(forecast).containsEntry("type", "预增");
        assertThat(metric(forecast, "change_min")).isEqualByComparingTo("20");
        assertThat(metric(forecast, "change_max")).isEqualByComparingTo("40");

        @SuppressWarnings("unchecked")
        Map<String, Object> periods = (Map<String, Object>) payload.get("periods");
        assertThat(periods).containsEntry("indicator_latest", "20260930")
                .containsEntry("indicator_prev", "20260630")
                .containsEntry("balancesheet_latest", "20260930")
                .containsEntry("quality_latest", "20260930")
                .containsEntry("forecast_end", "20260930");
    }

    @Test
    @DisplayName("无任何财务数据：三块全部缺席 + 留痕，不编造指标")
    void marksNotesWhenNoFinancials() {
        Map<String, Object> payload = assembler.assemble(bundle());

        assertThat(payload).doesNotContainKeys("growth", "quality", "risk", "forecast_hint", "periods");
        assertThat(payload.get("notes")).asList()
                .anySatisfy(n -> assertThat((String) n).contains("不足两期"));
    }

    @Test
    @DisplayName("只有一期指标：ROE 保留、加速度缺席；利润表无同报告期现金流则覆盖比缺席")
    void keepsSinglePeriodPartialFacts() {
        InterpretFixtures.finaIndicatorQuality(jdbc, CODE, "20260930", "14", "30", "15", "28", "50");
        ScreeningFixtures.income(jdbc, CODE, "20251231", "900");

        Map<String, Object> payload = assembler.assemble(bundle());

        @SuppressWarnings("unchecked")
        Map<String, Object> growth = (Map<String, Object>) payload.get("growth");
        assertThat(metric(growth, "roe_latest")).isEqualByComparingTo("14");
        assertThat(growth).doesNotContainKeys("or_yoy_latest", "np_yoy_accel");
        assertThat(payload).doesNotContainKey("quality");
        assertThat(payload.get("notes")).asList()
                .anySatisfy(n -> assertThat((String) n).contains("交集"));
    }

    @Test
    @DisplayName("端到端：合法输出过真实五重校验链，structured_summary 进判断块")
    void passesRealValidationChain() {
        fina();
        ScreeningFixtures.income(jdbc, CODE, "20260930", "1000");
        ScreeningFixtures.cashflow(jdbc, CODE, "20260930", "800");

        Map<String, Object> block = InterpretFixtures.qualityBlock(CODE, TRADE_DATE, "良", "中",
                List.of(InterpretFixtures.used(FundamentalQualityFactSchema.ROE_LATEST, "14.00", "pct"),
                        InterpretFixtures.used(FundamentalQualityFactSchema.OCF_NP_LATEST, "0.80", "ratio")));
        String report = "## 结论\n增长质量为良。\n## 增长是否真实\n现金流覆盖 [[" + FundamentalQualityFactSchema.OCF_NP_LATEST
                + "|0.80]]。\n## 增长能否持续\nROE [[" + FundamentalQualityFactSchema.ROE_LATEST
                + "|14.00]]。\n## 风险信号\n无。\n## 反面证据与跟踪要点\n观察加速度。";
        when(invoker.invoke(any())).thenReturn(callResult(InterpretFixtures.rawOutput(report, block)));

        InterpretResult result = unit.interpret(bundle());

        assertThat(result.degraded()).isFalse();
        assertThat(result.judgmentBlock()).containsEntry("dimension", "fundamental_quality")
                .containsEntry("conclusion", "良");
        assertThat(result.judgmentBlock().get("structured_summary")).isInstanceOf(Map.class);
        ArgumentCaptor<LlmCallSpec> captor = ArgumentCaptor.forClass(LlmCallSpec.class);
        verify(invoker, times(1)).invoke(captor.capture());
        assertThat(captor.getValue().systemPrompt())
                .contains(FundamentalQualityFactSchema.UNIT_ID)
                .contains(FundamentalQualityFactSchema.OCF_NP_LATEST)
                .contains("0.8");
    }

    @Test
    @DisplayName("编造指标（facts_used 引用不存在的路径）→ 重试耗尽 → 机械降级")
    void degradesWhenFabricatedMetric() {
        Map<String, Object> block = InterpretFixtures.qualityBlock(CODE, TRADE_DATE, "良", "中",
                List.of(InterpretFixtures.used("growth.magic_metric", "15.00", "pct")));
        String report = "## 结论\n增长质量为良。";
        when(invoker.invoke(any())).thenReturn(callResult(InterpretFixtures.rawOutput(report, block)));

        InterpretResult result = unit.interpret(bundle());

        assertThat(result.degraded()).isTrue();
        assertThat(result.judgmentBlock()).containsEntry("degraded", true).containsEntry("confidence", "低");
        verify(invoker, times(3)).invoke(any());
    }

    /* ================================================================ 夹具 */

    /** 三期财务指标（毛利率递减、负债率递增，其余见类注释）。 */
    private void fina() {
        InterpretFixtures.finaIndicatorQuality(jdbc, CODE, "20260331", "10", "20", "10", "30", "40");
        InterpretFixtures.finaIndicatorQuality(jdbc, CODE, "20260630", "12", "25", "12", "29", "45");
        InterpretFixtures.finaIndicatorQuality(jdbc, CODE, "20260930", "14", "30", "15", "28", "50");
    }

    private FactBundle bundle() {
        return FactBundle.builder(CODE, TRADE_DATE, "run-t14").seal();
    }

    private static BigDecimal metric(Map<String, Object> block, String key) {
        @SuppressWarnings("unchecked")
        Map<String, Object> leaf = (Map<String, Object>) block.get(key);
        return new BigDecimal(String.valueOf(leaf.get("value")));
    }

    private static ValidationChain realChain() {
        return new ValidationChain(new ValidationValidators(
                new SchemaValidator(),
                new FactsUsageValidator(),
                new TagVocabularyValidator(new ClasspathTagVocabulary()),
                new JudgmentRuleValidator(new JudgmentRuleSetLoader(),
                        new JudgmentRuleRegistry(List.of())),
                new ReportNumberScanner()));
    }

    private static LlmCallResult callResult(String content) {
        return new LlmCallResult(content, "test-model", 10, 20, 30,
                new BigDecimal("0.00005"), 1, 12L);
    }
}
