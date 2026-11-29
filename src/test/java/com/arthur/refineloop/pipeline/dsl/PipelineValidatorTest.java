package com.arthur.refineloop.pipeline.dsl;

import com.arthur.refineloop.capability.runtime.UnitRegistry;
import com.arthur.refineloop.capability.support.StubScreenUnit;
import com.arthur.refineloop.capability.support.ValuationProbeInterpretUnit;
import com.arthur.refineloop.common.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T12 验收④：scope 校验——阶段类型与单元 scope 不匹配必须启动期报错；
 * 以及池引用前向、emitJudgment 位置等编排合法性规则。
 */
@DisplayName("PipelineValidator：编排合法性启动期校验")
class PipelineValidatorTest {

    private static final String CODE = "600001.SH";

    private UnitRegistry unitRegistry;
    private PipelineValidator validator;

    @BeforeEach
    void setUp() {
        unitRegistry = new UnitRegistry();
        unitRegistry.register(new StubScreenUnit(Set.of(CODE)));
        validator = new PipelineValidator(unitRegistry);
    }

    @Test
    @DisplayName("BATCH 单元挂 perStockParallel 阶段：启动期报错（验收④）")
    void rejectsBatchUnitInPerStockStage() {
        PipelineDefinition definition = Pipeline.of("P1", "测试").methodVersion("M1-v1.0")
                .school("growth_trend")
                .stage("S3", Pipeline.perStockParallel(PoolRef.universe(), 4,
                        StageUnitSpec.unit("screen_test_filter")))
                .build();
        assertThatThrownBy(() -> withUnits(definition))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThatCode(() -> { throw e; }).hasMessageContaining("不匹配"));
    }

    @Test
    @DisplayName("INTERPRET 单元挂 parallel 阶段：报错")
    void rejectsInterpretUnitInParallelStage() {
        PipelineDefinition definition = Pipeline.of("P1", "测试").methodVersion("M1-v1.0")
                .school("growth_trend")
                .stage("S1", Pipeline.parallel(PoolRef.universe(),
                        StageUnitSpec.unit("screen_test_filter"),
                        StageUnitSpec.unit(ValuationProbeInterpretUnit.UNIT_ID)))
                .build();
        assertThatThrownBy(() -> withUnits(definition))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("类型不匹配");
    }

    @Test
    @DisplayName("emitJudgment 出现在 serial 阶段：报错")
    void rejectsEmitJudgmentOutsidePerStockStage() {
        PipelineDefinition definition = Pipeline.of("P1", "测试").methodVersion("M1-v1.0")
                .school("growth_trend")
                .stage("S2", Pipeline.serial(PoolRef.universe(),
                        StageUnitSpec.unit("screen_test_filter").then(StageAction.EMIT_JUDGMENT)))
                .build();
        assertThatThrownBy(() -> withUnits(definition))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("emitJudgment");
    }

    @Test
    @DisplayName("池引用指向更晚阶段：报错")
    void rejectsForwardPoolReference() {
        PipelineDefinition definition = Pipeline.of("P1", "测试").methodVersion("M1-v1.0")
                .school("growth_trend")
                .stage("S1", Pipeline.parallel(PoolRef.ofStage("S2"),
                        StageUnitSpec.unit("screen_test_filter")))
                .stage("S2", Pipeline.serial(PoolRef.universe(),
                        StageUnitSpec.unit("screen_test_filter")))
                .build();
        assertThatThrownBy(() -> withUnits(definition))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("更早的阶段");
    }

    @Test
    @DisplayName("parallel 阶段内单元重复：报错")
    void rejectsDuplicateUnitsInParallelStage() {
        PipelineDefinition definition = Pipeline.of("P1", "测试").methodVersion("M1-v1.0")
                .school("growth_trend")
                .stage("S1", Pipeline.parallel(PoolRef.universe(),
                        StageUnitSpec.unit("screen_test_filter"),
                        StageUnitSpec.unit("screen_test_filter")))
                .build();
        assertThatThrownBy(() -> withUnits(definition))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("不得重复");
    }

    @Test
    @DisplayName("合法定义通过校验")
    void acceptsValidDefinition() {
        PipelineDefinition definition = Pipeline.of("P1", "测试").methodVersion("M1-v1.0")
                .school("growth_trend")
                .stage("S0", Pipeline.gate(ctx -> GateResult.pass()))
                .stage("S1", Pipeline.parallel(PoolRef.universe(),
                        StageUnitSpec.unit("screen_test_filter")))
                .stage("S2", Pipeline.serial(PoolRef.ofStage("S1"),
                        StageUnitSpec.unit("screen_test_filter")))
                .build();
        assertThatCode(() -> withUnits(definition)).doesNotThrowAnyException();
    }

    /** 注册定义引用的单元（真实 BATCH compute 单元 + 探针 interpret 单元）。 */
    private void withUnits(PipelineDefinition definition) {
        unitRegistry.register(new ValuationProbeInterpretUnit(null, null, null, null));
        validator.validate(definition);
    }
}
