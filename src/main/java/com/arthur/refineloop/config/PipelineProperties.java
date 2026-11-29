package com.arthur.refineloop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.LocalTime;
import java.util.List;

/**
 * 流水线域配置（{@code pipeline.*}）。
 *
 * <p>阈值默认值即架构文档 §4.3 的编排口径（S4 并发 4、S0 重试延迟 30 分钟、22:00 截止、2h 总时长上限）；
 * 可用配置覆盖，但改口径等于改归因环境，需在实施说明中记录。
 */
@ConfigurationProperties(prefix = "pipeline")
public class PipelineProperties {

    /** per-stock 并行阶段的 LLM 并发上限（虚拟线程 + Semaphore；同 run 的 S3/S4 共享）。 */
    private int perStockConcurrency = 4;

    /** S0 门禁不达标后的重试等待（分钟），经 pipeline_trigger 延迟唤醒，不占执行线程。 */
    private int retryDelayMinutes = 30;

    /** 当日门禁重试截止时刻：超过仍不达标则运行置 FAILED 并告警。 */
    private LocalTime dailyDeadline = LocalTime.of(22, 0);

    /** 流水线总时长上限（分钟，不含 S0 等待重试窗口），超时置 FAILED。 */
    private int maxDurationMinutes = 120;

    /** 是否启动触发轮询（测试与单表工具场景可关闭）。 */
    private boolean triggerPollEnabled = true;

    /** 触发轮询间隔（秒）。 */
    private int triggerPollIntervalSeconds = 60;

    /** S0 门禁对个股日线的最低行数要求（低于视为当日数据未接完）。 */
    private long readinessMinDailyRows = 100;

    /** S0 门禁除基准指数外，额外要求当日有线的指数代码清单（如行业指数）。 */
    private List<String> readinessIndexCodes = List.of();

    public int getPerStockConcurrency() {
        return perStockConcurrency;
    }

    public void setPerStockConcurrency(int perStockConcurrency) {
        this.perStockConcurrency = perStockConcurrency;
    }

    public int getRetryDelayMinutes() {
        return retryDelayMinutes;
    }

    public void setRetryDelayMinutes(int retryDelayMinutes) {
        this.retryDelayMinutes = retryDelayMinutes;
    }

    public LocalTime getDailyDeadline() {
        return dailyDeadline;
    }

    public void setDailyDeadline(LocalTime dailyDeadline) {
        this.dailyDeadline = dailyDeadline == null ? LocalTime.of(22, 0) : dailyDeadline;
    }

    public int getMaxDurationMinutes() {
        return maxDurationMinutes;
    }

    public void setMaxDurationMinutes(int maxDurationMinutes) {
        this.maxDurationMinutes = maxDurationMinutes;
    }

    public boolean isTriggerPollEnabled() {
        return triggerPollEnabled;
    }

    public void setTriggerPollEnabled(boolean triggerPollEnabled) {
        this.triggerPollEnabled = triggerPollEnabled;
    }

    public int getTriggerPollIntervalSeconds() {
        return triggerPollIntervalSeconds;
    }

    public void setTriggerPollIntervalSeconds(int triggerPollIntervalSeconds) {
        this.triggerPollIntervalSeconds = triggerPollIntervalSeconds;
    }

    public long getReadinessMinDailyRows() {
        return readinessMinDailyRows;
    }

    public void setReadinessMinDailyRows(long readinessMinDailyRows) {
        this.readinessMinDailyRows = readinessMinDailyRows;
    }

    public List<String> getReadinessIndexCodes() {
        return readinessIndexCodes;
    }

    public void setReadinessIndexCodes(List<String> readinessIndexCodes) {
        this.readinessIndexCodes = readinessIndexCodes == null ? List.of() : List.copyOf(readinessIndexCodes);
    }
}
