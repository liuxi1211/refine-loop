package com.arthur.refineloop.pipeline.trigger;

/**
 * 触发类型。
 *
 * <ul>
 *   <li>{@code SCHEDULED}：每日定时编排；</li>
 *   <li>{@code MANUAL}：手动触发（运维台/接口）；</li>
 *   <li>{@code RETRY}：S0 门禁延迟重试或中断续跑（payload 携带 runId，复用原 run）。</li>
 * </ul>
 */
public enum TriggerType {
    SCHEDULED,
    MANUAL,
    RETRY
}
