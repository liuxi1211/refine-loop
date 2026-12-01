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
 * 单元7 · 财务质量解读（S3 全链路分析第二环，{@code growth_quality_check} / {@code earnings-analysis}
 * 两个 skill 的无人值守化）。
 *
 * <p><b>职责</b>：围绕增长质量三问（真实性——现金流覆盖、可持续性——同比+加速度+ROE、
 * 风险——杠杆/毛利率/预告）产出「增长质量」五档结论 + 供 T15 单元9 消费的结构化摘要
 * （{@code structured_summary} 形状对齐详案 6.3 的 {@code fundamental_quality} 输入）。
 *
 * <p>生命周期与判断块形状的理由同 {@link InterpretBusinessOverviewUnit}：四个差异点、
 * 维度级判断（无 direction/thesis/key_levels）、流水线中 {@code emitsJudgment=false}。
 */
@Component
@CapabilityUnit(id = FundamentalQualityFactSchema.UNIT_ID, version = FundamentalQualityFactSchema.VERSION,
        type = UnitType.INTERPRET, modelProfile = "fast")
public class InterpretFundamentalQualityUnit extends AbstractInterpretUnit {

    private final FundamentalQualityFactAssembler assembler;

    public InterpretFundamentalQualityUnit(LlmInvoker llmInvoker,
                                           PromptTemplateLoader promptLoader,
                                           ValidationChain validationChain,
                                           TradingDayCalendar calendar,
                                           FundamentalQualityFactAssembler assembler) {
        super(llmInvoker, promptLoader, validationChain, calendar);
        this.assembler = assembler;
    }

    @Override
    protected String promptId() {
        return FundamentalQualityFactSchema.UNIT_ID;
    }

    @Override
    protected String schemaId() {
        return FundamentalQualityFactSchema.UNIT_ID + "-v1.json";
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
