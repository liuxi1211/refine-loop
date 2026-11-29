package com.arthur.refineloop.pipeline.dsl;

import java.util.ArrayList;
import java.util.List;

/**
 * 流水线 DSL 建造器（架构 §4.3 示例）：
 *
 * <pre>{@code
 * PipelineDefinition P1 = Pipeline.of("P1", "标的发现与深度筛选")
 *     .methodVersion("M1-v1.0").school("growth_trend")
 *     .stage("S0", Pipeline.gate(dataReadinessGate))
 *     .stage("S1", Pipeline.parallel(PoolRef.universe(),
 *             StageUnitSpec.unit("screen_universe_baseline"),
 *             StageUnitSpec.unit("calc_trend_strength")))
 *     .stage("S2", Pipeline.serial(PoolRef.ofStage("S1"),
 *             StageUnitSpec.unit("screen_financial_redflag")))
 *     .stage("S3", Pipeline.perStockParallel(PoolRef.ofStage("S2"), 4,
 *             StageUnitSpec.unit("interpret_business_overview")))
 *     .stage("S4", Pipeline.perStockParallel(PoolRef.ofStage("S2"), 4,
 *             StageUnitSpec.unit("interpret_bull_bear_collision")
 *                     .then(StageAction.EMIT_JUDGMENT)))
 *     .build();
 * }</pre>
 */
public final class Pipeline {

    private final String pipelineId;
    private final String name;
    private String methodVersion;
    private String school;
    private final List<StageDefinition> stages = new ArrayList<>();

    private Pipeline(String pipelineId, String name) {
        this.pipelineId = pipelineId;
        this.name = name;
    }

    public static Pipeline of(String pipelineId, String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("流水线展示名不能为空");
        }
        return new Pipeline(pipelineId, name);
    }

    public Pipeline methodVersion(String methodVersion) {
        this.methodVersion = methodVersion;
        return this;
    }

    public Pipeline school(String school) {
        this.school = school;
        return this;
    }

    /** 追加一个阶段并绑定 stageId；执行顺序即声明顺序。 */
    public Pipeline stage(String stageId, StageDefinition definition) {
        if (stageId == null || stageId.isBlank() || stageId.length() > 16) {
            throw new IllegalArgumentException("stageId 必须为 1~16 字符：" + stageId);
        }
        if (definition == null) {
            throw new IllegalArgumentException("阶段定义不能为空");
        }
        stages.add(definition.withStageId(stageId));
        return this;
    }

    public PipelineDefinition build() {
        return new PipelineDefinition(pipelineId, name, methodVersion, school, stages);
    }

    // ================================================================ 阶段工厂

    /** 整线门禁阶段。 */
    public static StageDefinition gate(StageGate gate) {
        if (gate == null) {
            throw new IllegalArgumentException("门禁不能为空");
        }
        return new StageDefinition("GATE", StageType.GATE, null, null, gate, List.of());
    }

    /** 池级批量单元并行阶段（仅 BATCH 单元；单元间不得有数据依赖）。 */
    public static StageDefinition parallel(PoolRef poolRef, StageUnitSpec... units) {
        return new StageDefinition("PARALLEL", StageType.PARALLEL, poolRef, null, null, List.of(units));
    }

    /** 池级批量单元串行阶段（仅 BATCH 单元）。 */
    public static StageDefinition serial(PoolRef poolRef, StageUnitSpec... units) {
        return new StageDefinition("SERIAL", StageType.SERIAL, poolRef, null, null, List.of(units));
    }

    /** 每标的并行阶段（仅 PER_STOCK/interpret 单元；concurrency ≥1）。 */
    public static StageDefinition perStockParallel(PoolRef poolRef, int concurrency, StageUnitSpec... units) {
        if (concurrency < 1) {
            throw new IllegalArgumentException("per-stock 并发上限必须 ≥1：" + concurrency);
        }
        return new StageDefinition("PER_STOCK", StageType.PER_STOCK_PARALLEL, poolRef, concurrency, null,
                List.of(units));
    }
}
