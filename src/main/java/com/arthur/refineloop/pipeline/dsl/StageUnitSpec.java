package com.arthur.refineloop.pipeline.dsl;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 阶段内的一个参与单元：unitId + 显式动作（如 {@code unit("x").then(StageAction.EMIT_JUDGMENT)}）。
 *
 * @param unitId  能力单元 id（{@code @CapabilityUnit.id}）
 * @param actions 显式动作集合（可为空）
 */
public record StageUnitSpec(String unitId, Set<StageAction> actions) {

    public StageUnitSpec {
        if (unitId == null || unitId.isBlank()) {
            throw new IllegalArgumentException("unitId 不能为空");
        }
        actions = actions == null ? Set.of() : Set.copyOf(actions);
    }

    /** 声明一个无附加动作的单元。 */
    public static StageUnitSpec unit(String unitId) {
        return new StageUnitSpec(unitId, Set.of());
    }

    /** 附加动作；返回新实例（本类型不可变）。 */
    public StageUnitSpec then(StageAction... actions) {
        Set<StageAction> merged = new LinkedHashSet<>(this.actions);
        merged.addAll(Arrays.asList(actions));
        return new StageUnitSpec(unitId, merged);
    }

    public boolean emitsJudgment() {
        return actions.contains(StageAction.EMIT_JUDGMENT);
    }
}
