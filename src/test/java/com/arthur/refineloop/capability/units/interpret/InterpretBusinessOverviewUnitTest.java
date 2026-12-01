package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.runtime.CapabilityErrorCode;
import com.arthur.refineloop.capability.runtime.TradingDayCalendar;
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
import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.data.mapper.BalancesheetMapper;
import com.arthur.refineloop.data.mapper.FinaMainbzMapper;
import com.arthur.refineloop.data.mapper.StockBasicMapper;
import com.arthur.refineloop.data.mapper.StockNamechangeMapper;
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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T14 验收：{@code interpret_business_overview} 的载荷装配（真实 SQLite + 真实 Mapper）
 * 与解读生命周期（mock LLM + 真实 L3 校验链 + 真实 prompt/Schema/rules 资源）。
 *
 * <p>夹具口径：最近期主营三块（80%/15%/5%，合计 10 亿），上一期两块（75%/25%，合计 8 亿），
 * 全部占比与合计手算可核。
 */
@DisplayName("interpret_business_overview：业务速览")
class InterpretBusinessOverviewUnitTest {

    private static final String TRADE_DATE = "20261126";
    private static final String CODE = "000001.SZ";

    private JdbcTemplate jdbc;
    private BusinessOverviewFactAssembler assembler;
    private LlmInvoker invoker;
    private InterpretBusinessOverviewUnit unit;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        assembler = new BusinessOverviewFactAssembler(
                SchemaTestSupport.mapper(jdbc, StockBasicMapper.class),
                SchemaTestSupport.mapper(jdbc, FinaMainbzMapper.class),
                SchemaTestSupport.mapper(jdbc, StockNamechangeMapper.class));
        invoker = mock(LlmInvoker.class);
        unit = new InterpretBusinessOverviewUnit(invoker, new PromptTemplateLoader(), realChain(),
                (tradeDate, days) -> "20261203", assembler);
    }

    @Test
    @DisplayName("两期主营构成：top1/top3 占比、合计、前五条目逐数值可核；画像与改名史在位")
    void assemblesTwoPeriodMainbz() {
        stock();
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品A", "A", "800000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品B", "B", "150000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品C", "C", "50000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20251231", "产品A", "A", "600000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20251231", "产品B", "B", "200000000");
        InterpretFixtures.namechange(jdbc, CODE, "旧名", "20010304");

        Map<String, Object> payload = assembler.assemble(bundle());

        assertThat(payload).containsEntry("stock_code", CODE).containsEntry("trade_date", TRADE_DATE);
        @SuppressWarnings("unchecked")
        Map<String, Object> profile = (Map<String, Object>) payload.get("profile");
        assertThat(profile).containsEntry("name", "样例股").containsEntry("industry", "通用设备");
        assertThat(metric(profile, "list_years")).isEqualByComparingTo("26");
        @SuppressWarnings("unchecked")
        Map<String, Object> namechange = (Map<String, Object>) payload.get("namechange");
        assertThat(metric(namechange, "rename_count")).isEqualByComparingTo("1");
        @SuppressWarnings("unchecked")
        Map<String, Object> mainbz = (Map<String, Object>) payload.get("mainbz");
        assertThat(mainbz).containsEntry("status", "ok")
                .containsEntry("latest_period", "20260630")
                .containsEntry("prev_period", "20251231");
        assertThat(metric(mainbz, "item_count_latest")).isEqualByComparingTo("3");
        assertThat(metric(mainbz, "total_sales_latest_yi")).isEqualByComparingTo("10.00");
        assertThat(metric(mainbz, "total_sales_prev_yi")).isEqualByComparingTo("8.00");
        assertThat(metric(mainbz, "top1_ratio_latest")).isEqualByComparingTo("80.00");
        assertThat(metric(mainbz, "top1_ratio_prev")).isEqualByComparingTo("75.00");
        assertThat(metric(mainbz, "top3_ratio_latest")).isEqualByComparingTo("100.00");
        assertThat(metric(mainbz, "top3_ratio_prev")).isEqualByComparingTo("100.00");
        assertThat(mainbz.get("top_items")).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> topItems = (Map<String, Object>) mainbz.get("top_items");
        assertThat(topItems).containsOnlyKeys("top1", "top2", "top3");
        @SuppressWarnings("unchecked")
        Map<String, Object> top1 = (Map<String, Object>) topItems.get("top1");
        assertThat(top1).containsEntry("item", "产品A");
        assertThat(metric(top1, "sales_yi")).isEqualByComparingTo("8.00");
        assertThat(metric(top1, "ratio")).isEqualByComparingTo("80.00");
        @SuppressWarnings("unchecked")
        Map<String, Object> top3 = (Map<String, Object>) topItems.get("top3");
        assertThat(metric(top3, "ratio")).isEqualByComparingTo("5.00");
    }

    @Test
    @DisplayName("无主营构成披露：status=missing + 留痕，上市年数/改名次数仍可引用")
    void marksMissingWhenNoMainbz() {
        stock();

        Map<String, Object> payload = assembler.assemble(bundle());

        @SuppressWarnings("unchecked")
        Map<String, Object> mainbz = (Map<String, Object>) payload.get("mainbz");
        assertThat(mainbz).containsEntry("status", "missing").doesNotContainKey("top1_ratio_latest");
        assertThat(payload.get("notes")).asList().anySatisfy(n -> assertThat((String) n).contains("主营业务构成"));
        @SuppressWarnings("unchecked")
        Map<String, Object> profile = (Map<String, Object>) payload.get("profile");
        assertThat(metric(profile, "list_years")).isEqualByComparingTo("26");
    }

    @Test
    @DisplayName("只有最近一期披露：无上期指标 + 留痕（不编造可比性）")
    void keepsSinglePeriodWhenOnlyOneDisclosed() {
        stock();
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品A", "A", "800000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品B", "B", "200000000");

        Map<String, Object> payload = assembler.assemble(bundle());

        @SuppressWarnings("unchecked")
        Map<String, Object> mainbz = (Map<String, Object>) payload.get("mainbz");
        assertThat(metric(mainbz, "top1_ratio_latest")).isEqualByComparingTo("80.00");
        assertThat(mainbz).doesNotContainKeys("top1_ratio_prev", "total_sales_prev_yi", "top3_ratio_prev");
        assertThat(payload.get("notes")).asList().anySatisfy(n -> assertThat((String) n).contains("最近一期披露"));
    }

    @Test
    @DisplayName("缺失收入行不进占比分母：top1 按非空行合计归一")
    void excludesNullSalesFromDenominator() {
        stock();
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品A", "A", "800000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品B", "B", "100000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "缺收入项", "C", null);

        Map<String, Object> payload = assembler.assemble(bundle());

        @SuppressWarnings("unchecked")
        Map<String, Object> mainbz = (Map<String, Object>) payload.get("mainbz");
        assertThat(metric(mainbz, "item_count_latest")).isEqualByComparingTo("3");
        assertThat(metric(mainbz, "total_sales_latest_yi")).isEqualByComparingTo("9.00");
        assertThat(metric(mainbz, "top1_ratio_latest")).isEqualByComparingTo("88.89");
    }

    @Test
    @DisplayName("stock_basic 无档案 → 4003（编排缺陷，不静默降级）")
    void throwsWhenStockBasicMissing() {
        ApiException error = catchThrowableOfType(() -> assembler.assemble(bundle()), ApiException.class);

        assertThat(error).isNotNull();
        assertThat(error.getCode()).isEqualTo(CapabilityErrorCode.FACT_INVALID.code());
    }

    @Test
    @DisplayName("端到端：合法输出过真实五重校验链；事实与摘要都进 prompt")
    void passesRealValidationChain() {
        stock();
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品A", "A", "800000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品B", "B", "150000000");
        InterpretFixtures.mainbzRow(jdbc, CODE, "20260630", "产品C", "C", "50000000");

        Map<String, Object> block = InterpretFixtures.businessBlock(CODE, TRADE_DATE, "清晰", "中",
                List.of(InterpretFixtures.used("mainbz.top1_ratio_latest", "80.00", "pct"),
                        InterpretFixtures.used("mainbz.total_sales_latest_yi", "10.00", "亿元"),
                        InterpretFixtures.used("profile.list_years", "26", "年")));
        String report = "## 结论\n主业清晰，第一大占比 [[" + BusinessOverviewFactSchema.MAINBZ_TOP1_RATIO_LATEST
                + "|80.00]]。\n## 主营业务\n收入合计 [[" + BusinessOverviewFactSchema.MAINBZ_TOTAL_SALES_LATEST
                + "|10.00]] 亿元。\n## 反面证据\n无。\n## 跟踪要点\n观察占比变化。";
        when(invoker.invoke(any())).thenReturn(callResult(InterpretFixtures.rawOutput(report, block)));

        InterpretResult result = unit.interpret(bundle());

        assertThat(result.degraded()).isFalse();
        assertThat(result.judgmentBlock()).containsEntry("dimension", "business")
                .containsEntry("conclusion", "清晰");
        assertThat(result.judgmentBlock().get("structured_summary")).isInstanceOf(Map.class);
        ArgumentCaptor<LlmCallSpec> captor = ArgumentCaptor.forClass(LlmCallSpec.class);
        verify(invoker, times(1)).invoke(captor.capture());
        assertThat(captor.getValue().systemPrompt())
                .contains(BusinessOverviewFactSchema.UNIT_ID)
                .contains("mainbz.top1_ratio_latest")
                .contains("80.00");
        assertThat(captor.getValue().unitId()).isEqualTo(BusinessOverviewFactSchema.UNIT_ID);
    }

    @Test
    @DisplayName("越界标签 → 错误回喂重试耗尽 → 机械降级")
    void degradesWhenTagOutOfVocabulary() {
        stock();
        Map<String, Object> block = InterpretFixtures.businessBlock(CODE, TRADE_DATE, "清晰", "中",
                List.of(InterpretFixtures.used("mainbz.top1_ratio_latest", "80.00", "pct")));
        block.put("logic_tags", List.of("自创标签"));
        String report = "## 结论\n占比 [[" + BusinessOverviewFactSchema.MAINBZ_TOP1_RATIO_LATEST + "|80.00]]。";
        when(invoker.invoke(any())).thenReturn(callResult(InterpretFixtures.rawOutput(report, block)));

        InterpretResult result = unit.interpret(bundle());

        assertThat(result.degraded()).isTrue();
        assertThat(result.judgmentBlock()).containsEntry("degraded", true)
                .containsEntry("confidence", "低");
        verify(invoker, times(3)).invoke(any());
    }

    /* ================================================================ 夹具 */

    private void stock() {
        InterpretFixtures.stockProfile(jdbc, CODE, "样例股", "通用设备", "深圳", "主板", "20000101");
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
