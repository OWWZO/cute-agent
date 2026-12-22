package org.wwz.ai.application.agent.conversation;

import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;

import java.time.LocalDateTime;

/**
 * 会话列表管理动作：置顶/取消置顶、删除。
 * <p>与重命名同一口径：先过会话归属鉴权再写；删除是软删，
 * 列表/详情/树查询都过滤 {@code deleted=0}，run 数据保留可审计。</p>
 */
@Service
public class ConversationSessionManagementApplicationService {

    private final IExecutionLedgerWriteRepository executionLedgerWriteRepository;
    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    public ConversationSessionManagementApplicationService(
            IExecutionLedgerWriteRepository executionLedgerWriteRepository,
            ConversationSessionAuthorizationService conversationSessionAuthorizationService) {
        this.executionLedgerWriteRepository = executionLedgerWriteRepository;
        this.conversationSessionAuthorizationService = conversationSessionAuthorizationService;
    }

    /** 置顶/取消置顶。返回落库后的 pinnedAt（取消时为 null）。 */
    public PinResult setPinned(String userId, String sessionId, boolean pinned) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        LocalDateTime pinnedAt = pinned ? LocalDateTime.now() : null;
        int updated = executionLedgerWriteRepository.updateSessionPinnedAt(sessionId, pinnedAt);
        if (updated != 1) {
            throw new IllegalStateException("会话不存在或已删除");
        }
        return new PinResult(sessionId, pinnedAt);
    }

    /** 删除会话（软删）。 */
    public void delete(String userId, String sessionId) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        int updated = executionLedgerWriteRepository.softDeleteSession(sessionId);
        if (updated != 1) {
            throw new IllegalStateException("会话不存在或已删除");
        }
    }

    public record PinResult(String sessionId, LocalDateTime pinnedAt) {
    }
}
