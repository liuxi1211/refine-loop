package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.runtime.TradingDayCalendar;
import com.arthur.refineloop.capability.runtime.llm.AbstractInterpretUnit;
import com.arthur.refineloop.capability.runtime.llm.LlmInvoker;
import com.arthur.refineloop.capability.runtime.llm.PromptTemplateLoader;
import com.arthur.refineloop.capability.runtime.llm.UnitRawOutput;
import com.arthur.refineloop.capability.runtime.validation.ValidationChain;
import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.capability.spi.InterpretResult;
import com.arthur.refineloop.capability.spi.UnitType;
import com.arthur.refineloop.capability.spi.annotation.CapabilityUnit;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 单元6 · 业务速览解读（S3 全链路分析的第一环，能力详案第 5 章单元表的 {@code stock_first_look}）。
 *
 * <p><b>职责</b>：基于画像/改名史/主营构成的结构化事实，产出「主业清晰度」五档结论 +
 * 供下游消费的结构化摘要（{@code structured_summary}：主业一句话、前三大收入构成、利润驱动枚举）。
 * {@code interpret_valuation}（单元8）靠这个摘要做估值口径适配——这是两单元间<b>唯一</b>依赖通道。
 *
 * <p><b>为什么本类只有四个差异点</b>：生命周期（版本化 prompt → 事实载荷 → LLM → L3 五重校验 →
 * 带错重试 → 机械降级）全部冻结在 {@link AbstractInterpretUnit}；这里只声明
 * prompt/schema 资源名、载荷装配器与结果映射。结论档位、词表、数字纪律都在版本化 prompt 里，
 * 改口径 = 升版本，不在本类改。
 *
 * <p><b>判断块形状</b>（SPEC ⑤）：维度级判断——{@code dimension/business + conclusion 五档 +
 * structured_summary}，<b>不含</b> direction/thesis/key_levels（那是 T15 单元9 主判断的职责）；
 * 因此本单元在流水线中 {@code emitsJudgment=false}（判断存档层要求主判断形状）。
 */
@Component
@CapabilityUnit(id = BusinessOverviewFactSchema.UNIT_ID, version = BusinessOverviewFactSchema.VERSION,
        type = UnitType.INTERPRET, modelProfile = "fast")
public class InterpretBusinessOverviewUnit extends AbstractInterpretUnit {

    private final BusinessOverviewFactAssembler assembler;

    public InterpretBusinessOverviewUnit(LlmInvoker llmInvoker,
                                         PromptTemplateLoader promptLoader,
                                         ValidationChain validationChain,
                                         TradingDayCalendar calendar,
                                         BusinessOverviewFactAssembler assembler) {
        super(llmInvoker, promptLoader, validationChain, calendar);
        this.assembler = assembler;
    }

    @Override
    protected String promptId() {
        return BusinessOverviewFactSchema.UNIT_ID;
    }

    @Override
    protected String schemaId() {
        return BusinessOverviewFactSchema.UNIT_ID + "-v1.json";
    }

    @Override
    protected Map<String, Object> buildFactsPayload(FactBundle facts) {
        return assembler.assemble(facts);
    }

    @Override
    protected InterpretResult mapOutput(UnitRawOutput raw, FactBundle facts) {
        return new InterpretResult(raw.reportMd(), raw.judgmentBlock(), false, List.of());
    }
}
