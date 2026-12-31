package org.wwz.ai.application.agent.file;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;

import java.io.IOException;
import java.io.OutputStream;

/**
 * 将用户 Home 打成 zip，供前端「下载全部」使用。
 *
 * <p>Java 直读 Home 迁移第一批：打包在 Python Home API 流式完成
 * （黑名单与文件面板同口径），Java 只做会话授权并转发流，
 * 不再本地 walk/copy 用户 Home。</p>
 */
@Service
@RequiredArgsConstructor
public class WorkspaceArchiveApplicationService {

    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    /** setter 注入与 WorkspaceFileApplicationService 同口径，避免改构造器签名。 */
    private HomeFileClient homeFileClient;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHomeFileClient(HomeFileClient homeFileClient) {
        this.homeFileClient = homeFileClient;
    }

    public void writeArchive(String userId, String sessionId, OutputStream outputStream) throws IOException {
        if (StringUtils.isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId不能为空");
        }
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        if (homeFileClient == null || !homeFileClient.isAvailable()) {
            throw new IllegalStateException("Home file service unavailable");
        }
        homeFileClient.archive(userId, "", "", outputStream);
    }
}
