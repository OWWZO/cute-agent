package org.wwz.ai.infrastructure.mcp.registry;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 为单个故障 MCP 安排冷却到期探测；同一服务始终只保留一个待执行任务。
 */
@Slf4j
@Component
public class McpCooldownProbeScheduler implements AutoCloseable {

    private final ScheduledExecutorService scheduler;
    private final Map<String, ScheduledFuture<?>> probes = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public McpCooldownProbeScheduler() {
        this(Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcp-cooldown-probe");
            thread.setDaemon(true);
            return thread;
        }));
    }

    McpCooldownProbeScheduler(ScheduledExecutorService scheduler) {
        this.scheduler = scheduler;
    }

    public synchronized void schedule(String mcpId, Instant retryAt, Runnable probe) {
        if (closed || StringUtils.isBlank(mcpId) || retryAt == null || probe == null) {
            return;
        }
        long delayMillis = Math.max(0L, Duration.between(Instant.now(), retryAt).toMillis());
        AtomicReference<ScheduledFuture<?>> selfRef = new AtomicReference<>();
        ScheduledFuture<?> future = scheduler.schedule(() -> {
            ScheduledFuture<?> self = selfRef.get();
            if (self != null) {
                probes.remove(mcpId, self);
            }
            try {
                probe.run();
            } catch (RuntimeException e) {
                log.warn("MCP 冷却探测任务异常: mcpId={}, reason={}", mcpId, e.getMessage());
            }
        }, delayMillis, TimeUnit.MILLISECONDS);
        selfRef.set(future);
        ScheduledFuture<?> previous = probes.put(mcpId, future);
        if (previous != null && previous != future && !previous.isDone()) {
            previous.cancel(false);
        }
    }

    public synchronized void cancel(String mcpId) {
        if (StringUtils.isBlank(mcpId)) {
            return;
        }
        ScheduledFuture<?> future = probes.remove(mcpId);
        if (future != null && !future.isDone()) {
            future.cancel(false);
        }
    }

    @Override
    @PreDestroy
    public synchronized void close() {
        closed = true;
        probes.values().forEach(future -> {
            if (future != null && !future.isDone()) {
                future.cancel(false);
            }
        });
        probes.clear();
        scheduler.shutdownNow();
    }
}
