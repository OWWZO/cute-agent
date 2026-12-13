package org.wwz.ai.domain.agent.runtime.llm;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.util.DiagnosticLogWindow;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * LLM 请求观测：日志 + 轻量落库元数据（systemFingerprint / est tokens / cache）。
 * 不再落库 prompt_payload_json / tool_names / role_seq / obs_log_json。
 */
@Slf4j
public final class LlmPromptObservability {

    private static final TokenCounter TOKEN_COUNTER = new TokenCounter();
    /**
     * 只保留最近活跃的会话快照，避免长驻进程里 sessionId 无界增长。
     * 缓存丢失只会让下一次 cache 对比按 firstSeen 处理，不影响业务。
     */
    private static final Cache<String, PromptSnapshot> LAST_BY_SESSION = CacheBuilder.newBuilder()
            .maximumSize(1_024)
            .expireAfterAccess(6, TimeUnit.HOURS)
            .build();
    private static final ThreadLocal<ObservationBundle> LAST_BUNDLE = new ThreadLocal<>();
    private static final DiagnosticLogWindow PROMPT_CACHE_WARNINGS =
            new DiagnosticLogWindow(2_048, 10, TimeUnit.MINUTES);
    private static final String CACHE_HEALTH_SNAPSHOT_PREFIX = "prompt-cache-health:";
    private static final String CACHE_STATUS_EXCLUDED = "EXCLUDED";

    private LlmPromptObservability() {
    }

    public static ObservationBundle logRequest(AgentContext context,
                                               String model,
                                               String callKind,
                                               Message systemMessage,
                                               List<Message> messages,
                                               ToolCollection tools) {
        return logRequest(context, model, callKind, PromptShape.functionCall(systemMessage, messages, tools));
    }

