package org.wwz.ai.application.agent.file;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.conversation.SessionProjectionIdleEvent;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作区 watcher 注册编排：授权、解析 WorkspaceRef、交给注册表去重，并负责会话释放。
 */
@Service
@RequiredArgsConstructor
public class WorkspaceFileWatchApplicationService {

    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;
    private final WorkspaceContext workspaceContext;
    private final WorkspaceWatchRegistry workspaceWatchRegistry;
    private final SessionProjectionService sessionProjectionService;

    public WorkspaceWatchRegistration register(String userId,
                                               String sessionId,
                                               String path,
                                               Boolean recursive) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        boolean effectiveRecursive = Boolean.TRUE.equals(recursive);
        WorkspaceRef ref = workspaceContext.ref(sessionId);
        WorkspaceWatchRegistry.RegisteredWatch watch = workspaceWatchRegistry.register(
                ref,
                sessionId,
                userId,
                path,
                effectiveRecursive,
                event -> publishWatchNotice(sessionId, event)
        );
        return new WorkspaceWatchRegistration(
                watch.watchId(),
                watch.providerId(),
                watch.rootSessionId(),
                watch.dirPath(),
                watch.recursive()
        );
    }

    public boolean unwatch(String userId, String watchId) {
        return workspaceWatchRegistry.unregister(userId, watchId);
    }

    @EventListener
    public void onSessionProjectionIdle(SessionProjectionIdleEvent event) {
        if (event != null) {
            releaseSession(event.sessionId());
        }
    }

    public void releaseSession(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return;
        }
        workspaceWatchRegistry.releaseSession(sessionId);
    }

    public int activeWatchCount(String sessionId) {
        return workspaceWatchRegistry.activeWatchCount(sessionId);
    }

    private void publishWatchNotice(String viewSessionId, WorkspaceChangeEvent event) {
        if (event == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "workspace.watch");
        payload.put("source", "watcher");
        payload.put("provider", event.providerId());
        payload.put("rootSessionId", event.rootSessionId());
        payload.put("sessionId", viewSessionId);
        payload.put("watchId", event.watchId());
        payload.put("dirPath", StringUtils.defaultString(event.dirPath()));
        if (StringUtils.isNotBlank(event.changedPath())) {
            payload.put("changedPath", event.changedPath());
        }
        payload.put("eventType", event.invalidated() ? "invalidated" : "changed");
        payload.put("invalidated", event.invalidated());
        payload.put("changeKind", event.kind() == null ? "MODIFIED" : event.kind().name());
        payload.put("sequence", event.sequence());
        payload.put("occurredAt", event.occurredAt());
        sessionProjectionService.publishWorkspaceWatchNotice(viewSessionId, payload);
    }

    public record WorkspaceWatchRegistration(
            String watchId,
            String providerId,
            String rootSessionId,
            String dirPath,
            boolean recursive
    ) {
    }
}
