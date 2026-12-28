package org.wwz.ai.application.agent.conversation;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.memory.SessionContextCompactionService;
import org.wwz.ai.domain.agent.memory.WorkingMemoryScopes;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsageBreakdownItem;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsageEstimator;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 用户手动压缩上下文：同步等待引擎完成（上限 {@link #WAIT_TIMEOUT_SECONDS} 秒）。
 *
 * <p>门禁与占位都在 {@link ActiveAgentRunRegistry}：有活跃 run（含子 Agent）
 * 或已有压缩在跑直接抛并发异常由接口层回 409；占位期间新 run 的 begin()
 * 同样被拒（ingress 按既有链路转排队），压缩与发送不会撞车，双击第二次也 409。
 * 占位不伪装成 ActiveRun，/stop 与 guidance inject 不会误伤同步压缩。</p>
 *
 * <p>超时只放弃等待、不释放占位：引擎仍在后台收尾并落库，占位由执行线程
 * 在 finally 释放，避免超时返回后新消息读到压缩中途的投影。</p>
 */
@Slf4j
@Service
public class SessionContextManualCompactionApplicationService {

    static final long WAIT_TIMEOUT_SECONDS = 120L;

    /** breakdown 里对话段的 source 名，与 ContextUsageEstimator 一致。 */
    private static final String BREAKDOWN_MESSAGES = "messages";
    private static final String BREAKDOWN_META_USER_CONTEXT = "meta_user_context";

    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;
    private final ActiveAgentRunRegistry activeAgentRunRegistry;
    private final SessionContextCompactionService compactionService;
    private final SessionProjectionService sessionProjectionService;

    public SessionContextManualCompactionApplicationService(
            ConversationSessionAuthorizationService conversationSessionAuthorizationService,
            ActiveAgentRunRegistry activeAgentRunRegistry,
            SessionContextCompactionService compactionService,
            SessionProjectionService sessionProjectionService) {
        this.conversationSessionAuthorizationService = conversationSessionAuthorizationService;
        this.activeAgentRunRegistry = activeAgentRunRegistry;
        this.compactionService = compactionService;
        this.sessionProjectionService = sessionProjectionService;
    }

    public record ManualCompactionResult(
            String sessionId,
            boolean compacted,
            String strategy,
            int beforeTokens,
            int afterTokens,
            String reason,
            ConversationSessionState.ContextUsage contextUsage) {
    }

    /**
     * @throws AgentConcurrentRunException 会话正在运行或正在压缩（接口层回 409）
     */
    public ManualCompactionResult compact(String userId, String sessionId) {
        conversationSessionAuthorizationService.ensureInteractiveSessionAccessible(userId, sessionId);
        String requestId = "manual-compact-" + UUID.randomUUID();
        if (!activeAgentRunRegistry.tryBeginCompaction(sessionId, requestId)) {
            throw new AgentConcurrentRunException(
                    "会话正在运行或正在压缩，请稍后再试", requestId, sessionId);
        }
        // 上一份占用在压缩前取：固定段（system/tools）沿用，对话段换新估算。
        ConversationSessionState.ContextUsage previous =
                sessionProjectionService.currentContextUsage(sessionId);
        CompletableFuture<SessionContextCompactionService.ManualCompactionOutcome> future =
                CompletableFuture.supplyAsync(() -> {
                    try {
                        return compactionService.compactNow(
                                sessionId, WorkingMemoryScopes.MAIN, requestId);
                    } finally {
                        activeAgentRunRegistry.endCompaction(sessionId, requestId);
                    }
                }, runnable -> Thread.ofVirtual().name("manual-compact").start(runnable));
        SessionContextCompactionService.ManualCompactionOutcome outcome;
        try {
            outcome = future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log.warn("manual compact wait timeout sessionId={} requestId={}", sessionId, requestId);
            return new ManualCompactionResult(sessionId, false, null, 0, 0, "timeout", previous);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ManualCompactionResult(sessionId, false, null, 0, 0, "interrupted", previous);
        } catch (ExecutionException e) {
            log.warn("manual compact failed sessionId={} requestId={}", sessionId, requestId, e.getCause());
            return new ManualCompactionResult(sessionId, false, null, 0, 0,
                    "compaction-failed: " + e.getCause(), previous);
        }
        ConversationSessionState.ContextUsage usage = outcome.compacted()
                ? refreshedUsage(previous, outcome.afterTokens())
                : previous;
        if (outcome.compacted() && usage != null) {
            sessionProjectionService.publishContextUsage(sessionId, usage);
        }
        return new ManualCompactionResult(
                sessionId,
                outcome.compacted(),
                outcome.strategy(),
                outcome.beforeTokens(),
                outcome.afterTokens(),
                outcome.reason(),
                usage);
    }

    /**
     * 重算占用：固定段沿用上一份 breakdown 的非对话项与 sys/tools，
     * 对话段换压缩后消息链估算，source=estimate。
     * 取不到上一份占用时固定段按 0、max 未知，只报对话段估算，
     * 下一轮 run 的实测占用会把固定段补回来。
     */
    static ConversationSessionState.ContextUsage refreshedUsage(
            ConversationSessionState.ContextUsage previous, int afterHistoryTokens) {
        int history = Math.max(0, afterHistoryTokens);
        int sys = previous == null || previous.getSys() == null ? 0 : Math.max(0, previous.getSys());
        int tools = previous == null || previous.getTools() == null ? 0 : Math.max(0, previous.getTools());
        List<ContextUsageBreakdownItem> breakdown = new ArrayList<>();
        if (previous != null && previous.getBreakdown() != null) {
            for (ContextUsageBreakdownItem item : previous.getBreakdown()) {
                if (item != null
                        && !BREAKDOWN_MESSAGES.equals(item.getSource())
                        && !BREAKDOWN_META_USER_CONTEXT.equals(item.getSource())) {
                    breakdown.add(item);
                }
            }
        }
        breakdown.add(ContextUsageBreakdownItem.builder()
                .source(BREAKDOWN_MESSAGES)
                .chars(0)
                .tokens(history)
                .tokenMethod(ContextUsageEstimator.TOKEN_METHOD)
                .confidence("medium")
                .tokenizer(ContextUsageEstimator.TOKENIZER)
                .build());
        return ConversationSessionState.ContextUsage.builder()
                .max(previous == null ? null : previous.getMax())
                .used(sys + tools + history)
                .sys(sys)
                .tools(tools)
                .history(history)
                .source("estimate")
                .breakdown(List.copyOf(breakdown))
                .method(previous == null ? null : previous.getMethod())
                .confidence("medium")
                .tokenizer(ContextUsageEstimator.TOKENIZER)
                .build();
    }
}
