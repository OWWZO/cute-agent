package org.wwz.ai.application.agent.file;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 工作区逻辑订阅注册表。
 *
 * <p>前端每次目录注册都是逻辑订阅；真正下到 Provider 的物理监听按
 * {@code providerId + rootSessionId + dir + recursive} 去重并引用计数。
 * 多标签页或多个子会话查看同一目录时共享一份物理监听。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkspaceWatchRegistry {

    private static final int MAX_WATCHES_PER_SESSION = 256;

    private final WorkspaceProviderRegistry workspaceProviderRegistry;
    private final Object lock = new Object();
    private final Map<String, LogicalWatch> logicalWatches = new ConcurrentHashMap<>();
    private final Map<String, PhysicalWatch> physicalWatches = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> logicalWatchesBySession = new ConcurrentHashMap<>();
    private final AtomicLong idSequence = new AtomicLong();

    public RegisteredWatch register(WorkspaceRef ref,
                                    String viewSessionId,
                                    String userId,
                                    String dirPath,
                                    boolean recursive,
                                    Consumer<WorkspaceChangeEvent> listener) {
        String normalizedDir = normalizeDir(dirPath);
        String physicalKey = physicalKey(ref, normalizedDir, recursive);
        String logicalWatchId = "watch-" + System.currentTimeMillis() + "-"
                + idSequence.incrementAndGet();
        RegisteredWatch registered;
        synchronized (lock) {
            Set<String> current = logicalWatchesBySession.computeIfAbsent(
                    viewSessionId, ignored -> new LinkedHashSet<>());
            if (current.size() >= MAX_WATCHES_PER_SESSION) {
                throw new IllegalStateException("工作区监听数量超过上限");
            }

            WorkspaceProvider workspaceProvider =
                    workspaceProviderRegistry.resolve(ref.providerId());
            PhysicalWatch physical = physicalWatches.get(physicalKey);
            if (physical == null) {
                WorkspaceProvider.WorkspaceWatch watch =
                        workspaceProvider.watch(ref, normalizedDir, recursive);
                PhysicalWatch created = new PhysicalWatch(
                        physicalKey, ref, watch.watchId(), watch.dirPath(), recursive);
                physicalWatches.put(physicalKey, created);
                AutoCloseable subscription = workspaceProvider.subscribe(
                        ref,
                        watch.watchId(),
                        event -> fanOut(created, event)
                );
                created.subscription = subscription;
                physical = created;
            }
            final PhysicalWatch physicalRef = physical;
            LogicalWatch logical = new LogicalWatch(
                    logicalWatchId,
                    userId,
                    viewSessionId,
                    ref.rootSessionId(),
                    physicalRef,
                    listener
            );
            logicalWatches.put(logicalWatchId, logical);
            current.add(logicalWatchId);
            physical.logicalWatchIds.add(logicalWatchId);
            registered = new RegisteredWatch(
                    logicalWatchId,
                    ref.providerId(),
                    ref.rootSessionId(),
                    physical.dirPath,
                    recursive
            );
        }
        return registered;
    }

    public boolean unregister(String userId, String logicalWatchId) {
        if (StringUtils.isBlank(logicalWatchId)) {
            return false;
        }
        PhysicalWatch physicalToClose = null;
        synchronized (lock) {
            LogicalWatch logical = logicalWatches.get(logicalWatchId);
            if (logical == null) {
                return false;
            }
            if (!StringUtils.equals(logical.userId, userId)) {
                throw new SessionOwnershipDeniedException("当前用户无权释放该工作区监听");
            }
            removeLogicalLocked(logical);
            physicalToClose = detachPhysicalIfUnusedLocked(logical.physical);
        }
        if (physicalToClose != null) {
            closePhysical(physicalToClose);
        }
        return true;
    }

    public void releaseSession(String viewSessionId) {
        if (StringUtils.isBlank(viewSessionId)) {
            return;
        }
        List<PhysicalWatch> toClose = new ArrayList<>();
        synchronized (lock) {
            Set<String> logicalIds = logicalWatchesBySession.remove(viewSessionId);
            if (logicalIds == null) {
                return;
            }
            for (String logicalId : new ArrayList<>(logicalIds)) {
                LogicalWatch logical = logicalWatches.get(logicalId);
                if (logical == null) {
                    continue;
                }
                removeLogicalLocked(logical);
                PhysicalWatch unused = detachPhysicalIfUnusedLocked(logical.physical);
                if (unused != null) {
                    toClose.add(unused);
                }
            }
        }
        for (PhysicalWatch physical : toClose) {
            closePhysical(physical);
        }
    }

    public int activeWatchCount(String viewSessionId) {
        Set<String> current = logicalWatchesBySession.get(viewSessionId);
        return current == null ? 0 : current.size();
    }

    public int activePhysicalWatchCount() {
        return physicalWatches.size();
    }

    private void fanOut(PhysicalWatch physical, WorkspaceChangeEvent event) {
        if (event == null) {
            return;
        }
        for (String logicalId : new ArrayList<>(physical.logicalWatchIds)) {
            LogicalWatch logical = logicalWatches.get(logicalId);
            if (logical == null || logical.listener == null) {
                continue;
            }
            try {
                logical.listener.accept(new WorkspaceChangeEvent(
                        event.providerId(),
                        logical.logicalWatchId,
                        event.rootSessionId(),
                        logical.viewSessionId,
                        event.dirPath(),
                        event.changedPath(),
                        event.kind(),
                        event.sequence(),
                        event.occurredAt(),
                        event.invalidated()
                ));
            } catch (RuntimeException e) {
                log.warn("工作区 watcher 回调失败 watchId={}", logicalId, e);
            }
        }
    }

    private void removeLogicalLocked(LogicalWatch logical) {
        logicalWatches.remove(logical.logicalWatchId);
        Set<String> current = logicalWatchesBySession.get(logical.viewSessionId);
        if (current != null) {
            current.remove(logical.logicalWatchId);
            if (current.isEmpty()) {
                logicalWatchesBySession.remove(logical.viewSessionId, current);
            }
        }
        logical.physical.logicalWatchIds.remove(logical.logicalWatchId);
    }

    private PhysicalWatch detachPhysicalIfUnusedLocked(PhysicalWatch physical) {
        if (!physical.logicalWatchIds.isEmpty()) {
            return null;
        }
        physicalWatches.remove(physical.physicalKey, physical);
        return physical;
    }

    private void closePhysical(PhysicalWatch physical) {
        try {
            if (physical.subscription != null) {
                physical.subscription.close();
            }
        } catch (Exception e) {
            log.debug("关闭工作区 watcher 订阅失败 watchId={}", physical.providerWatchId, e);
        }
        try {
            workspaceProviderRegistry.resolve(physical.ref.providerId())
                    .unwatch(physical.ref, physical.providerWatchId);
        } catch (RuntimeException e) {
            log.debug("释放工作区 watcher 失败 watchId={}", physical.providerWatchId, e);
        }
    }

    private static String physicalKey(WorkspaceRef ref, String dirPath, boolean recursive) {
        return StringUtils.defaultString(ref.providerId())
                + "|" + StringUtils.defaultString(ref.rootSessionId())
                + "|" + dirPath
                + "|" + recursive;
    }

    private static String normalizeDir(String rawPath) {
        if (StringUtils.isBlank(rawPath)) {
            return "";
        }
        String normalized = rawPath.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public record RegisteredWatch(
            String watchId,
            String providerId,
            String rootSessionId,
            String dirPath,
            boolean recursive
    ) {
    }

    private static final class LogicalWatch {
        private final String logicalWatchId;
        private final String userId;
        private final String viewSessionId;
        private final String rootSessionId;
        private final PhysicalWatch physical;
        private final Consumer<WorkspaceChangeEvent> listener;

        private LogicalWatch(String logicalWatchId,
                             String userId,
                             String viewSessionId,
                             String rootSessionId,
                             PhysicalWatch physical,
                             Consumer<WorkspaceChangeEvent> listener) {
            this.logicalWatchId = logicalWatchId;
            this.userId = userId;
            this.viewSessionId = viewSessionId;
            this.rootSessionId = rootSessionId;
            this.physical = physical;
            this.listener = listener;
        }
    }

    private static final class PhysicalWatch {
        private final String physicalKey;
        private final WorkspaceRef ref;
        private final String providerWatchId;
        private final String dirPath;
        private final boolean recursive;
        private final Set<String> logicalWatchIds = new LinkedHashSet<>();
        private AutoCloseable subscription;

        private PhysicalWatch(String physicalKey,
                              WorkspaceRef ref,
                              String providerWatchId,
                              String dirPath,
                              boolean recursive) {
            this.physicalKey = physicalKey;
            this.ref = ref;
            this.providerWatchId = providerWatchId;
            this.dirPath = dirPath;
            this.recursive = recursive;
        }
    }
}