    public static ObservationBundle logRequest(AgentContext context,
                                               String model,
                                               String callKind,
                                               PromptShape shape) {
        TokenCounter.PromptEstimate estimate = TOKEN_COUNTER.estimatePrompt(shape);
        String requestId = context == null ? "-" : StringUtils.defaultString(context.getRequestId(), "-");
        String sessionId = context == null ? "-" : StringUtils.defaultString(context.getSessionId(), "-");
        String roleSeq = TOKEN_COUNTER.summarizeRoles(shape == null ? null : shape.getMessages());
        List<ContextUsageBreakdownItem> breakdown = ContextUsageEstimator.breakdown(shape, TOKEN_COUNTER);

        String reqLine = "[LLM-REQ] kind=" + callKind + " model=" + model + " session=" + sessionId + " " + estimate.toLogLine();
        String roleLine = "[LLM-REQ] roleSeq=[" + roleSeq + "] messageCount=" + estimate.getMessageCount();
        log.info("{} {}", requestId, reqLine);
        log.info("{} {}", requestId, roleLine);

        // 推送上下文分段给前端 ContextRing（非阻塞；打印机缺失则跳过）
        publishContextUsage(context, model, estimate, breakdown);

        PromptSnapshot curr = new PromptSnapshot(
                estimate.getSystemFingerprint(),
                String.join(",", estimate.getToolNames() == null ? List.of() : estimate.getToolNames()),
                estimate.getToolSchemaFingerprint(),
                estimate.getMessageCount()
        );

        String cacheStatus = "UNKNOWN";
        String cacheRiskFlags = null;
        boolean cacheWarmup = false;
        String cacheLine;
        if (!isPrimaryPromptCacheCall(callKind)) {
            cacheStatus = CACHE_STATUS_EXCLUDED;
            cacheLine = "[PROMPT-CACHE-SKIP] non-primary callKind=" + callKind
                    + " systemFp=" + curr.systemFingerprint();
            log.info("{} {}", requestId, cacheLine);
        } else if (!hasStableCachePrefix(estimate)) {
            cacheStatus = CACHE_STATUS_EXCLUDED;
            cacheLine = "[PROMPT-CACHE-SKIP] no stable prefix systemChars="
                    + estimate.getSystemChars() + " toolCount=" + estimate.getToolCount();
            log.info("{} {}", requestId, cacheLine);
        } else if (!"-".equals(sessionId)) {
            String snapshotKey = CACHE_HEALTH_SNAPSHOT_PREFIX + sessionId;
            PromptSnapshot prev = LAST_BY_SESSION.getIfPresent(snapshotKey);
            boolean systemChanged = prev != null
                    && !Objects.equals(prev.systemFingerprint(), curr.systemFingerprint());
            boolean toolsChanged = prev != null
                    && !Objects.equals(prev.toolSchemaFingerprint(), curr.toolSchemaFingerprint());
            boolean messagesShrunk = prev != null && curr.messageCount() + 1 < prev.messageCount();
            if (systemChanged || toolsChanged || messagesShrunk) {
                cacheStatus = "RISK";
                List<String> flags = new ArrayList<>();
                if (systemChanged) {
                    flags.add("systemChanged");
                }
                if (toolsChanged) {
                    flags.add("toolsChanged");
                }
                if (messagesShrunk) {
                    flags.add("messagesShrunk");
                }
                cacheRiskFlags = String.join(",", flags);
                cacheLine = "[PROMPT-CACHE-RISK] primaryKind=" + ExecutionLedgerConstants.CALL_KIND_ASK_TOOL
                        + " session=" + sessionId
                        + " systemChanged=" + systemChanged
                        + " toolsChanged=" + toolsChanged
                        + " messagesShrunk=" + messagesShrunk
                        + " prev(systemFp=" + prev.systemFingerprint()
                        + ",tools=" + prev.toolNamesKey()
                        + ",msgN=" + prev.messageCount()
                        + ") curr(systemFp=" + curr.systemFingerprint()
                        + ",tools=" + curr.toolNamesKey()
                        + ",msgN=" + curr.messageCount() + ")";
                int occurrences = PROMPT_CACHE_WARNINGS.hit(
                        "risk|" + sessionId + "|" + cacheRiskFlags + "|" + curr.toolSchemaFingerprint());
                if (occurrences == 1) {
                    log.warn("{} {}", requestId, cacheLine);
                } else {
                    log.debug("{} [PROMPT-CACHE-RISK] repeated count={} session={} flags={}",
                            requestId, occurrences, sessionId, cacheRiskFlags);
                }
            } else {
                cacheStatus = "OK";
                cacheWarmup = prev == null;
                cacheLine = cacheWarmup
                        ? "[PROMPT-CACHE-WARMUP] primaryKind=" + ExecutionLedgerConstants.CALL_KIND_ASK_TOOL
                        + " session=" + sessionId + " firstSeen=true systemFp=" + curr.systemFingerprint()
                        : "[PROMPT-CACHE-OK] primaryKind=" + ExecutionLedgerConstants.CALL_KIND_ASK_TOOL
                        + " session=" + sessionId
                        + " systemFp=" + curr.systemFingerprint()
                        + " tools=" + curr.toolNamesKey()
                        + " msgN=" + curr.messageCount();
                log.info("{} {}", requestId, cacheLine);
            }
        } else {
            cacheWarmup = true;
            cacheLine = "[PROMPT-CACHE-WARMUP] session=" + sessionId
                    + " firstSeen=true systemFp=" + curr.systemFingerprint();
            cacheStatus = "OK";
            log.info("{} {}", requestId, cacheLine);
        }
        if (isPrimaryPromptCacheCall(callKind)) {
            if ("-".equals(sessionId)) {
                LAST_BY_SESSION.invalidate(CACHE_HEALTH_SNAPSHOT_PREFIX + "-");
            } else {
                LAST_BY_SESSION.put(CACHE_HEALTH_SNAPSHOT_PREFIX + sessionId, curr);
            }
        }

        List<String> lines = new ArrayList<>();
        lines.add(reqLine);
        lines.add(roleLine);
        lines.add(cacheLine);

        ObservationBundle bundle = ObservationBundle.builder()
                .estimate(estimate)
                .systemFingerprint(estimate.getSystemFingerprint())
                .cacheStatus(cacheStatus)
                .cacheRiskFlags(CACHE_STATUS_EXCLUDED.equals(cacheStatus) ? null : cacheRiskFlags)
                .cacheWarmup(cacheWarmup)
                .breakdown(breakdown)
                .obsLines(lines)
                .build();
        LAST_BUNDLE.set(bundle);
        return bundle;
    }

    public static void logResponse(AgentContext context,
                                   String model,
                                   String callKind,
                                   Integer promptTokens,
                                   Integer completionTokens,
                                   Integer totalTokens,
                                   Integer cachedPromptTokens,
                                   long durationMs) {
        logResponse(context, model, callKind, LlmUsageSnapshot.builder()
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .totalTokens(totalTokens)
                .cachedPromptTokens(cachedPromptTokens)
                .build(), durationMs);
    }

