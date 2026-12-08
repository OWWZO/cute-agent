package org.wwz.ai.domain.agent.rag.capability;

import java.time.Duration;

/**
 * 可选能力初始化/重试的任务调度端口。
 *
 * <p>实现必须是有界执行器：能力恢复不能无限占线程，也不能阻塞应用启动。</p>
 */
public interface CapabilityRetryScheduler {

    /** 提交启动阶段的一次性初始化任务。 */
    void submit(Runnable task);

    /** 安排某个能力在指定延迟后重试；同一能力的新任务应替换旧任务。 */
    void schedule(String capability, Duration delay, Runnable task);
}
