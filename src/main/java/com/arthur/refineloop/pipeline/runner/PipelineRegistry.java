package com.arthur.refineloop.pipeline.runner;

import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.pipeline.PipelineErrorCode;
import com.arthur.refineloop.pipeline.dsl.PipelineDefinition;
import com.arthur.refineloop.pipeline.dsl.PipelineValidator;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 流水线定义注册表：启动期注册并校验全部 {@code PipelineDefinition} Bean（fail-fast）。
 *
 * <p>纯类（非 Spring 组件），由 {@code config.PipelineConfig} 装配、定义初始化器喂入；
 * 校验依赖 {@link PipelineValidator}（进而依赖 {@code UnitRegistry}），因此注册必须发生在
 * 能力单元注册之后。
 */
@Slf4j
public class PipelineRegistry {

    private final PipelineValidator validator;
    private final Map<String, PipelineDefinition> definitions = new ConcurrentHashMap<>();

    public PipelineRegistry(PipelineValidator validator) {
        this.validator = validator;
    }

    /** 注册一条流水线定义；不合法或重复 id 即抛异常。 */
    public void register(PipelineDefinition definition) {
        validator.validate(definition);
        PipelineDefinition previous = definitions.putIfAbsent(definition.pipelineId(), definition);
        if (previous != null) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "pipelineId 重复注册：" + definition.pipelineId());
        }
        log.info("[pipeline] 注册流水线 {}（{}，{} 个阶段）",
                definition.pipelineId(), definition.name(), definition.stages().size());
    }

    /** 按 id 查找；不存在抛 5002。 */
    public PipelineDefinition require(String pipelineId) {
        PipelineDefinition definition = definitions.get(pipelineId);
        if (definition == null) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION, "流水线未注册：" + pipelineId);
        }
        return definition;
    }

    /** 全部已注册定义（不可变快照）。 */
    public Collection<PipelineDefinition> all() {
        return List.copyOf(definitions.values());
    }
}
