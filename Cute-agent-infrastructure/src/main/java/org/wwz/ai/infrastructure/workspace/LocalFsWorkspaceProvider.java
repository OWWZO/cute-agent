package org.wwz.ai.infrastructure.workspace;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceCapabilities;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.function.Consumer;

/**
 * 本地磁盘工作区 Provider：把列表、stat、内容读取和文件系统监听的本地实现收在一个入口后面。
 *
 * <p>宿主机路径解析只发生在这里；应用层只传 {@link WorkspaceRef} 和相对路径。</p>
 *
 * <p>阶段1：根解析按 session 查 userId → 用户 Home 根（所有会话面板互见同一 Home），
 * 读不到 user 降级旧会话根。watch/archive 暂留本地实现，阶段5/3 再处理
 * （前端拉取式面板 + 实时链删除、写路径与产物桥切换）。</p>
 */
@Slf4j
@Component
public class LocalFsWorkspaceProvider implements WorkspaceProvider, DisposableBean {

    public static final String PROVIDER_ID = "local";

    private final WorkspaceService workspaceService;
    private final LocalFsWorkspaceStore store;
    private final LocalFsWorkspaceFileWatcher watcher;

    public LocalFsWorkspaceProvider(WorkspaceService workspaceService,
                                    WorkspacePathGuard workspacePathGuard) {
        this.workspaceService = workspaceService;
        this.store = new LocalFsWorkspaceStore(workspacePathGuard);
        this.watcher = new LocalFsWorkspaceFileWatcher(workspacePathGuard);
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public WorkspaceCapabilities capabilities() {
        return new WorkspaceCapabilities(true, true, false, false);
    }

    @Override
    public WorkspaceTree list(WorkspaceRef ref,
                              String path,
                              Integer limit,
                              Integer maxDepth,
                              boolean includeDirectories) {
        return store.list(requireRoot(ref), path, limit, maxDepth, includeDirectories);
    }

    @Override
    public WorkspaceEntry stat(WorkspaceRef ref, String path) {
        return store.stat(requireRoot(ref), path);
    }

    @Override
    public WorkspaceContent open(WorkspaceRef ref, String path) {
        return store.open(requireRoot(ref), path);
    }

    @Override
    public void writeArchive(WorkspaceRef ref, OutputStream outputStream) throws IOException {
        Path root = requireRoot(ref);
        try (ZipOutputStream zip = new ZipOutputStream(outputStream)) {
            if (!Files.isDirectory(root)) {
                return;
            }
            Path realRoot = root.toRealPath();
            try (Stream<Path> walk = Files.walk(root)) {
                var files = walk
                        .filter(Files::isRegularFile)
                        .filter(path -> !Files.isSymbolicLink(path))
                        .iterator();
                while (files.hasNext()) {
                    Path file = files.next();
                    Path relative = root.relativize(file);
                    String entryName = relative.toString().replace('\\', '/');
                    if (entryName.isBlank()
                            || relative.isAbsolute()
                            || relative.startsWith("..")
                            || !file.toRealPath().startsWith(realRoot)) {
                        continue;
                    }
                    zip.putNextEntry(new ZipEntry(entryName));
                    Files.copy(file, zip);
                    zip.closeEntry();
                }
            }
        }
    }

    @Override
    public WorkspaceWatch watch(WorkspaceRef ref, String relativeDir, boolean recursive) {
        return watcher.watch(ref, requireRoot(ref), relativeDir, recursive);
    }

    @Override
    public AutoCloseable subscribe(WorkspaceRef ref,
                                   String watchId,
                                   Consumer<WorkspaceChangeEvent> listener) {
        return watcher.subscribe(watchId, listener);
    }

    @Override
    public void unwatch(WorkspaceRef ref, String watchId) {
        watcher.unwatch(watchId);
    }

    @Override
    public void destroy() {
        watcher.disposeAll();
    }

    private Path requireRoot(WorkspaceRef ref) {
        if (ref == null) {
            throw new IllegalArgumentException("workspace ref is required");
        }
        if (!PROVIDER_ID.equals(ref.providerId())) {
            throw new IllegalArgumentException("不支持的 workspace provider: " + ref.providerId());
        }
        if (!workspaceService.isEnabled()) {
            throw new IllegalStateException("工作区未启用");
        }
        // 按发起会话查 owner（子会话沿血缘上溯），面板因此看到整个用户 Home；
        // 读不到 user 时 WorkspaceService 内部降级旧会话根。
        String sessionId = StringUtils.defaultIfBlank(ref.sessionId(), ref.rootSessionId());
        return workspaceService.resolveSessionWorkspaceRootReadOnly(sessionId);
    }
}
