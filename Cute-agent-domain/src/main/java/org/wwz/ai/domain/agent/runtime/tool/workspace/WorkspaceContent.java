package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.io.IOException;
import java.io.InputStream;

/**
 * 文件内容下发三态：本地流、重定向、签名 URL。
 *
 * <p>上层只依赖这个接口；具体是本地磁盘、远端代理还是对象存储由 Provider 决定。</p>
 */
public sealed interface WorkspaceContent
        permits WorkspaceContent.StreamContent,
                WorkspaceContent.RedirectContent,
                WorkspaceContent.SignedUrlContent {

    String fileName();

    long size();

    String contentType();

    String version();

    @FunctionalInterface
    interface StreamOpener {
        InputStream open() throws IOException;
    }

    record StreamContent(
            String fileName,
            long size,
            String contentType,
            String version,
            StreamOpener opener
    ) implements WorkspaceContent {
    }

    record RedirectContent(
            String fileName,
            long size,
            String contentType,
            String version,
            String location
    ) implements WorkspaceContent {
    }

    record SignedUrlContent(
            String fileName,
            long size,
            String contentType,
            String version,
            String url,
            long expiresAt
    ) implements WorkspaceContent {
    }
}
