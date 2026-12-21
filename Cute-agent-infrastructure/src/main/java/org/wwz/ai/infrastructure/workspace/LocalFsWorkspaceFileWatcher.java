package org.wwz.ai.infrastructure.workspace;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeKind;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 本地磁盘工作区 watcher。
 *
 * <p>一个 WatchService + 一个轮询线程 + 一个防抖线程服务全部目录，避免按目录起线程。
 * 同一目录的多个注册共享底层 WatchKey，注册全部释放后才取消监听。</p>
 */
@Slf4j
@RequiredArgsConstructor
class LocalFsWorkspaceFileWatcher {

    private static final long DEBOUNCE_MILLIS = 150L;
    /**
     * 防抖的最大等待：持续写入时每个事件都会重置 150ms 定时器，
     * 没有上限就等于永不 flush。到达该上限必须无条件推一次。
     */
    private static final long MAX_WAIT_MILLIS = 2_000L;
    /**
     * 单次待推送路径上限。构建产物刷屏时不能无界累积，
     * 超限直接退化成 INVALIDATED，让前端做一次全量刷新。
     */
    private static final int MAX_PENDING_PATHS = 2_048;
    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", ".svn", ".hg", ".cute", "node_modules", ".venv", "__pycache__", ".cache"
    );

    private final WorkspacePathGuard workspacePathGuard;
    private final Object lock = new Object();
    private final Map<String, Registration> registrations = new ConcurrentHashMap<>();
    private final Map<Path, DirectoryNode> nodes = new HashMap<>();
    private final Map<WatchKey, DirectoryNode> nodesByKey = new HashMap<>();
    private final AtomicLong idSequence = new AtomicLong();
    private final AtomicLong mergedEvents = new AtomicLong();

    private WatchService watchService;
    private Thread pollThread;
    private ScheduledExecutorService debounceExecutor;
    private volatile boolean running;

    public WorkspaceProvider.WorkspaceWatch watch(WorkspaceRef ref,
                                                  Path workspaceRoot,
                                                  String relativeDir,
                                                  boolean recursive) {
        Path root = requireWorkspaceRoot(workspaceRoot);
        String dirPath = normalizeRelativeDir(relativeDir);
        Path baseDir = resolveWatchDirectory(root, dirPath);
        String watchId = "watch-" + System.currentTimeMillis() + "-"
                + idSequence.incrementAndGet();
        Registration registration = new Registration(
                watchId, ref, root, baseDir, dirPath, recursive);
        synchronized (lock) {
            ensureStartedLocked();
            registrations.put(watchId, registration);
            try {
                registerDirectoryLocked(baseDir, watchId);
                if (recursive) {
                    registerRecursiveChildrenLocked(baseDir, watchId);
                }
            } catch (RuntimeException e) {
                registrations.remove(watchId);
                removeWatchIdFromNodesLocked(watchId);
                throw e;
            }
        }
        return new WorkspaceProvider.WorkspaceWatch(watchId, dirPath, recursive);
    }

    public void unwatch(String watchId) {
        if (StringUtils.isBlank(watchId)) {
            return;
        }
        synchronized (lock) {
            Registration registration = registrations.remove(watchId);
            if (registration == null) {
                return;
            }
            synchronized (registration) {
                if (registration.flushFuture != null) {
                    registration.flushFuture.cancel(false);
                    registration.flushFuture = null;
                }
            }
            removeWatchIdFromNodesLocked(watchId);
        }
    }

    public AutoCloseable subscribe(String watchId,
                                   Consumer<WorkspaceChangeEvent> listener) {
        if (StringUtils.isBlank(watchId) || listener == null) {
            return () -> {
            };
        }
        Registration registration = registrations.get(watchId);
        if (registration == null) {
            return () -> {
            };
        }
        registration.listeners.add(listener);
        return () -> registration.listeners.remove(listener);
    }

    public void disposeAll() {
        List<WatchKey> keys;
        synchronized (lock) {
            running = false;
            for (Registration registration : registrations.values()) {
                synchronized (registration) {
                    if (registration.flushFuture != null) {
                        registration.flushFuture.cancel(false);
                        registration.flushFuture = null;
                    }
                }
            }
            registrations.clear();
            keys = new ArrayList<>(nodesByKey.keySet());
            nodes.clear();
            nodesByKey.clear();
        }
        for (WatchKey key : keys) {
            try {
                key.cancel();
            } catch (RuntimeException ignored) {
                // 关闭阶段忽略失效 key
            }
        }
        if (watchService != null) {
            try {
                watchService.close();
            } catch (IOException e) {
                log.debug("关闭工作区 WatchService 失败", e);
            }
            watchService = null;
        }
        if (debounceExecutor != null) {
            debounceExecutor.shutdownNow();
            debounceExecutor = null;
        }
        pollThread = null;
    }

    public int activeRegistrationCount() {
        return registrations.size();
    }

    public int activeDirectoryWatcherCount() {
        synchronized (lock) {
            return nodes.size();
        }
    }

    public long mergedEventCount() {
        return mergedEvents.get();
    }

    private void ensureStartedLocked() {
        if (running && watchService != null) {
            return;
        }
        try {
            watchService = FileSystems.getDefault().newWatchService();
        } catch (IOException e) {
            throw new WorkspaceAccessException("无法启动工作区文件监听", e);
        }
        debounceExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "workspace-watch-debounce");
            thread.setDaemon(true);
            return thread;
        });
        running = true;
        WatchService service = watchService;
        pollThread = new Thread(() -> pollLoop(service), "workspace-watch-poller");
        pollThread.setDaemon(true);
        pollThread.start();
    }

    private void pollLoop(WatchService service) {
        while (running) {
            WatchKey key;
            try {
                key = service.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ClosedWatchServiceException e) {
                return;
            }
            DirectoryNode node;
            synchronized (lock) {
                node = nodesByKey.get(key);
            }
            if (node == null) {
                key.cancel();
                continue;
            }
            for (WatchEvent<?> event : key.pollEvents()) {
                if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                    handleDirectoryInvalidated(node);
                    continue;
                }
                if (!(event.context() instanceof Path childName)) {
                    continue;
                }
                handleChildEvent(node, node.directory.resolve(childName).normalize(), event.kind());
            }
            boolean valid;
            try {
                valid = key.reset();
            } catch (RuntimeException e) {
                valid = false;
            }
            if (!valid) {
                handleKeyInvalid(node, key);
            }
        }
    }

    private void handleChildEvent(DirectoryNode node, Path child, WatchEvent.Kind<?> eventKind) {
        synchronized (lock) {
            if (eventKind == StandardWatchEventKinds.ENTRY_CREATE
                    && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(child)) {
                for (Registration registration : registrations.values()) {
                    if (registration.recursive
                            && child.startsWith(registration.baseDir)
                            && !isIgnored(child)) {
                        registerDirectoryLocked(child, registration.watchId);
                        registerRecursiveChildrenLocked(child, registration.watchId);
                    }
                }
            }
            for (Registration registration : registrations.values()) {
                if (!registration.registeredDirs.contains(node.directory)
                        && !(registration.recursive
                        && child.startsWith(registration.baseDir))) {
                    continue;
                }
                String changedPath = relativePath(registration.workspaceRoot, child);
                if (StringUtils.isBlank(changedPath)) {
                    continue;
                }
                scheduleEventLocked(registration, changedPath, mapKind(eventKind));
            }
        }
    }

    private void handleDirectoryInvalidated(DirectoryNode node) {
        synchronized (lock) {
            for (String watchId : node.watchIds) {
                Registration registration = registrations.get(watchId);
                if (registration != null) {
                    scheduleInvalidatedLocked(registration);
                }
            }
        }
    }

    private void handleKeyInvalid(DirectoryNode node, WatchKey key) {
        synchronized (lock) {
            nodesByKey.remove(key);
            if (nodes.get(node.directory) == node) {
                nodes.remove(node.directory);
            }
            for (String watchId : new HashSet<>(node.watchIds)) {
                Registration registration = registrations.get(watchId);
                if (registration == null) {
                    continue;
                }
                registration.registeredDirs.remove(node.directory);
                scheduleInvalidatedLocked(registration);
            }
        }
    }

    private void scheduleEventLocked(Registration registration,
                                     String changedPath,
                                     WorkspaceChangeKind kind) {
        synchronized (registration) {
            registration.pendingAny = true;
            if (kind == null) {
                registration.pendingInvalidated = true;
            } else if (StringUtils.isNotBlank(changedPath)) {
                registration.pendingPaths.merge(
                        changedPath, kind, LocalFsWorkspaceFileWatcher::mergeKind);
                if (registration.pendingPaths.size() > MAX_PENDING_PATHS) {
                    // 无界累积本身就是风险：丢弃明细，只告诉前端「需要全量刷新」。
                    registration.pendingPaths.clear();
                    registration.pendingInvalidated = true;
                }
            }
            long now = System.nanoTime();
            if (registration.firstPendingAtNanos == 0L) {
                registration.firstPendingAtNanos = now;
            }
            if (registration.flushFuture != null) {
                registration.flushFuture.cancel(false);
                mergedEvents.incrementAndGet();
            }
            ScheduledExecutorService executor = debounceExecutor;
            if (executor == null || executor.isShutdown()) {
                return;
            }
            long waitedMillis = TimeUnit.NANOSECONDS.toMillis(
                    now - registration.firstPendingAtNanos);
            long delay = Math.max(0L, Math.min(DEBOUNCE_MILLIS,
                    MAX_WAIT_MILLIS - waitedMillis));
            registration.flushFuture = executor.schedule(
                    () -> flushRegistration(registration),
                    delay,
                    TimeUnit.MILLISECONDS
            );
        }
    }

    private void scheduleInvalidatedLocked(Registration registration) {
        scheduleEventLocked(registration, null, null);
    }

    private void flushRegistration(Registration registration) {
        Map<String, WorkspaceChangeKind> changedPaths;
        boolean invalidated;
        synchronized (registration) {
            registration.flushFuture = null;
            if (!registration.pendingAny) {
                return;
            }
            invalidated = registration.pendingInvalidated;
            changedPaths = new LinkedHashMap<>(registration.pendingPaths);
            registration.pendingPaths.clear();
            registration.pendingInvalidated = false;
            registration.pendingAny = false;
        registration.firstPendingAtNanos = 0L;
        }
        if (!registrations.containsKey(registration.watchId)) {
            return;
        }
        for (Map.Entry<String, WorkspaceChangeKind> entry : changedPaths.entrySet()) {
            publish(registration, entry.getKey(), entry.getValue(), false);
        }
        if (invalidated) {
            publish(registration, null, WorkspaceChangeKind.INVALIDATED, true);
        }
    }

    private void publish(Registration registration,
                         String changedPath,
                         WorkspaceChangeKind kind,
                         boolean invalidated) {
        WorkspaceChangeEvent event = new WorkspaceChangeEvent(
                registration.ref.providerId(),
                registration.watchId,
                registration.ref.rootSessionId(),
                registration.ref.sessionId(),
                registration.relativeDir,
                changedPath,
                kind,
                registration.sequence.incrementAndGet(),
                System.currentTimeMillis(),
                invalidated
        );
        for (Consumer<WorkspaceChangeEvent> listener : registration.listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                log.warn("工作区 watcher 回调失败 watchId={}", registration.watchId, e);
            }
        }
    }

    private static WorkspaceChangeKind mergeKind(WorkspaceChangeKind existing,
                                                 WorkspaceChangeKind incoming) {
        if (existing == WorkspaceChangeKind.DELETED || incoming == WorkspaceChangeKind.DELETED) {
            return WorkspaceChangeKind.DELETED;
        }
        if (existing == WorkspaceChangeKind.CREATED || incoming == WorkspaceChangeKind.CREATED) {
            return WorkspaceChangeKind.CREATED;
        }
        return WorkspaceChangeKind.MODIFIED;
    }

    private static WorkspaceChangeKind mapKind(WatchEvent.Kind<?> kind) {
        if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
            return WorkspaceChangeKind.CREATED;
        }
        if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
            return WorkspaceChangeKind.DELETED;
        }
        return WorkspaceChangeKind.MODIFIED;
    }

    private void registerDirectoryLocked(Path directory, String watchId) {
        Registration registration = registrations.get(watchId);
        if (registration == null) {
            return;
        }
        DirectoryNode node = nodes.get(directory);
        if (node == null) {
            try {
                WatchKey key = directory.register(
                        watchService,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_MODIFY,
                        StandardWatchEventKinds.ENTRY_DELETE
                );
                node = new DirectoryNode(directory, key);
                nodes.put(directory, node);
                nodesByKey.put(key, node);
            } catch (IOException | ClosedWatchServiceException e) {
                throw new WorkspaceAccessException("无法监听工作区目录", e);
            }
        }
        node.watchIds.add(watchId);
        registration.registeredDirs.add(directory);
    }

    private void registerRecursiveChildrenLocked(Path baseDir, String watchId) {
        try {
            Files.walkFileTree(baseDir, Set.of(), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (Files.isSymbolicLink(dir) || (!dir.equals(baseDir) && isIgnored(dir))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (!dir.equals(baseDir)) {
                        registerDirectoryLocked(dir, watchId);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.debug("递归注册工作区子目录失败 baseDir={}", baseDir, e);
        }
    }

    private void removeWatchIdFromNodesLocked(String watchId) {
        List<DirectoryNode> emptyNodes = new ArrayList<>();
        for (DirectoryNode node : nodes.values()) {
            if (node.watchIds.remove(watchId) && node.watchIds.isEmpty()) {
                emptyNodes.add(node);
            }
        }
        for (DirectoryNode node : emptyNodes) {
            nodes.remove(node.directory);
            nodesByKey.remove(node.key);
            try {
                node.key.cancel();
            } catch (RuntimeException ignored) {
                // key 可能已被系统取消
            }
        }
    }

    private Path requireWorkspaceRoot(Path workspaceRoot) {
        if (workspaceRoot == null) {
            throw new WorkspaceAccessException("workspace root is not configured");
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAccessException("工作区目录不存在");
        }
        try {
            return root.toRealPath();
        } catch (IOException e) {
            throw new WorkspaceAccessException("工作区目录不可访问", e);
        }
    }

    private Path resolveWatchDirectory(Path realRoot, String relativeDir) {
        if (StringUtils.isBlank(relativeDir)) {
            return realRoot;
        }
        Path candidate = realRoot.resolve(relativeDir).normalize();
        Path guarded = workspacePathGuard.ensureUnderRoot(realRoot, candidate);
        try {
            Path realTarget = guarded.toRealPath();
            if (!realTarget.startsWith(realRoot)) {
                throw new WorkspaceAccessException("path is outside allowed roots");
            }
            if (containsSymlink(realRoot, realTarget)) {
                throw new WorkspaceAccessException("工作区监听不支持符号链接");
            }
            if (!Files.isDirectory(realTarget, LinkOption.NOFOLLOW_LINKS)) {
                throw new WorkspaceAccessException("工作区目录不存在");
            }
            return realTarget;
        } catch (IOException e) {
            throw new WorkspaceAccessException("工作区目录不存在", e);
        }
    }

    private static boolean containsSymlink(Path root, Path target) {
        if (Files.isSymbolicLink(target)) {
            return true;
        }
        Path relative = root.relativize(target);
        Path current = root;
        for (Path part : relative) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeRelativeDir(String rawPath) {
        if (StringUtils.isBlank(rawPath)) {
            return "";
        }
        String raw = rawPath.trim();
        if (Path.of(raw).isAbsolute()) {
            throw new WorkspaceAccessException("path must be relative");
        }
        String normalized = raw.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    private static String relativePath(Path root, Path target) {
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            return null;
        }
        return root.relativize(normalized).toString().replace('\\', '/');
    }

    private static boolean isIgnored(Path dir) {
        Path name = dir.getFileName();
        return name != null && IGNORED_DIRS.contains(name.toString());
    }

    private static final class DirectoryNode {
        private final Path directory;
        private final WatchKey key;
        private final Set<String> watchIds = new HashSet<>();

        private DirectoryNode(Path directory, WatchKey key) {
            this.directory = directory;
            this.key = key;
        }
    }

    private static final class Registration {
        private final String watchId;
        private final WorkspaceRef ref;
        private final Path workspaceRoot;
        private final Path baseDir;
        private final String relativeDir;
        private final boolean recursive;
        private final Set<Path> registeredDirs = new HashSet<>();
        private final CopyOnWriteArrayList<Consumer<WorkspaceChangeEvent>> listeners =
                new CopyOnWriteArrayList<>();
        private final Map<String, WorkspaceChangeKind> pendingPaths = new HashMap<>();
        private final AtomicLong sequence = new AtomicLong();
        private boolean pendingAny;
        private boolean pendingInvalidated;
    /** 本轮第一个未推送事件的时刻；用于计算防抖的最大等待。 */
    private long firstPendingAtNanos;
        private ScheduledFuture<?> flushFuture;

        private Registration(String watchId,
                             WorkspaceRef ref,
                             Path workspaceRoot,
                             Path baseDir,
                             String relativeDir,
                             boolean recursive) {
            this.watchId = watchId;
            this.ref = ref;
            this.workspaceRoot = workspaceRoot;
            this.baseDir = baseDir;
            this.relativeDir = relativeDir;
            this.recursive = recursive;
        }
    }
}
