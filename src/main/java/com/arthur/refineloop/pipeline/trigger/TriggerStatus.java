package com.arthur.refineloop.pipeline.trigger;

/**
 * 触发记录状态。
 *
 * <ul>
 *   <li>{@code PENDING}：待消费（execute_at 到期后被轮询认领）；</li>
 *   <li>{@code CONSUMED}：已被轮询认领并交给 Runner；</li>
 *   <li>{@code EXPIRED}：过期作废（如对应 run 已终态）。</li>
 * </ul>
 */
public enum TriggerStatus {
    PENDING,
    CONSUMED,
    EXPIRED
}
