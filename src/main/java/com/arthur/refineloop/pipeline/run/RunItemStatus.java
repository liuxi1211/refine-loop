package com.arthur.refineloop.pipeline.run;

/**
 * 标的 × 阶段执行明细状态（断点恢复的最小粒度）。
 *
 * <ul>
 *   <li>{@code DONE}：该标的在该阶段已完成，续跑直接跳过；</li>
 *   <li>{@code FAILED}：标的级失败（如存档异常），不影响其余标的继续；</li>
 *   <li>{@code SKIPPED}：降级/短路跳过（如上游池剔除）。</li>
 * </ul>
 */
public enum RunItemStatus {
    RUNNING,
    DONE,
    FAILED,
    SKIPPED
}
