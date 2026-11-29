package com.arthur.refineloop.pipeline.dsl;

import com.arthur.refineloop.capability.runtime.UnitRegistry;
import com.arthur.refineloop.capability.spi.UnitScope;
import com.arthur.refineloop.capability.spi.UnitType;
import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.pipeline.PipelineErrorCode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 流水线定义的注册期校验器：编排合法性在这里拦截，Runner 只处理运行期语义。
 *
 * <p>纯类（非 Spring 组件），由 {@code config.PipelineConfig} 装配。校验规则（架构 §4.3）：
 * <ul>
 *   <li>阶段类型 × 单元 scope 匹配：parallel/serial 只接受 BATCH compute 单元，
 *       perStockParallel 只接受 PER_STOCK interpret 单元；</li>
 *   <li>parallel 阶段内单元 id 唯一（单元间不得有事实依赖，依赖必须跨阶段表达）；</li>
 *   <li>emitJudgment 只允许出现在 perStockParallel 阶段，且每阶段至多一个判断生产者；</li>
 *   <li>池引用只能指向更早的阶段（禁止前向引用与自引用）。</li>
 * </ul>
 */
public class PipelineValidator {

    private final UnitRegistry unitRegistry;

    public PipelineValidator(UnitRegistry unitRegistry) {
        this.unitRegistry = unitRegistry;
    }

    /** 校验整条流水线；不合法抛 5002。 */
    public void validate(PipelineDefinition definition) {
        List<StageDefinition> stages = definition.stages();
        if (stages.isEmpty()) {
            throw invalid(definition, "至少需要一个阶段");
        }
        Set<String> stageIds = new HashSet<>();
        for (int index = 0; index < stages.size(); index++) {
            StageDefinition stage = stages.get(index);
            if (!stage.stageId().matches("[A-Za-z0-9]{1,16}")) {
                throw invalid(definition, "阶段 id 必须为 1~16 位字母/数字：" + stage.stageId());
            }
            if (!stageIds.add(stage.stageId())) {
                throw invalid(definition, "阶段 id 重复：" + stage.stageId());
            }
            validateStage(definition, stage);
            validatePoolRef(definition, stage, stages.subList(0, index));
        }
    }

    private void validateStage(PipelineDefinition definition, StageDefinition stage) {
        switch (stage.type()) {
            case GATE -> {
                if (stage.gate() == null) {
                    throw invalid(definition, "GATE 阶段必须声明门禁：" + stage.stageId());
                }
                if (!stage.units().isEmpty()) {
                    throw invalid(definition, "GATE 阶段不允许挂单元：" + stage.stageId());
                }
            }
            case PARALLEL, SERIAL -> {
                requireUnits(definition, stage);
                for (StageUnitSpec unit : stage.units()) {
                    requireUnit(definition, stage, unit, UnitType.COMPUTE, UnitScope.BATCH);
                }
                requireUniqueUnits(definition, stage);
            }
            case PER_STOCK_PARALLEL -> {
                requireUnits(definition, stage);
                if (stage.concurrency() == null || stage.concurrency() < 1) {
                    throw invalid(definition, "perStockParallel 阶段必须声明并发上限 ≥1：" + stage.stageId());
                }
                long emitters = stage.units().stream().filter(StageUnitSpec::emitsJudgment).count();
                if (emitters > 1) {
                    throw invalid(definition, "每阶段至多一个判断生产者：" + stage.stageId());
                }
                for (StageUnitSpec unit : stage.units()) {
                    requireUnit(definition, stage, unit, UnitType.INTERPRET, UnitScope.PER_STOCK);
                }
            }
        }
    }

    private void validatePoolRef(PipelineDefinition definition, StageDefinition stage,
                                 List<StageDefinition> earlierStages) {
        PoolRef poolRef = stage.poolRef();
        if (stage.isGate()) {
            if (poolRef != null) {
                throw invalid(definition, "GATE 阶段不消费标的池：" + stage.stageId());
            }
            return;
        }
        if (poolRef == null) {
            throw invalid(definition, "阶段必须声明消费的标的池：" + stage.stageId());
        }
        if (poolRef.kind() == PoolRef.Kind.ROOT) {
            return;
        }
        boolean earlier = earlierStages.stream().anyMatch(s -> s.stageId().equals(poolRef.stageId()));
        if (!earlier) {
            throw invalid(definition, "池引用只能指向更早的阶段：" + stage.stageId()
                    + " → " + poolRef.stageId());
        }
    }

    private void requireUnits(PipelineDefinition definition, StageDefinition stage) {
        if (stage.units().isEmpty()) {
            throw invalid(definition, stage.type() + " 阶段至少需要一个单元：" + stage.stageId());
        }
    }

    private void requireUniqueUnits(PipelineDefinition definition, StageDefinition stage) {
        Set<String> ids = new HashSet<>();
        for (StageUnitSpec unit : stage.units()) {
            if (!ids.add(unit.unitId())) {
                throw invalid(definition, "parallel 阶段内单元不得重复：" + stage.stageId()
                        + " / " + unit.unitId());
            }
        }
    }

    private void requireUnit(PipelineDefinition definition, StageDefinition stage, StageUnitSpec unit,
                             UnitType expectedType, UnitScope expectedScope) {
        if (unit.emitsJudgment() && !stage.isPerStock()) {
            throw invalid(definition, "emitJudgment 只允许出现在 perStockParallel 阶段："
                    + stage.stageId() + " / " + unit.unitId());
        }
        UnitRegistry.Entry entry = unitRegistry.find(unit.unitId());
        if (entry == null) {
            throw ApiException.of(PipelineErrorCode.UNIT_NOT_AVAILABLE,
                    "流水线 " + definition.pipelineId() + " 引用的单元未注册：" + unit.unitId());
        }
        if (entry.type() != expectedType) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "阶段类型与单元类型不匹配：" + stage.stageId() + "（" + stage.type() + "）"
                            + " 单元 " + unit.unitId() + "（" + entry.type() + "）");
        }
        if (entry.scope() != expectedScope) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "阶段类型与单元 scope 不匹配：" + stage.stageId() + "（" + stage.type() + "）"
                            + " 单元 " + unit.unitId() + "（" + entry.scope() + "）");
        }
    }

    private ApiException invalid(PipelineDefinition definition, String reason) {
        return ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                "流水线 " + definition.pipelineId() + " 定义不合法：" + reason);
    }
}
