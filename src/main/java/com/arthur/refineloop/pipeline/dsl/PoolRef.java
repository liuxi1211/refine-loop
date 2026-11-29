package com.arthur.refineloop.pipeline.dsl;

import java.util.Objects;

/**
 * 阶段消费的标的池引用：标的池是一等公民，每阶段显式声明消费哪个上游池。
 *
 * @param kind    ROOT = 全市场初始池；OF_STAGE = 某上游阶段的输出池
 * @param stageId OF_STAGE 时的上游阶段 id
 */
public record PoolRef(Kind kind, String stageId) {

    public enum Kind { ROOT, OF_STAGE }

    public PoolRef {
        Objects.requireNonNull(kind, "kind 不能为空");
        if (kind == Kind.OF_STAGE && (stageId == null || stageId.isBlank())) {
            throw new IllegalArgumentException("OF_STAGE 池引用必须携带 stageId");
        }
    }

    /** 全市场初始池（stock_basic 在市清单）。 */
    public static PoolRef universe() {
        return new PoolRef(Kind.ROOT, null);
    }

    /** 引用上游阶段的输出池（{@code FOCUS_POOL_OF(S1)} / {@code REPORT_POOL_OF(S2)} 同一语义）。 */
    public static PoolRef ofStage(String stageId) {
        return new PoolRef(Kind.OF_STAGE, stageId);
    }
}
