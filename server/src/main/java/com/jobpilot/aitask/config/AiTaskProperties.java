package com.jobpilot.aitask.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 异步任务配置（{@code app.ai-tasks}，MVP #13）。
 *
 * <p>默认值面向本地开发单实例：2 秒轮询、60 秒租约、最多 3 次失败重试。
 * 这些参数不改变业务语义（重试上限 0..3 由领域常量约束），只影响 worker 节奏。
 */
@ConfigurationProperties(prefix = "app.ai-tasks")
public class AiTaskProperties {

    /** 轮询间隔（毫秒）。 */
    private long pollIntervalMs = 2000;

    /** 领取后的租约时长（秒）；超时未完成的 running 会被统一回收。 */
    private int leaseSeconds = 60;

    /** 最大失败重试次数（0..3，与领域约束一致）。 */
    private int maxRetries = 3;

    /** 是否启用后台 worker；关闭时任务只会排队，不自动执行。 */
    private boolean workerEnabled = true;

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public void setPollIntervalMs(long pollIntervalMs) {
        if (pollIntervalMs < 200 || pollIntervalMs > 60_000) {
            throw new IllegalArgumentException("app.ai-tasks.poll-interval-ms 必须在 200..60000 内");
        }
        this.pollIntervalMs = pollIntervalMs;
    }

    public int getLeaseSeconds() {
        return leaseSeconds;
    }

    public void setLeaseSeconds(int leaseSeconds) {
        if (leaseSeconds < 10 || leaseSeconds > 600) {
            throw new IllegalArgumentException("app.ai-tasks.lease-seconds 必须在 10..600 内");
        }
        this.leaseSeconds = leaseSeconds;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public void setMaxRetries(int maxRetries) {
        if (maxRetries < 0 || maxRetries > 3) {
            throw new IllegalArgumentException("app.ai-tasks.max-retries 必须在 0..3 内");
        }
        this.maxRetries = maxRetries;
    }

    public boolean isWorkerEnabled() {
        return workerEnabled;
    }

    public void setWorkerEnabled(boolean workerEnabled) {
        this.workerEnabled = workerEnabled;
    }
}
