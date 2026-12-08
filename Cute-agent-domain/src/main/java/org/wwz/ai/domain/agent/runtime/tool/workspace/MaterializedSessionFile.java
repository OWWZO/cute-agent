package org.wwz.ai.domain.agent.runtime.tool.workspace;

/**
 * 单个会话上传附件的物化结果。
 *
 * <p>无论成功还是失败，每个非空上传条目都必须产出一条报告，供模型侧附件清单如实展示。
 * {@code reason} 只记录稳定原因码，不包含异常堆栈或原始下载地址。</p>
 */
public record MaterializedSessionFile(
        String displayName,
        String relativePath,
        String mimeType,
        Long fileSize,
        Status status,
        String reason
) {

    public enum Status {
        READY,
        NO_SOURCE_URL,
        DOWNLOAD_FAILED,
        EMPTY_CONTENT,
        OVERSIZED,
        INVALID_PATH,
        DUPLICATE_PATH,
        WRITE_FAILED,
        WORKSPACE_UNAVAILABLE
    }
}
