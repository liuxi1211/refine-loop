package com.arthur.refineloop.pipeline.dsl;

/**
 * 阶段内单元的显式动作（主判断的产出不是单元副作用，而是编排层显式声明的动作）。
 */
public enum StageAction {

    /** L3 校验 + 冻结存档（单标的动作，随标的并行；仅允许出现在 PER_STOCK_PARALLEL 阶段）。 */
    EMIT_JUDGMENT
}
