package org.wwz.ai.config.cute;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.rag.capability.CapabilityRetryScheduler;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单线程有界调度器：可选能力初始化和重试都不能占用 Web 线程，也不能无限扩张线程池。
 */
@Slf4j
@Component
public class BoundedCapabilityRetryScheduler
        implements CapabilityRetryScheduler, DisposableBean {

    private final ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "data-agent-capability-retry");
                thread.setDaemon(true);
                return thread;
            });
    private final Map<String, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();

    @Override
    public void submit(Runnable task) {
        executor.submit(task);
    }

    @Override
    public void schedule(String capability, Duration delay, Runnable task) {
        long delayMillis = delay == null ? 0 : Math.max(0, delay.toMillis());
        // schedule + put 必须在同一原子操作里完成：否则旧任务可能先跑完并移除占位，
        // 随后 put 进来的已完成 future 又会覆盖/取消更新的重试，偶发丢一次调度。
        pending.compute(capability, (key, previous) -> {
            if (previous != null) {
                previous.cancel(false);
            }
            AtomicReference<ScheduledFuture<?>> self = new AtomicReference<>();
            ScheduledFuture<?> next = executor.schedule(() -> {
                try {
                    task.run();
                } catch (Exception e) {
                    log.error("{} capability retry failed unexpectedly", key, e);
                } finally {
                    ScheduledFuture<?> current = self.get();
                    if (current != null) {
                        pending.remove(key, current);
                    }
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
            self.set(next);
            return next.isDone() ? null : next;
        });
    }

    @Override
    public void destroy() {
        pending.values().forEach(future -> future.cancel(false));
        pending.clear();
        executor.shutdownNow();
    }
}
