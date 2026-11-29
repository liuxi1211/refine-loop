package com.arthur.refineloop.pipeline.dsl;

/**
 * 整线门禁（S0）：数据就绪检查，不达标 → 整线挂起（RETRY_WAIT），属挂起型失败而非标的级失败。
 */
@FunctionalInterface
public interface StageGate {

    /**
     * 执行门禁检查。
     *
     * @param context 门禁上下文（本次运行标识与交易日）
     * @return 通过 / 不达标（含原因，落 run.error_msg）
     */
    GateResult check(GateContext context);

    /**
     * 门禁上下文。
     *
     * @param pipelineId 流水线 id
     * @param runId      本次运行 id
     * @param tradeDate  交易日 yyyyMMdd
     */
    record GateContext(String pipelineId, String runId, String tradeDate) {
    }
}
