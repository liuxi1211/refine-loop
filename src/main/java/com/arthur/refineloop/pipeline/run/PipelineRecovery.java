package com.arthur.refineloop.pipeline.run;

import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.data.entity.PipelineRunEntity;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.util.List;

/**
 * 启动期断点恢复：扫描仍处于 RUNNING / RETRY_WAIT 的运行，标 INTERRUPTED。
 *
 * <p>为什么只标状态、不自动续跑：JVM 重启说明上一进程的执行现场已丢失（内存中的
 * FactBundle、信号量、线程池全部失效），自动重跑一条长流水线有双跑风险；恢复入口统一走
 * RETRY 触发（轮询/人工），由 Runner 在 run_item 粒度跳过已完成标的后续跑。
 *
 * <p>纯类，由 {@code config.PipelineConfig} 装配为启动 Runner。
 */
@Slf4j
public class PipelineRecovery {

    private final PipelineRunStore runStore;
    private final Clock clock;

    public PipelineRecovery(PipelineRunStore runStore, Clock clock) {
        this.runStore = runStore;
        this.clock = clock;
    }

    /** 执行恢复扫描；返回标记为 INTERRUPTED 的运行数。 */
    public int recover() {
        List<PipelineRunEntity> interruptible = runStore.findInterruptible();
        for (PipelineRunEntity run : interruptible) {
            runStore.markStatus(run, RunStatus.INTERRUPTED,
                    "应用重启中断（启动恢复扫描 " + DateTimes.now(clock) + "）");
            log.warn("[pipeline] 运行标记为 INTERRUPTED runId={} pipeline={} tradeDate={} 原状态=带续跑触发恢复",
                    run.getRunId(), run.getPipelineId(), run.getTradeDate());
        }
        if (!interruptible.isEmpty()) {
            log.warn("[pipeline] 启动恢复：共标记 {} 个中断运行，等待 RETRY 触发续跑", interruptible.size());
        }
        return interruptible.size();
    }
}
