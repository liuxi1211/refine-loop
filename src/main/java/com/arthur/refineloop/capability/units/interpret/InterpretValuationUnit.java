package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.runtime.CapabilityErrorCode;
import com.arthur.refineloop.capability.runtime.TradingDayCalendar;
import com.arthur.refineloop.capability.runtime.llm.AbstractInterpretUnit;
import com.arthur.refineloop.capability.runtime.llm.LlmInvoker;
import com.arthur.refineloop.capability.runtime.llm.PromptTemplateLoader;
import com.arthur.refineloop.capability.runtime.llm.UnitRawOutput;
import com.arthur.refineloop.capability.runtime.validation.FactMetrics;
import com.arthur.refineloop.capability.runtime.validation.ValidationChain;
import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.InterpretResult;
import com.arthur.refineloop.capability.spi.UnitType;
import com.arthur.refineloop.capability.spi.annotation.CapabilityUnit;
import com.arthur.refineloop.capability.units.compute.ValuationFactSchema;
import com.arthur.refineloop.common.ApiException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单元8 · 估值水平解读（S3 全链路分析第三环，能力详案 5.5 的无人值守化）。
 *
 * <p><b>指令核心</b>（详案 5.5，顺序不可换）：口径适配（结合单元6 业务摘要）→ 位置判断
 * （历史分位 + 同业相对 → 五档）→ 预期解读（当前价格隐含假设）→ 重估触发（关联 verification）；
 * 禁止「买入/卖出」字样，历史分位必须讲清口径与窗口边界。降级阈值在
 * {@link ValuationInterpretSchema}（亏损占比、窗口不足），判断档位纪律在版本化 prompt。
 *
 * <p><b>跨单元依赖的唯一通道</b>：上游 = 估值事实（本 run 的 {@code calc_valuation_percentile}
 * payload，整块挂 {@code valuation_fact} 键）+ 单元6 摘要（结构化摘要通道的
 * {@code interpret_business_overview} 事实，定性上下文）。摘要缺席不阻断——口径适配退回
 * 默认盈利口径，由 data_gaps 留痕；估值事实缺席或零指标则快速失败（S3 编排缺陷，
 * 不烧 LLM 调用）。
 */
@Component
@CapabilityUnit(id = ValuationInterpretSchema.UNIT_ID, version = ValuationInterpretSchema.VERSION,
        type = UnitType.INTERPRET, modelProfile = "fast")
public class InterpretValuationUnit extends AbstractInterpretUnit {

    public InterpretValuationUnit(LlmInvoker llmInvoker,
                                  PromptTemplateLoader promptLoader,
                                  ValidationChain validationChain,
                                  TradingDayCalendar calendar) {
        super(llmInvoker, promptLoader, validationChain, calendar);
    }

    @Override
    protected String promptId() {
        return ValuationInterpretSchema.UNIT_ID;
    }

    @Override
    protected String schemaId() {
        return ValuationInterpretSchema.UNIT_ID + "-v1.json";
    }

    @Override
    protected Map<String, Object> buildFactsPayload(FactBundle facts) {
        FactResult valuation = facts.fact(ValuationFactSchema.UNIT_ID);
        if (valuation == null) {
            throw ApiException.of(CapabilityErrorCode.FACT_INVALID,
                    "缺少上游事实 " + ValuationFactSchema.UNIT_ID + "（stock=" + facts.tsCode() + "）");
        }
        if (FactMetrics.flatten(valuation.payload()).isEmpty()) {
            // data_status=missing 的估值事实没有可引用指标，L3 链注定通不过——快速失败省 3 次调用
            throw ApiException.of(CapabilityErrorCode.FACT_INVALID,
                    "估值事实无可引用指标（data_status=" + valuation.dataStatus()
                            + "，stock=" + facts.tsCode() + "）");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stock_code", facts.tsCode());
        payload.put("trade_date", facts.tradeDate());
        payload.put(ValuationInterpretSchema.FACT_BLOCK, valuation.payload());

        List<String> notes = new ArrayList<>();
        FactResult business = facts.fact(BusinessOverviewFactSchema.UNIT_ID);
        if (business == null || business.payload() == null || business.payload().isEmpty()) {
            notes.add("业务速览摘要缺席：口径适配退回默认盈利口径，判断块 data_gaps 必须说明");
        } else {
            payload.put(ValuationInterpretSchema.SUMMARY_BLOCK, business.payload());
        }
        if (!notes.isEmpty()) {
            payload.put("notes", notes);
        }
        return payload;
    }

    @Override
    protected InterpretResult mapOutput(UnitRawOutput raw, FactBundle facts) {
        return new InterpretResult(raw.reportMd(), raw.judgmentBlock(), false, List.of());
    }
}
