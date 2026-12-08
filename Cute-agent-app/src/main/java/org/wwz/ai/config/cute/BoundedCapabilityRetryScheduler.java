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
        ScheduledFuture<?> next = executor.schedule(() -> {
            pending.remove(capability);
            try {
                task.run();
            } catch (Exception e) {
                log.error("{} capability retry failed unexpectedly", capability, e);
            }
        }, delayMillis, TimeUnit.MILLISECONDS);
        ScheduledFuture<?> previous = pending.put(capability, next);
        if (previous != null) {
            previous.cancel(false);
        }
    }

    @Override
    public void destroy() {
        pending.values().forEach(future -> future.cancel(false));
        pending.clear();
        executor.shutdownNow();
    }
}
