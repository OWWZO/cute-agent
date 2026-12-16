package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.io.IOException;
import java.io.OutputStream;
import java.util.function.Consumer;

/**
 * 会话工作区统一能力端口：列表、stat、内容、监听。
 *
 * <p>实现只接收 {@link WorkspaceRef} 和相对路径，不接收宿主机绝对路径。
 * 本地磁盘、远端沙箱、对象存储各自实现一份，应用层与前端协议保持不变。</p>
 */
public interface WorkspaceProvider {

    String providerId();

    WorkspaceCapabilities capabilities();

    WorkspaceTree list(WorkspaceRef ref,
                       String path,
                       Integer limit,
                       Integer maxDepth,
                       boolean includeDirectories);

    WorkspaceEntry stat(WorkspaceRef ref, String path);

    WorkspaceContent open(WorkspaceRef ref, String path);

    void writeArchive(WorkspaceRef ref, OutputStream outputStream) throws IOException;

    WorkspaceWatch watch(WorkspaceRef ref, String relativeDir, boolean recursive);

    AutoCloseable subscribe(WorkspaceRef ref,
                            String watchId,
                            Consumer<WorkspaceChangeEvent> listener);

    void unwatch(WorkspaceRef ref, String watchId);

    record WorkspaceWatch(String watchId, String dirPath, boolean recursive) {
    }
}
