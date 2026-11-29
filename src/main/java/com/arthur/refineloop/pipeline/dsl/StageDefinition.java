package com.arthur.refineloop.pipeline.dsl;

import java.util.List;
import java.util.Objects;

/**
 * 阶段定义（纯数据）。
 *
 * @param stageId      阶段 id（S0~S5 等，≤16 字符，全流水线唯一）
 * @param type         阶段类型
 * @param poolRef      消费的标的池引用（GATE 阶段为 null）
 * @param concurrency  per-stock 并行并发上限（仅 PER_STOCK_PARALLEL；null 表示取全局配置）
 * @param gate         门禁（仅 GATE 阶段非空）
 * @param units        参与单元（GATE 阶段为空）
 */
public record StageDefinition(String stageId,
                              StageType type,
                              PoolRef poolRef,
                              Integer concurrency,
                              StageGate gate,
                              List<StageUnitSpec> units) {

    /**
     * @param stageId      阶段 id（S0~S5 等，≤16 字符，全流水线唯一）；由 {@link Pipeline#stage} 绑定，
     *                     工厂方法产出的实例携带占位 id，绑定前不校验
     */
    public StageDefinition {
        Objects.requireNonNull(type, "type 不能为空");
        units = units == null ? List.of() : List.copyOf(units);
    }

    /** 绑定阶段 id（{@code Pipeline.stage} 内部使用）。 */
    public StageDefinition withStageId(String stageId) {
        return new StageDefinition(stageId, type, poolRef, concurrency, gate, units);
    }

    public boolean isGate() {
        return type == StageType.GATE;
    }

    public boolean isPerStock() {
        return type == StageType.PER_STOCK_PARALLEL;
    }
}