    public static void logResponse(AgentContext context,
                                   String model,
                                   String callKind,
                                   LlmUsageSnapshot usage,
                                   long durationMs) {
        LlmUsageSnapshot snapshot = usage == null ? LlmUsageSnapshot.empty() : usage;
        ObservationBundle bundle = LAST_BUNDLE.get();
        TokenCounter.PromptEstimate estimate = bundle == null ? null : bundle.getEstimate();
        String requestId = context == null ? "-" : StringUtils.defaultString(context.getRequestId(), "-");
        int est = estimate == null ? -1 : estimate.getEstimatedTotalTokens();
        String sessionId = context == null ? "-" : StringUtils.defaultString(context.getSessionId(), "-");
        Integer promptTokens = snapshot.getPromptTokens();
        Integer completionTokens = snapshot.getCompletionTokens();
        Integer totalTokens = snapshot.getTotalTokens();
        Integer cachedPromptTokens = snapshot.getCachedPromptTokens();
        Integer uncached = null;
        if (promptTokens != null && cachedPromptTokens != null) {
            uncached = Math.max(0, promptTokens - cachedPromptTokens);
        }
        double cacheHitRatio = -1;
        if (promptTokens != null && promptTokens > 0 && cachedPromptTokens != null) {
            cacheHitRatio = cachedPromptTokens * 1.0 / promptTokens;
        }
        String respLine = "[LLM-RESP] kind=" + callKind
                + " model=" + model
                + " durationMs=" + durationMs
                + " usage(prompt=" + promptTokens
                + ",completion=" + completionTokens
                + ",total=" + totalTokens
                + ",cachedPrompt=" + cachedPromptTokens
                + ",cacheWritePrompt=" + snapshot.getCacheWritePromptTokens()
                + ",uncachedPrompt=" + uncached
                + ",promptText=" + snapshot.getPromptTextTokens()
                + ",promptAudio=" + snapshot.getPromptAudioTokens()
                + ",promptImage=" + snapshot.getPromptImageTokens()
                + ",completionText=" + snapshot.getCompletionTextTokens()
                + ",completionAudio=" + snapshot.getCompletionAudioTokens()
                + ",reasoning=" + snapshot.getReasoningTokens()
                + ",cacheHitRatio=" + (cacheHitRatio < 0 ? "n/a" : String.format("%.2f", cacheHitRatio))
                + ") estPromptTotal~" + est
                + " estDelta=" + ((promptTokens == null || est < 0) ? "n/a" : (promptTokens - est));
        log.info("{} {}", requestId, respLine);

        String missLine = null;
        String cacheStatus = bundle == null ? "UNKNOWN" : bundle.getCacheStatus();
        String cacheRiskFlags = bundle == null ? null : bundle.getCacheRiskFlags();
        boolean cacheExcluded = CACHE_STATUS_EXCLUDED.equals(cacheStatus);
        if (!cacheExcluded
                && cachedPromptTokens != null && cachedPromptTokens == 0
                && promptTokens != null && promptTokens > 500) {
            if (isPrimaryPromptCacheCall(callKind)) {
                if (bundle != null && bundle.isCacheWarmup()) {
                    missLine = "[PROMPT-CACHE-WARMUP] cachedPrompt=0 promptTokens=" + promptTokens;
                    log.debug("{} {}", requestId, missLine);
                } else {
                    missLine = "[PROMPT-CACHE-MISS?] cachedPrompt=0 promptTokens=" + promptTokens;
                    if ("-".equals(sessionId)) {
                        log.warn("{} {}", requestId, missLine);
                    } else {
                        int occurrences = PROMPT_CACHE_WARNINGS.hit("miss|" + sessionId);
                        if (occurrences == 1) {
                            log.warn("{} {}", requestId, missLine);
                        } else {
                            log.debug("{} [PROMPT-CACHE-MISS?] repeated count={} session={} promptTokens={}",
                                    requestId, occurrences, sessionId, promptTokens);
                        }
                    }
                    if (!"RISK".equals(cacheStatus)) {
                        cacheStatus = "MISS";
                    } else if (cacheRiskFlags == null || !cacheRiskFlags.contains("cachedZero")) {
                        cacheRiskFlags = cacheRiskFlags == null ? "cachedZero" : cacheRiskFlags + ",cachedZero";
                    }
                }
            } else {
                cacheStatus = CACHE_STATUS_EXCLUDED;
                cacheRiskFlags = null;
            }
        }
        if (bundle != null) {
            List<String> lines = new ArrayList<>(bundle.getObsLines() == null ? List.of() : bundle.getObsLines());
            lines.add(respLine);
            if (missLine != null) {
                lines.add(missLine);
            }
            bundle.setCacheStatus(cacheStatus);
            bundle.setCacheRiskFlags(cacheRiskFlags);
            bundle.setUsage(snapshot);
            bundle.setObsLines(lines);
        }
        // 上游真实用量校准 ContextRing：窗口占用 = prompt + completion
        if (promptTokens != null && promptTokens > 0) {
            TokenCounter.PromptEstimate measuredEst = bundle == null ? null : bundle.getEstimate();
            ContextUsagePayload measured = ContextUsagePayload.fromEstimate(
                    measuredEst,
                    resolveMaxTokens(context, model),
                    bundle == null ? List.of() : bundle.getBreakdown());
            measured.setPromptTokens(promptTokens);
            measured.setCompletionTokens(completionTokens);
            measured.setUsed(ContextUsagePayload.measuredUsed(promptTokens, completionTokens));
            // Hermes 同样区分当前窗口的实测总量与分类估算合计；分段无法由 provider 反推。
            measured.setSource("measured");
            measured.setMethod("measured");
            emitContextUsage(context, measured);
        }
        // keep bundle for finishLlmInvocation to read via current()
    }

