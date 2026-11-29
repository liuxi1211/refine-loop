package com.arthur.refineloop.pipeline.trigger;

import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.data.entity.PipelineTriggerEntity;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 触发轮询器：定时消费到期触发并交给 Runner。
 *
 * <p>为什么轮询而不是内存定时器：无人值守系统的定时需求必须可持久化、可断点恢复
 * （S0 延迟重试跨进程重启后仍有效），pipeline_trigger 表就是持久化的时间轴。
 *
 * <p>纯类，由 {@code config.PipelineConfig} 装配（单线程调度，可用配置关闭）。
 */
@Slf4j
public class PipelineTriggerPoller implements AutoCloseable {

    private final PipelineTriggerStore triggerStore;
    private final Consumer<PipelineTriggerEntity> consumer;
    private final Clock clock;
    private final long intervalSeconds;
    private ScheduledExecutorService scheduler;

    public PipelineTriggerPoller(PipelineTriggerStore triggerStore,
                                 Consumer<PipelineTriggerEntity> consumer,
                                 Clock clock,
                                 long intervalSeconds) {
        this.triggerStore = triggerStore;
        this.consumer = consumer;
        this.clock = clock;
        this.intervalSeconds = intervalSeconds;
    }

    /** 启动轮询（幂等）。 */
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "pipeline-trigger-poller");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::pollSafely, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
        log.info("[pipeline] 触发轮询已启动 interval={}s", intervalSeconds);
    }

    /** 单次轮询（供测试直接调用）：消费全部到期触发。 */
    public void pollSafely() {
        try {
            List<PipelineTriggerEntity> due = triggerStore.consumeDue(DateTimes.now(clock), 10);
            for (PipelineTriggerEntity trigger : due) {
                try {
                    consumer.accept(trigger);
                } catch (RuntimeException e) {
                    // 单条触发失败不影响其余触发；对应 run 的恢复由启动扫描/下次 RETRY 触发兜底
                    log.error("[pipeline] 触发消费失败 triggerId={} type={} pipeline={}",
                            trigger.getTriggerId(), trigger.getTriggerType(), trigger.getPipelineId(), e);
                }
            }
        } catch (RuntimeException e) {
            log.error("[pipeline] 触发轮询异常", e);
        }
    }

    @Override
    public synchronized void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
            log.info("[pipeline] 触发轮询已停止");
        }
    }
}
