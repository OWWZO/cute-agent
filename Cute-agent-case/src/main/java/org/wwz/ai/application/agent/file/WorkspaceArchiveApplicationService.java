package org.wwz.ai.application.agent.file;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;

import java.io.IOException;
import java.io.OutputStream;

/**
 * 将会话工作区打成 zip，供前端「下载全部」使用。
 */
@Service
@RequiredArgsConstructor
public class WorkspaceArchiveApplicationService {

    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;
    private final WorkspaceProviderRegistry workspaceProviderRegistry;
    private final WorkspaceContext workspaceContext;

    public void writeArchive(String userId, String sessionId, OutputStream outputStream) throws IOException {
        if (StringUtils.isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId不能为空");
        }
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        WorkspaceRef ref = workspaceContext.ref(sessionId);
        WorkspaceProvider provider = workspaceProviderRegistry.resolve(ref.providerId());
        provider.writeArchive(ref, outputStream);
    }
}