    /** 只有主 ReAct askTool 调用参与 prompt cache 健康判断。 */
    private static boolean isPrimaryPromptCacheCall(String callKind) {
        return ExecutionLedgerConstants.CALL_KIND_ASK_TOOL.equals(callKind);
    }

    /**
     * 没有 system 或工具 schema 的请求没有稳定可复用前缀，不能拿 cachedPrompt=0 判定缓存退化。
     * 这类调用仍记录 usage，但不参与 PROMPT-CACHE-RISK/MISS 健康判断。
     */
    private static boolean hasStableCachePrefix(TokenCounter.PromptEstimate estimate) {
        return estimate != null && (estimate.getSystemChars() > 0 || estimate.getToolCount() > 0);
    }

    private static void publishContextUsage(AgentContext context,
                                            String model,
                                            TokenCounter.PromptEstimate estimate,
                                            List<ContextUsageBreakdownItem> breakdown) {
        try {
            ContextUsagePayload payload = ContextUsagePayload.fromEstimate(
                    estimate, resolveMaxTokens(context, model), breakdown);
            emitContextUsage(context, payload);
        } catch (Exception e) {
            log.debug("publish context usage skipped: {}", e.getMessage());
        }
    }

    private static void emitContextUsage(AgentContext context, ContextUsagePayload payload) {
        if (context == null || context.getPrinter() == null || payload == null) {
            return;
        }
        try {
            // 这是状态快照，不是终态消息；Hermes 的 usage 更新同样不结束当前执行流。
            context.getPrinter().send(null, "context_usage", payload, null, false);
        } catch (Exception e) {
            log.debug("emit context_usage failed: {}", e.getMessage());
        }
    }

    private static int resolveMaxTokens(AgentContext context, String model) {
        try {
            if (context != null && context.getRuntimeDependencies() != null) {
                LLMSettings settings = context.getRuntimeDependencies().resolveLlmSettings(
                        StringUtils.defaultIfBlank(context.getModel(), model));
                if (settings != null && settings.getMaxInputTokens() > 0) {
                    return settings.getMaxInputTokens();
                }
            }
        } catch (Exception ignored) {
            // fall through
        }
        return 100_000;
    }

    public static ObservationBundle current() {
        return LAST_BUNDLE.get();
    }

    public static void restore(ObservationBundle bundle) {
        if (bundle == null) {
            return;
        }
        LAST_BUNDLE.set(bundle);
    }

    public static void clear() {
        LAST_BUNDLE.remove();
    }

    static String cacheStatusForLedger(ObservationBundle bundle) {
        return CACHE_STATUS_EXCLUDED.equals(bundle == null ? null : bundle.getCacheStatus())
                ? "OK"
                : bundle == null ? null : bundle.getCacheStatus();
    }

    static String cacheRiskFlagsForLedger(ObservationBundle bundle) {
        return CACHE_STATUS_EXCLUDED.equals(bundle == null ? null : bundle.getCacheStatus())
                ? null
                : bundle == null ? null : bundle.getCacheRiskFlags();
    }

    private record PromptSnapshot(String systemFingerprint, String toolNamesKey, String toolSchemaFingerprint,
                                 int messageCount) {
    }

    @Data
    @Builder
    public static class ObservationBundle {
        private TokenCounter.PromptEstimate estimate;
        private String systemFingerprint;
        private String cacheStatus;
        private String cacheRiskFlags;
        private boolean cacheWarmup;
        private LlmUsageSnapshot usage;
        private List<ContextUsageBreakdownItem> breakdown;
        private List<String> obsLines;
    }
}
