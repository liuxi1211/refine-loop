package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.runtime.CapabilityErrorCode;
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
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.InterpretResult;
import com.arthur.refineloop.capability.support.InterpretFixtures;
import com.arthur.refineloop.common.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T14 验收：{@code interpret_valuation} 的载荷装配（估值事实 + 单元6 结构化摘要的双上游通道）
 * 与解读生命周期（mock LLM + 真实 L3 校验链 + 真实 prompt/Schema/rules 资源）。
 */
@DisplayName("interpret_valuation：估值解读")
class InterpretValuationUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String CODE = "000001.SZ";

    private LlmInvoker invoker;
    private InterpretValuationUnit unit;

    @BeforeEach
    void setUp() {
        invoker = mock(LlmInvoker.class);
        unit = new InterpretValuationUnit(invoker, new PromptTemplateLoader(), realChain(),
                (tradeDate, days) -> "20261203");
    }

    @Test
    @DisplayName("载荷装配：估值事实挂 valuation_fact，业务摘要挂 business_summary")
    void assemblesDualUpstreamPayload() {
        Map<String, Object> payload = unit.buildFactsPayload(bundle(valuationPayload(), businessSummary()));

        assertThat(payload).containsEntry("stock_code", CODE).containsEntry("trade_date", TRADE_DATE);
        assertThat(payload.get(ValuationInterpretSchema.FACT_BLOCK)).isEqualTo(valuationPayload());
        assertThat(payload.get(ValuationInterpretSchema.SUMMARY_BLOCK)).isEqualTo(businessSummary());
        assertThat(payload).doesNotContainKey("notes");
    }

    @Test
    @DisplayName("业务摘要缺席：载荷带 notes 留痕，不阻断解读")
    void keepsNotesWhenSummaryAbsent() {
        Map<String, Object> payload = unit.buildFactsPayload(bundle(valuationPayload(), null));

        assertThat(payload).doesNotContainKey(ValuationInterpretSchema.SUMMARY_BLOCK);
        assertThat(payload.get("notes")).asList().anySatisfy(n -> assertThat((String) n).contains("业务速览"));
    }

    @Test
    @DisplayName("估值事实整体缺失 → 4003（编排缺陷）")
    void throwsWhenValuationFactMissing() {
        ApiException error = catchThrowableOfType(
                () -> unit.buildFactsPayload(FactBundle.builder(CODE, TRADE_DATE, "run-t14").seal()),
                ApiException.class);

        assertThat(error).isNotNull();
        assertThat(error.getCode()).isEqualTo(CapabilityErrorCode.FACT_INVALID.code());
    }

    @Test
    @DisplayName("估值事实 data_status=missing（零指标）→ 4003 快速失败，不烧 LLM 调用")
    void throwsWhenValuationFactHasNoMetrics() {
        Map<String, Object> missing = new LinkedHashMap<>();
        missing.put("ts_code", CODE);
        missing.put("trade_date", TRADE_DATE);
        missing.put("data_status", "missing");
        missing.put("notes", List.of("当日无数据"));
        FactBundle bundle = FactBundle.builder(CODE, TRADE_DATE, "run-t14")
                .put(new FactResult(CODE, "calc_valuation_percentile", "v1.0", "v1.0",
                        FactDataStatus.MISSING, missing, List.of("当日无数据")))
                .seal();

        ApiException error = catchThrowableOfType(() -> unit.buildFactsPayload(bundle), ApiException.class);

        assertThat(error).isNotNull();
        assertThat(error.getCode()).isEqualTo(CapabilityErrorCode.FACT_INVALID.code());
        assertThat(error.getMessage()).contains("MISSING").contains("无可引用指标");
    }

    @Test
    @DisplayName("端到端：合法输出过真实五重校验链；口径摘要与估值事实都进 prompt")
    void passesRealValidationChain() {
        Map<String, Object> block = InterpretFixtures.valuationBlock(CODE, TRADE_DATE, "偏低", "中",
                List.of(InterpretFixtures.used("valuation_fact.percentile_3y.pe_ttm", "18.50", "pct"),
                        InterpretFixtures.used("valuation_fact.loss_ratio_3y", "0.02", "ratio")));
        String report = "## 结论\n估值 [[" + path("percentile_3y.pe_ttm") + "|18.50]]，偏低，主口径 PE。"
                + "\n## 口径适配\n盈利驱动，亏损占比 [[" + path("loss_ratio_3y") + "|0.02]] 很低。"
                + "\n## 位置判断\n窗口覆盖充分。"
                + "\n## 预期解读\n隐含温和增长假设。"
                + "\n## 重估触发\n盈利预期修正。"
                + "\n## 反面证据与数据缺口\n无。";
        when(invoker.invoke(any())).thenReturn(callResult(InterpretFixtures.rawOutput(report, block)));

        InterpretResult result = unit.interpret(bundle(valuationPayload(), businessSummary()));

        assertThat(result.degraded()).isFalse();
        assertThat(result.judgmentBlock()).containsEntry("dimension", "valuation")
                .containsEntry("conclusion", "偏低");
        assertThat(result.judgmentBlock().get("structured_summary")).isInstanceOf(Map.class);
        ArgumentCaptor<LlmCallSpec> captor = ArgumentCaptor.forClass(LlmCallSpec.class);
        verify(invoker, times(1)).invoke(captor.capture());
        assertThat(captor.getValue().systemPrompt())
                .contains(ValuationInterpretSchema.UNIT_ID)
                .contains("valuation_fact.percentile_3y.pe_ttm")
                .contains("profit_driver");
    }

    @Test
    @DisplayName("越界标签 → 错误回喂重试耗尽 → 机械降级")
    void degradesWhenTagOutOfVocabulary() {
        Map<String, Object> block = InterpretFixtures.valuationBlock(CODE, TRADE_DATE, "偏低", "中",
                List.of(InterpretFixtures.used("valuation_fact.percentile_3y.pe_ttm", "18.50", "pct")));
        block.put("logic_tags", List.of("自创标签"));
        String report = "## 结论\n估值 [[" + path("percentile_3y.pe_ttm") + "|18.50]]，偏低。";
        when(invoker.invoke(any())).thenReturn(callResult(InterpretFixtures.rawOutput(report, block)));

        InterpretResult result = unit.interpret(bundle(valuationPayload(), businessSummary()));

        assertThat(result.degraded()).isTrue();
        assertThat(result.judgmentBlock()).containsEntry("degraded", true);
        verify(invoker, times(3)).invoke(any());
    }

    /* ================================================================ 夹具 */

    /** 上游估值事实 payload（T9 SPEC ③ 输出形状：current/percentile_3y/loss_ratio/window）。 */
    private static Map<String, Object> valuationPayload() {
        Map<String, Object> current = new LinkedHashMap<>();
        current.put("pe_ttm", metric(5.2, "倍"));
        current.put("pb", metric(0.58, "倍"));
        Map<String, Object> percentile = new LinkedHashMap<>();
        percentile.put("pe_ttm", metric(18.5, "pct"));
        percentile.put("pb", metric(22.1, "pct"));
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("sample_days", metric(731, "交易日"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts_code", CODE);
        payload.put("trade_date", TRADE_DATE);
        payload.put("data_status", "ok");
        payload.put("current", current);
        payload.put("percentile_3y", percentile);
        payload.put("loss_ratio_3y", metric(0.02, "ratio"));
        payload.put("window", window);
        return payload;
    }

    /** 单元6 的结构化摘要（结构化摘要通道的 payload 形状）。 */
    private static Map<String, Object> businessSummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("main_business", "公司主营零售银行业务");
        summary.put("profit_driver", "收入规模驱动");
        return summary;
    }

    private static String path(String suffix) {
        return ValuationInterpretSchema.FACT_BLOCK + "." + suffix;
    }

    private static Map<String, Object> metric(double value, String unit) {
        Map<String, Object> leaf = new LinkedHashMap<>();
        leaf.put("value", value);
        leaf.put("unit", unit);
        return leaf;
    }

    private static FactBundle bundle(Map<String, Object> valuationPayload, Map<String, Object> summary) {
        FactBundle.Builder builder = FactBundle.builder(CODE, TRADE_DATE, "run-t14")
                .put(new FactResult(CODE, "calc_valuation_percentile", "v1.0", "v1.0",
                        FactDataStatus.COMPLETE, valuationPayload, List.of()));
        if (summary != null) {
            builder.put(new FactResult(CODE, BusinessOverviewFactSchema.UNIT_ID, "v1.0", "v1.0",
                    FactDataStatus.COMPLETE, summary, List.of()));
        }
        return builder.seal();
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
