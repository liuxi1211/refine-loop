package com.arthur.refineloop.pipeline.dsl;

/**
 * 阶段类型（架构 §4.3：只有四种，新场景优先组合，不够再加）。
 *
 * <ul>
 *   <li>{@code GATE}：整线门禁，不达标 → RETRY_WAIT 延迟重试（挂起型失败）；</li>
 *   <li>{@code PARALLEL}：池级批量单元并行（单元级并发，单元内分页读数），仅 BATCH 单元；</li>
 *   <li>{@code SERIAL}：池级批量单元按声明顺序串行，仅 BATCH 单元；</li>
 *   <li>{@code PER_STOCK_PARALLEL}：每标的虚拟线程 + Semaphore 限流，仅 PER_STOCK（interpret）单元。</li>
 * </ul>
 */
public enum StageType {
    GATE,
    PARALLEL,
    SERIAL,
    PER_STOCK_PARALLEL
}
