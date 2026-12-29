package org.wwz.ai.infrastructure.workspace;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePanelVisibility;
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

/**
 * 本地磁盘工作区 Provider：把列表、stat、内容读取和文件系统监听的本地实现收在一个入口后面。
 *
 * <p>宿主机路径解析只发生在这里；应用层只传 {@link WorkspaceRef} 和相对路径。</p>
 *
 * <p>根解析按 session 查 userId → 用户 Home 根（所有会话面板互见同一
 * Home），读不到 user 降级旧会话根。阶段5 删 watcher 实时链：面板
 * 改 home_version 拉取探针，Provider 只剩列表/stat/内容/整包。</p>
 */
@Slf4j
@Component
public class LocalFsWorkspaceProvider implements WorkspaceProvider {

    public static final String PROVIDER_ID = "local";

    private final WorkspaceService workspaceService;
    private final LocalFsWorkspaceStore store;

    public LocalFsWorkspaceProvider(WorkspaceService workspaceService,
                                    WorkspacePathGuard workspacePathGuard) {
        this.workspaceService = workspaceService;
        this.store = new LocalFsWorkspaceStore(workspacePathGuard);
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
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
                            || !WorkspacePanelVisibility.isVisible(entryName, "")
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
        // 读不到 user 返回 null，旧会话死链按不存在优雅降级。
        String sessionId = ref.sessionId();
        Path root = workspaceService.resolveSessionWorkspaceRootReadOnly(sessionId);
        if (root == null) {
            throw new IllegalStateException("workspace not found for session: " + sessionId);
        }
        return root;
    }
}
