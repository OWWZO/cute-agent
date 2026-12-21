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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
        // 先在锁内预占会话名额：并发 register 不能靠"建立完成后再计数"。
        Set<String> sessionWatches;
        synchronized (lock) {
            sessionWatches = logicalWatchesBySession.computeIfAbsent(
                    viewSessionId, ignored -> ConcurrentHashMap.newKeySet());
            if (sessionWatches.size() >= MAX_WATCHES_PER_SESSION) {
                throw new IllegalStateException("工作区监听数量超过上限");
            }
            sessionWatches.add(logicalWatchId);
        }
        PhysicalWatch physical;
        try {
            // 物理监听建立包含文件系统 IO，必须放在全局锁外：
            // 否则一个慢目录会堵住所有会话的注册/注销。
            physical = acquirePhysical(physicalKey, ref, normalizedDir, recursive);
        } catch (RuntimeException e) {
            releaseSessionSlot(viewSessionId, sessionWatches, logicalWatchId);
            throw e;
        }
        RegisteredWatch registered;
        synchronized (lock) {
            LogicalWatch logical = new LogicalWatch(
                    logicalWatchId,
                    userId,
                    viewSessionId,
                    ref.rootSessionId(),
                    physical,
                    listener
            );
            logicalWatches.put(logicalWatchId, logical);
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

    /**
     * 取得（或建立）共享物理监听。
     *
     * <p>只有第一个调用方真正做 IO，其余调用方在锁外等待同一份结果；
     * 建立失败时把占位从表里移除，下一次注册可以重新尝试，
     * 不会留下"永不推送的僵尸监听"。</p>
     */
    private PhysicalWatch acquirePhysical(String physicalKey,
                                          WorkspaceRef ref,
                                          String normalizedDir,
                                          boolean recursive) {
        PhysicalWatch physical;
        boolean creator = false;
        synchronized (lock) {
            physical = physicalWatches.get(physicalKey);
            if (physical == null) {
                physical = new PhysicalWatch(physicalKey, ref, recursive);
                physicalWatches.put(physicalKey, physical);
                creator = true;
            }
        }
        if (creator) {
            try {
                establishPhysical(physical, normalizedDir);
                return physical;
            } catch (RuntimeException e) {
                // 失败必须从表里移除：否则同 key 后续注册会复用一个永不推送的监听。
                synchronized (lock) {
                    physicalWatches.remove(physicalKey, physical);
                }
                physical.failed(e);
                throw e;
            }
        }
        physical.awaitReady();
        RuntimeException failure = physical.failure.get();
        if (failure != null) {
            throw failure;
        }
        return physical;
    }

    private void establishPhysical(PhysicalWatch physical, String normalizedDir) {
        WorkspaceProvider provider = workspaceProviderRegistry.resolve(
                physical.ref.providerId());
        WorkspaceProvider.WorkspaceWatch watch =
                provider.watch(physical.ref, normalizedDir, physical.recursive);
        AutoCloseable subscription = provider.subscribe(
                physical.ref,
                watch.watchId(),
                event -> fanOut(physical, event)
        );
        physical.established(watch.watchId(), watch.dirPath(), subscription);
    }

    private void releaseSessionSlot(String viewSessionId,
                                    Set<String> sessionWatches,
                                    String logicalWatchId) {
        synchronized (lock) {
            sessionWatches.remove(logicalWatchId);
            if (sessionWatches.isEmpty()) {
                logicalWatchesBySession.remove(viewSessionId, sessionWatches);
            }
        }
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
        // 锁内复制订阅者快照：logicalWatchIds 的增删都在锁内，
        // 锁外直接迭代普通 Set 会在并发注销时抛 ConcurrentModificationException。
        List<String> subscribers;
        synchronized (lock) {
            subscribers = new ArrayList<>(physical.logicalWatchIds);
        }
        for (String logicalId : subscribers) {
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
        private final boolean recursive;
        /** 增删都在 registry 锁内；fanOut 先复制快照再回调。 */
        private final Set<String> logicalWatchIds = new java.util.LinkedHashSet<>();
        private final CountDownLatch ready = new CountDownLatch(1);
        private final AtomicReference<RuntimeException> failure = new AtomicReference<>();
        private volatile String providerWatchId;
        private volatile String dirPath;
        private volatile AutoCloseable subscription;

        private PhysicalWatch(String physicalKey,
                              WorkspaceRef ref,
                              boolean recursive) {
            this.physicalKey = physicalKey;
            this.ref = ref;
            this.recursive = recursive;
        }

        private void established(String providerWatchId,
                                 String dirPath,
                                 AutoCloseable subscription) {
            this.providerWatchId = providerWatchId;
            this.dirPath = dirPath;
            this.subscription = subscription;
            ready.countDown();
        }

        private void failed(RuntimeException error) {
            failure.set(error);
            ready.countDown();
        }

        private void awaitReady() {
            try {
                ready.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待工作区监听建立被中断", e);
            }
        }
    }
}
