package org.wwz.ai.application.agent.conversation;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.conversation.SessionTitleGenerator;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.SessionKind;
import org.wwz.ai.domain.agent.ledger.model.SessionTitleSource;
import org.wwz.ai.types.agent.config.AgentExecutorNames;
import org.wwz.ai.types.agent.config.SessionTitleProperties;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * 会话标题自动命名应用服务。
 * <p>只在首轮 run 落库后调度一次，异步调用模型并带来源守卫写回；
 * 失败、超时、被用户改名或被撤销都不会影响主对话。</p>
 */
@Slf4j
@Service
public class SessionTitleApplicationService {

    private static final int MAX_CUSTOM_TITLE_CHARS = 80;

    /** 同一会话同一 requestId 的进程内去重；跨进程仍由 SQL 的来源与 requestId 守卫兜底。 */
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();

    private final IExecutionLedgerWriteRepository executionLedgerWriteRepository;
    private final SessionTitleGenerator sessionTitleGenerator;
    private final SessionTitleProperties sessionTitleProperties;
    private final AgentSessionEventBus agentSessionEventBus;
    private final SessionProjectionService sessionProjectionService;
    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;
    private final Executor taskExecutor;

    public SessionTitleApplicationService(
            IExecutionLedgerWriteRepository executionLedgerWriteRepository,
            SessionTitleGenerator sessionTitleGenerator,
            SessionTitleProperties sessionTitleProperties,
            AgentSessionEventBus agentSessionEventBus,
            SessionProjectionService sessionProjectionService,
            ConversationSessionAuthorizationService conversationSessionAuthorizationService,
            @Qualifier(AgentExecutorNames.TASK_EXECUTOR) Executor taskExecutor) {
        this.executionLedgerWriteRepository = executionLedgerWriteRepository;
        this.sessionTitleGenerator = sessionTitleGenerator;
        this.sessionTitleProperties = sessionTitleProperties;
        this.agentSessionEventBus = agentSessionEventBus;
        this.sessionProjectionService = sessionProjectionService;
        this.conversationSessionAuthorizationService = conversationSessionAuthorizationService;
        this.taskExecutor = taskExecutor;
    }

    /**
     * 首轮 run 落库成功后调用。方法本身不做模型调用，只负责资格检查和异步提交。
     */
    public void maybeSchedule(String sessionId,
                              String requestId,
                              String query,
                              String triggerSource) {
        if (!sessionTitleProperties.isEnabled()
                || StringUtils.isAnyBlank(sessionId, requestId)) {
            return;
        }
        DialogueSession session = executionLedgerWriteRepository.querySessionBySessionId(sessionId);
        if (!eligible(session, requestId, query, triggerSource)) {
            return;
        }
        String inFlightKey = inFlightKey(sessionId, requestId);
        if (!IN_FLIGHT.add(inFlightKey)) {
            return;
        }
        try {
            taskExecutor.execute(() -> generateAndPersist(inFlightKey, sessionId, requestId, query, triggerSource));
        } catch (RuntimeException e) {
            IN_FLIGHT.remove(inFlightKey);
            log.warn("session title schedule failed: sessionId={} requestId={}", sessionId, requestId, e);
        }
    }

    private void generateAndPersist(String inFlightKey,
                                    String sessionId,
                                    String requestId,
                                    String query,
                                    String triggerSource) {
        try {
            // 二次检查：排队期间用户可能已改名、撤销首轮或又发了一轮。
            DialogueSession session = executionLedgerWriteRepository.querySessionBySessionId(sessionId);
            if (!eligible(session, requestId, query, triggerSource)) {
                return;
            }
            Optional<String> generated = sessionTitleGenerator.generate(
                    query,
                    session.getModel(),
                    sessionTitleProperties.getModel(),
                    sessionTitleProperties.getMaxInputChars(),
                    sessionTitleProperties.getMaxTitleChars(),
                    sessionTitleProperties.getTimeoutMs());
            if (generated.isEmpty()) {
                return;
            }
            int updated = executionLedgerWriteRepository.updateSessionGeneratedTitle(
                    sessionId, requestId, generated.get(), LocalDateTime.now());
            if (updated != 1) {
                return;
            }
            publishTitleUpdated(sessionId, generated.get());
        } catch (RuntimeException e) {
            log.warn("session title generation failed: sessionId={} requestId={}", sessionId, requestId, e);
        } finally {
            IN_FLIGHT.remove(inFlightKey);
        }
    }

    private static String inFlightKey(String sessionId, String requestId) {
        return sessionId + ":" + requestId;
    }

    private boolean eligible(DialogueSession session,
                             String requestId,
                             String query,
                             String triggerSource) {
        if (session == null) {
            return false;
        }
        SessionKind kind = SessionKind.fromCode(session.getSessionKind());
        if (kind != SessionKind.CONVERSATION && kind != SessionKind.SUBAGENT) {
            return false;
        }
        if (StringUtils.equals(StringUtils.trimToEmpty(triggerSource),
                ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK)) {
            return false;
        }
        // 只在首轮：createRun 之后 runCount 应为 1。
        if (defaultCount(session.getRunCount()) != 1) {
            return false;
        }
        if (!Objects.equals(session.getLatestRequestId(), requestId)) {
            return false;
        }
        // delegated / generated / custom 都不再自动生成；子会话有任务短描述时同样短路。
        if (!SessionTitleSource.fromCode(session.getTitleSource()).isAutoWritable()) {
            return false;
        }
        return StringUtils.trimToEmpty(query).length()
                >= Math.max(1, sessionTitleProperties.getMinInputChars());
    }

    private void publishTitleUpdated(String sessionId, String title) {
        publishTitleChanged(sessionId, title, SessionTitleSource.GENERATED);
    }

    /**
     * 用户手动重命名：校验访问权限后写入 {@code custom}，之后自动标题永久短路。
     */
    public RenameResult rename(String userId, String sessionId, String title) {
        String normalized = StringUtils.trimToEmpty(title);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("标题不能为空");
        }
        if (normalized.length() > MAX_CUSTOM_TITLE_CHARS) {
            throw new IllegalArgumentException("标题不能超过 " + MAX_CUSTOM_TITLE_CHARS + " 个字符");
        }
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        int updated = executionLedgerWriteRepository.updateSessionCustomTitle(sessionId, normalized);
        if (updated != 1) {
            throw new IllegalStateException("会话不存在或已删除");
        }
        publishTitleChanged(sessionId, normalized, SessionTitleSource.CUSTOM);
        return new RenameResult(sessionId, normalized, SessionTitleSource.CUSTOM.code());
    }

    private void publishTitleChanged(String sessionId, String title, SessionTitleSource source) {
        AgentSessionStreamFrame frame = AgentSessionStreamFrame.builder()
                .eventType("session.title.updated")
                .packageType("session_title")
                .resultMap(Map.of(
                        "title", title,
                        "titleSource", source.code()))
                .build();
        // 行观察流在 run 结束后已关闭事件总线订阅；标题晚到时必须直接推给在线投影。
        sessionProjectionService.publishSessionTitleNotice(sessionId, title, source.code());
        agentSessionEventBus.publish(sessionId, frame);
    }

    private int defaultCount(Integer value) {
        return value == null ? 0 : value;
    }

    public record RenameResult(String sessionId, String title, String titleSource) {
    }
}
