package org.wwz.ai.infrastructure.cute.service.impl;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.memory.CompactionBudget;
import org.wwz.ai.domain.agent.memory.CompactionPrompt;
import org.wwz.ai.domain.agent.memory.SessionContextCompactionService;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.memory.ContextCompactor;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.SessionKind;
import org.wwz.ai.domain.agent.memory.ltm.LtmManager;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwnerResolver;
import org.wwz.ai.domain.agent.memory.ltm.MemoryFlushPolicy;
import org.wwz.ai.domain.agent.memory.ltm.LtmServices;
import org.wwz.ai.domain.agent.memory.ltm.MemoryFlushService;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolChoice;
import org.wwz.ai.domain.agent.runtime.llm.ContextTokenTracker;
import org.wwz.ai.domain.agent.runtime.llm.LLM;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.PromptShape;
import org.wwz.ai.domain.agent.runtime.llm.TokenCounter;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.printer.LogPrinter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;

/**
 * 上下文链压缩流水线：
 * <pre>
 *   microcompact → (若仍超阈)
 *     session-memory compact（已有 notes + recent tail）
 *     → full LLM compact
 *     → drop-oldest 兜底
 * </pre>
 * 只写 agent_compactions 检查点（摘要 + 被替代范围）；正文不复制，ledger 不变。
 */
@Slf4j
@Service
public class SessionContextCompactionServiceImpl implements SessionContextCompactionService {

    public static final String STRATEGY_FULL_LLM = "full-llm";
    public static final String STRATEGY_LOCAL_FALLBACK = "local-fallback";
    public static final String STRATEGY_ABORT_UNCHANGED = "abort-unchanged";
    public static final String STRATEGY_DROP_OLDEST = "drop-oldest";

    private static final String COMPACT_REQUEST_PREFIX = "compact-";
    private static final ThreadLocal<LtmFlushParity> FLUSH_PARITY = new ThreadLocal<>();
    private static final ThreadLocal<PromptShape> PROMPT_SHAPE = new ThreadLocal<>();
    private static final ThreadLocal<ContextTokenTracker.Snapshot> TOKEN_SNAPSHOT = new ThreadLocal<>();

    private final ObjectProvider<CuteRuntimeDependencies> runtimeDependenciesProvider;
    private final SessionContextChainService sessionContextChainService;
    private final IExecutionLedgerReadRepository executionLedgerReadRepository;
    private final ContextCompactor compactor = new ContextCompactor();
    private final ConcurrentHashMap<String, AtomicInteger> consecutiveFailures = new ConcurrentHashMap<>();

    /**
     * 压缩配置唯一来源。由 app 侧 {@code CompactionProperties} 绑定
     * {@code autobots.autoagent.compaction.*} 后构建注入；本类不再持有摊开的配置字段，
     * 消除「字段 vs CompactionBudget」两份配置的漂移面。
     */
    private final CompactionBudget budget;

    @Autowired
    public SessionContextCompactionServiceImpl(
            ObjectProvider<CuteRuntimeDependencies> runtimeDependenciesProvider,
            SessionContextChainService sessionContextChainService,
            CompactionBudget budget,
            IExecutionLedgerReadRepository executionLedgerReadRepository) {
        this.runtimeDependenciesProvider = runtimeDependenciesProvider;
        this.sessionContextChainService = sessionContextChainService;
        this.budget = budget;
        this.executionLedgerReadRepository = executionLedgerReadRepository;
    }

    private CuteRuntimeDependencies runtimeDependencies() {
        return runtimeDependenciesProvider.getObject();
    }


    @Override
    public List<Message> applyIfNeeded(String sessionId, String requestId, List<Message> messages) {
        return compact(sessionId, requestId, messages, false).messages();
    }

    /**
     * 手动压缩：消息链由 context chain 加载，强制走同一条流水线，只绕过阈值。
     * 防递归不靠 requestId 子串：compact / LTM fork 的 AgentContext 带显式
     * compactionSuppressed 标记，BaseAgent 在 mid-run 入口直接跳过。
     */
    @Override
    public ManualCompactionOutcome compactNow(String sessionId, String requestId) {
        if (sessionContextChainService == null) {
            return new ManualCompactionOutcome(false, null, 0, 0, "context-chain-unavailable");
        }
        List<Message> messages = sessionContextChainService.loadReadyMessages(sessionId, requestId);
        return compact(sessionId, requestId, messages, true).outcome();
    }

    private record CompactResult(List<Message> messages, ManualCompactionOutcome outcome) {
    }

    private CompactResult compact(String sessionId, String requestId,
                                  List<Message> messages, boolean force) {
        if (messages == null || messages.isEmpty()) {
            return new CompactResult(messages == null ? List.of() : messages,
                    new ManualCompactionOutcome(false, null, 0, 0, "nothing-to-compact"));
        }
        CompactionBudget budget = resolveBudget();
        int beforeMessageTokens = compactor.estimateTokens(messages);
        if (!budget.isEnabled()) {
            return new CompactResult(messages, new ManualCompactionOutcome(
                    false, null, beforeMessageTokens, beforeMessageTokens, "compaction-disabled"));
        }
        LtmFlushParity parity = FLUSH_PARITY.get();
        String systemPrompt = parity == null ? null : parity.parentSystemPrompt();
        ToolCollection tools = parity == null ? null : parity.parentTools();
        ContextTokenTracker.ContextTokenEstimate initialEstimate =
                resolveTokenEstimate(messages, systemPrompt, tools, false);
        int extraFixedTokens = initialEstimate.getSystemTokens() + initialEstimate.getToolTokens();

        // 永久失败必须回到入口快照，忽略后续 micro/LTM/reminder 改写。
        List<Message> originalSnapshot = copyMessagesAllowingNulls(messages);
        int originalTokens = initialEstimate.getEstimatedTokens();
        List<Message> current = messages;

        if (budget.isMicroEnabled()) {
            List<Message> microed = compactor.microcompact(current, budget);
            if (microed != current && !microed.equals(current)) {
                int afterMicro = compactor.estimateRequestTokens(systemPrompt, microed, tools);
                log.info("microcompact sessionId={} before={} after={} msgs={}",
                        sessionId, originalTokens, afterMicro, microed.size());
                current = microed;
            }
        }

        boolean mutatedByMicro = current != messages && !current.equals(messages);
        ContextTokenTracker.ContextTokenEstimate decisionEstimate =
                resolveTokenEstimate(current, systemPrompt, tools, mutatedByMicro);
        // 手动触发只绕过这一道阈值门；消息链已不大于 tail 保留下限时
        // 摘要只会越压越大，收口为无操作，不白调一次摘要模型。
        boolean nothingToSummarize = force
                && compactor.estimateTokens(current) <= budget.getKeepMinTokens();
        if (nothingToSummarize
                || (!force && !compactor.shouldCompact(decisionEstimate.getEstimatedTokens(), budget))) {
            log.info("context-token skip compact sessionId={} force={} {} threshold={}",
                    sessionId, force, decisionEstimate.toLogLine(), budget.threshold());
            maybePersistIfChanged(sessionId, requestId, messages, current, "micro-only", budget, null);

            int afterMessageTokens = compactor.estimateTokens(current);
            return new CompactResult(current, new ManualCompactionOutcome(
                    mutatedByMicro,
                    mutatedByMicro ? "micro-only" : null,
                    beforeMessageTokens,
                    afterMessageTokens,
                    mutatedByMicro ? (force ? "manual" : "threshold") : "nothing-to-compact"));
        }

        // 子会话只压缩自己的 context_chain，不向共享长期记忆 flush 或调用 provider hook。
        // 判据用 session_kind 而不是 memory_scope：scope 是存储细节（子会话已统一为 main），
        // 会话类型才是业务事实。
        if (!isSubAgentSession(sessionId)) {
            current = applyLtmPreCompactHooks(sessionId, requestId, current);
        }

        int beforeAuto = compactor.estimateRequestTokens(systemPrompt, current, tools);
        log.info("{}-compact triggered sessionId={} requestId={} {} threshold={} extraFixed={}",
                force ? "manual" : "auto", sessionId, requestId, decisionEstimate.toLogLine(), budget.threshold(), extraFixedTokens);

        List<Message> compacted = null;
        String strategy = null;
        String error = null;

        if (budget.isSessionMemoryEnabled()) {
            String notes = compactor.extractSessionNotes(current);
            List<Message> sm = compactor.trySessionMemoryCompact(current, notes, budget);
            if (sm != null) {
                compacted = sm;
                strategy = "session-memory";
                clearFailures(sessionId);
                log.info("session-memory compact sessionId={} before={} after={} msgs={}",
                        sessionId, beforeAuto, compactor.estimateRequestTokens(systemPrompt, sm, tools), sm.size());
            }
        }

        if (compacted == null && budget.isLlmEnabled() && !isCircuitOpen(sessionId, budget)) {
            try {
                List<Message> full = fullCompact(sessionId, requestId, current, budget);
                compacted = full;
                strategy = STRATEGY_FULL_LLM;
                clearFailures(sessionId);
            } catch (Exception e) {
                log.warn("full compact failed sessionId={} requestId={}: {}",
                        sessionId, requestId, e.getMessage());
                String failure = classifyFailure(e);
                error = e.getMessage();
                if ("permanent".equals(failure)) {
                    strategy = STRATEGY_ABORT_UNCHANGED;
                    compacted = originalSnapshot;
                } else {
                    recordFailure(sessionId);
                    compacted = localFallback(current, budget);
                    strategy = STRATEGY_LOCAL_FALLBACK;
                }
            }
        }

        if (compacted == null && isCircuitOpen(sessionId, budget)) {
            compacted = localFallback(current, budget);
            strategy = STRATEGY_LOCAL_FALLBACK;
            error = "compaction circuit open";
        }

        // handoff 组装后仍超阈 → 在保留 summary 的前提下 drop-oldest
        if (compacted != null
                && !STRATEGY_ABORT_UNCHANGED.equals(strategy)
                && compactor.estimateRequestTokens(systemPrompt, compacted, tools) >= budget.threshold()) {
            log.warn("compacted still over threshold sessionId={} strategy={} after={} threshold={}",
                    sessionId, strategy,
                    compactor.estimateRequestTokens(systemPrompt, compacted, tools), budget.threshold());
            compacted = compactor.dropOldestToFit(compacted, budget, true, extraFixedTokens);
            strategy = strategy == null ? STRATEGY_DROP_OLDEST : strategy + "+" + STRATEGY_DROP_OLDEST;
        }

        if (compacted == null) {
            compacted = compactor.dropOldestToFit(current, budget, false, extraFixedTokens);
            strategy = STRATEGY_DROP_OLDEST;
            log.info("drop-oldest sessionId={} beforeMsgs={} afterMsgs={} afterTokens={}",
                    sessionId, current.size(), compacted.size(),
                    compactor.estimateRequestTokens(systemPrompt, compacted, tools));
        }

        if (STRATEGY_ABORT_UNCHANGED.equals(strategy)) {
            if (budget.isAuditEnabled() && sessionContextChainService != null) {
                sessionContextChainService.recordCompactionFailure(sessionId, requestId, strategy,
                        compactor.estimateTokens(originalSnapshot), budget.threshold(), error);
            }
            return new CompactResult(originalSnapshot, new ManualCompactionOutcome(
                    false, strategy, beforeMessageTokens, beforeMessageTokens,
                    StringUtils.defaultIfBlank(error, "compaction-aborted")));
        }
        compacted = compacted == null ? current : compacted;
        maybePersistIfChanged(sessionId, requestId, messages, compacted, strategy, budget, error);
        boolean changed = !compacted.equals(messages);
        ManualCompactionOutcome outcome = new ManualCompactionOutcome(
                changed,
                strategy,
                beforeMessageTokens,
                compactor.estimateTokens(compacted),
                changed ? (force ? "manual" : "threshold")
                        : StringUtils.defaultIfBlank(error, "nothing-to-compact"));
        // 压缩后提醒：可用 memory_search / ledger_sql 找回耐久事实与账本细节
        return new CompactResult(MemoryFlushPolicy.prependPostCompactReminder(compacted), outcome);
    }


    /**
     * ① 独立 Memory Flush 小回合（写 curated）
     * ② Provider onPreCompress insight
     * 失败均不阻断后续压缩。
     */
    /**
     * 会话是否为子智能体会话。
     * <p>压缩本身低频，一次账本查询可接受；查不到会话时按「非子会话」处理，
     * 查不到会话时放行。</p>
     */
    private boolean isSubAgentSession(String sessionId) {
        if (StringUtils.isBlank(sessionId) || executionLedgerReadRepository == null) {
            return false;
        }
        DialogueSession session = executionLedgerReadRepository.querySessionEntity(sessionId);
        return session != null
                && SessionKind.SUBAGENT.code().equals(session.getSessionKind());
    }

    private List<Message> applyLtmPreCompactHooks(String sessionId, String requestId, List<Message> current) {
        // 后台任务通知只服务模型上下文：不参与 LTM flush / insight 采集。
        List<Message> context = new ArrayList<>(current == null ? 0 : current.size() + 1);
        List<Message> ltmInput = new ArrayList<>(current == null ? 0 : current.size());
        if (current != null) {
            context.addAll(current);
            for (Message message : current) {
                if (message != null && !Boolean.TRUE.equals(message.getModelOnly())) {
                    ltmInput.add(message);
                }
            }
        }
        try {
            CuteRuntimeDependencies deps = runtimeDependencies();
            if (deps == null) {
                return context;
            }
            LtmFlushParity parity = FLUSH_PARITY.get();
            // ① 独立 flush 小回合；优先运行时绑定
            MemoryFlushService flushService = LtmServices.memoryFlush();
            if (flushService == null) {
                flushService = deps.getOptionalMemoryFlushService();
            }
            if (flushService != null) {
                MemoryFlushService.FlushResult flushResult = flushService.flushBeforeCompact(
                        sessionId,
                        requestId,
                        parity == null ? null : parity.owner(),
                        ltmInput,
                        parity == null ? null : parity.parentSystemPrompt(),
                        parity == null ? null : parity.parentTools());
                if (flushResult.failed()) {
                    // flush 失败不阻断压缩，但要与 skip 区分开，便于重试或打点。
                    log.warn("memory-flush failed before compact sessionId={} error={}",
                            sessionId, flushResult.error());
                } else if (flushResult.written() > 0) {
                    log.info("memory-flush wrote {} curated entries before compact sessionId={}",
                            flushResult.written(), sessionId);
                }
            } else {
                int userTurns = MemoryFlushPolicy.countUserTurns(ltmInput);
                if (MemoryFlushPolicy.shouldFlush(userTurns, deps.resolveLtmFlushMinTurns(), true)) {
                    context = MemoryFlushPolicy.prependFlushNudge(context);
                    ltmInput = MemoryFlushPolicy.prependFlushNudge(ltmInput);
                }
            }
            // ② Provider insight
            LtmManager ltmManager = deps.getOptionalLtmManager();
            if (ltmManager != null) {
                List<Map<String, Object>> payload = new ArrayList<>();
                for (Message message : ltmInput) {
                    if (message == null) {
                        continue;
                    }
                    Map<String, Object> row = new HashMap<>();
                    row.put("role", message.getRole() == null ? null : message.getRole().name());
                    row.put("content", message.getContent());
                    payload.add(row);
                }
                String insight = ltmManager.onPreCompress(payload);
                if (StringUtils.isNotBlank(insight)) {
                    context.add(0, Message.userMessage(
                            "[memory-pre-compress] " + insight.trim(), null));
                }
            }
        } catch (Exception e) {
            log.warn("LTM pre-compact hooks failed sessionId={}: {}", sessionId, e.toString());
        }
        return context;
    }

    @Override
    public List<Message> applyIfNeededMidRun(String sessionId,
                                             String requestId,
                                             List<Message> messages,
                                             LtmFlushParity flushParity,
                                             PromptShape promptShape,
                                             ContextTokenTracker.Snapshot tokenSnapshot) {
        if (!budget.isMidRunEnabled()) {
            return messages == null ? List.of() : messages;
        }
        FLUSH_PARITY.set(flushParity);
        PROMPT_SHAPE.set(promptShape);
        TOKEN_SNAPSHOT.set(tokenSnapshot);
        try {
            return applyIfNeeded(sessionId, requestId, messages);
        } finally {
            FLUSH_PARITY.remove();
            PROMPT_SHAPE.remove();
            TOKEN_SNAPSHOT.remove();
        }
    }

    /**
     * mid-run token 判断只读内存参数，不访问 MySQL。
     * {@code forceLocal} 在消息已被 micro/compact 改写后回退完整本地估算。
     */
    private ContextTokenTracker.ContextTokenEstimate resolveTokenEstimate(List<Message> messages,
                                                                          String systemPrompt,
                                                                          ToolCollection tools,
                                                                          boolean forceLocal) {
        PromptShape shape = PROMPT_SHAPE.get();
        PromptShape effective = shape != null
                ? shape.withMessages(messages)
                : PromptShape.functionCall(
                StringUtils.isBlank(systemPrompt) ? null : Message.systemMessage(systemPrompt, null),
                messages,
                tools);
        ContextTokenTracker.Snapshot snapshot = forceLocal ? null : TOKEN_SNAPSHOT.get();
        return ContextTokenTracker.estimateCurrent(snapshot, effective, new TokenCounter());
    }

    static List<Message> copyMessagesAllowingNulls(List<Message> messages) {
        return new ArrayList<>(messages);
    }

    private static final int MAX_COMPACT_PTL_RETRIES = 3;
    private static final int MAX_COMPACT_FORMAT_RETRIES = 1;
    private static final String FORMAT_CORRECTION =
            "\n\nFORMAT CORRECTION: The previous response omitted required "
                    + "checkpoint sections. Re-output the complete checkpoint with non-empty "
                    + "## Goal, ## Constraints & Preferences, and ## Active State sections. "
                    + "Keep the English headings exactly as written.";

    protected List<Message> fullCompact(String sessionId,
                                        String requestId,
                                        List<Message> messages,
                                        CompactionBudget budget) throws Exception {
        LtmFlushParity parity = FLUSH_PARITY.get();
        if (canReuseParentPrompt(parity)) {
            return fullCompactCacheAligned(sessionId, requestId, messages, budget, parity);
        }
        return fullCompactSerialized(sessionId, requestId, messages, budget);
    }

    /**
     * 只有同一模型、同一 system prompt 才能复用主请求前缀缓存；缺一项就走旧路径。
     */
    static boolean canReuseParentPrompt(LtmFlushParity parity) {
        return parity != null
                && StringUtils.isNotBlank(parity.parentModel())
                && StringUtils.isNotBlank(parity.parentSystemPrompt());
    }

    /**
     * 缓存对齐压缩：复制当前 history，末尾追加压缩指令，沿用主请求的
     * model / system / tools 前缀。
     */
    private List<Message> fullCompactCacheAligned(String sessionId,
                                                  String requestId,
                                                  List<Message> messages,
                                                  CompactionBudget budget,
                                                  LtmFlushParity parity) throws Exception {
        CompactionParts parts = splitForFullCompact(messages, budget);
        if (parts.middle().isEmpty()) {
            log.warn("full compact empty middle sessionId={} headMsgs={} tailMsgs={} msgs={}",
                    sessionId, parts.head().size(), parts.tail().size(), parts.body().size());
            return messages;
        }

        boolean iterative = StringUtils.isNotBlank(parts.window().previousSummary());
        String instruction = CompactionPrompt.getCacheAlignedInstruction(summaryCharBudget(budget), iterative);
        ToolCollection tools = parity.parentTools() == null ? new ToolCollection() : parity.parentTools();
        LLM llm = new LLM(parity.parentModel(), "", runtimeDependencies());
        AgentContext context = compactContext(sessionId, requestId);

        // 逐条复制 history：不序列化、不截断、不在中间插入压缩提示。
        List<Message> history = new ArrayList<>(messages);
        int ptlRetries = 0;
        int formatRetries = 0;
        log.info("compact request mode=parent-prefix sessionId={} model={} systemChars={} toolCount={} historyMsgs={} iterative={}",
                sessionId, parity.parentModel(), parity.parentSystemPrompt().length(),
                tools.getToolMap().size() + tools.getMcpToolMap().size(), history.size(), iterative);

        while (true) {
            String userPayload = formatRetries > 0 ? instruction + FORMAT_CORRECTION : instruction;
            CacheAlignedRequest request = buildCacheAlignedRequest(history, userPayload, parity);
            java.util.concurrent.CompletableFuture<LLM.ToolCallResponse> llmFuture = null;
            try {
                llmFuture = llm.askTool(
                        context,
                        request.messages(),
                        request.system(),
                        request.tools(),
                        ToolChoice.NONE,
                        budget.getTemperature(),
                        false,
                        false,
                        Math.max(1, budget.getSummarizerTimeoutSeconds()),
                        ExecutionLedgerConstants.CALL_KIND_INTERNAL_COMPACT);
                LLM.ToolCallResponse response = llmFuture.get(
                        Math.max(1, budget.getSummarizerTimeoutSeconds()), TimeUnit.SECONDS);
                if (response == null
                        || (response.getToolCalls() != null && !response.getToolCalls().isEmpty())) {
                    throw new CompactionPrompt.CheckpointFormatException(
                            "compaction returned tool calls instead of a text checkpoint");
                }
                log.info("compact request usage sessionId={} model={} promptTokens={} cachedPromptTokens={} cacheHitRatio={}",
                        sessionId, parity.parentModel(), response.getPromptTokens(),
                        response.getCachedPromptTokens(),
                        cacheHitRatio(response.getCachedPromptTokens(), response.getPromptTokens()));
                return finishFullCompact(
                        sessionId,
                        "parent-prefix",
                        parity.parentModel(),
                        parts,
                        history.size(),
                        formatRetries + ptlRetries,
                        literalSources(parts.body()),
                        response.getContent());
            } catch (Exception e) {
                if (llmFuture != null) {
                    llmFuture.cancel(true);
                }
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                if (e instanceof CompactionPrompt.CheckpointFormatException
                        && formatRetries < MAX_COMPACT_FORMAT_RETRIES) {
                    formatRetries++;
                    log.warn("compact format retry sessionId={} attempt={} reason={}",
                            sessionId, formatRetries, e.getMessage());
                    continue;
                }
                if (!isPromptTooLongForCompact(e)) {
                    throw e;
                }
                if (ptlRetries >= MAX_COMPACT_PTL_RETRIES) {
                    log.warn("cache-aligned compact request too long after retries, "
                            + "fallback to serialized-middle sessionId={}", sessionId);
                    return fullCompactSerialized(sessionId, requestId, messages, budget);
                }
                List<Message> truncated = compactor.truncateHeadForCompactRetry(history);
                if (truncated == null || truncated.size() >= history.size()) {
                    log.warn("cache-aligned compact history cannot shrink further, "
                            + "fallback to serialized-middle sessionId={}", sessionId);
                    return fullCompactSerialized(sessionId, requestId, messages, budget);
                }
                ptlRetries++;
                log.warn("compact request too long, drop oldest history and retry sessionId={} attempt={} beforeMsgs={} afterMsgs={}",
                        sessionId, ptlRetries, history.size(), truncated.size());
                history = new ArrayList<>(truncated);
            }
        }
    }

    /**
     * 纯请求组装：历史逐条复制，压缩指令只追加在最后。
     */
    CacheAlignedRequest buildCacheAlignedRequest(List<Message> history,
                                                 String instruction,
                                                 LtmFlushParity parity) {
        List<Message> input = new ArrayList<>((history == null ? 0 : history.size()) + 1);
        if (history != null) {
            input.addAll(history);
        }
        input.add(Message.userMessage(instruction, null));
        ToolCollection tools = parity.parentTools() == null ? new ToolCollection() : parity.parentTools();
        // List.copyOf 遇到 null 元素会直接 NPE；压缩请求是防御性组装，
        // 历史里偶发的空消息应原样传给上游校验/丢弃，而不是在这里炸掉整轮压缩。
        return new CacheAlignedRequest(
                parity.parentModel(),
                Message.systemMessage(parity.parentSystemPrompt(), null),
                tools,
                Collections.unmodifiableList(input));
    }

    record CacheAlignedRequest(String model,
                               Message system,
                               ToolCollection tools,
                               List<Message> messages) {
    }

    private AgentContext compactContext(String sessionId, String requestId) {
        AgentExecutionCommand fakeRequest = new AgentExecutionCommand();
        fakeRequest.setRequestId(StringUtils.defaultIfBlank(requestId, "compact") + "-compact");
        fakeRequest.setSessionId(sessionId);

        AgentContext context = AgentContext.builder()
                .requestId(fakeRequest.getRequestId())
                .sessionId(sessionId)
                .query("session-context-compaction")
                .compactionSuppressed(true)
                .isStream(false)
                .runtimeDependencies(runtimeDependencies())
                .printer(new LogPrinter(fakeRequest))
                .build();
        context.markExecutionPosition("compaction", null);
        return context;
    }

    private List<Message> finishFullCompact(String sessionId,
                                            String mode,
                                            String model,
                                            CompactionParts parts,
                                            int summarizedMessages,
                                            int retries,
                                            List<String> literalSources,
                                            String raw) {
        String formatted = CompactionPrompt.preserveLiteralIdentifiers(
                CompactionPrompt.formatAndValidateCompactSummary(raw),
                literalSources);
        String latestUser = latestActionableUser(parts.body());
        String grounded = CompactionPrompt.groundHistoricalTaskSnapshot(formatted, latestUser);
        String reinject = CompactionPrompt.wrapSummaryForReinject(grounded, !parts.tail().isEmpty());
        reinject = CompactionPrompt.preserveLiteralIdentifiersInHandoff(
                reinject, literalSources);
        List<Message> post = compactor.buildPostCompactMessages(parts.head(), reinject,
                compactor.chooseHandoffRole(parts.head(), parts.tail()), parts.tail());
        log.info("full-llm compact sessionId={} mode={} model={} retries={} summarizeMsgs={} keepMsgs={} postMsgs={} postTokens={}",
                sessionId, mode, model, retries, summarizedMessages, parts.tail().size(),
                post.size(), compactor.estimateTokens(post));
        return post;
    }

    private CompactionParts splitForFullCompact(List<Message> messages, CompactionBudget budget) {
        ContextCompactor.CompactionWindow window = compactor.splitForFullCompact(messages, budget);
        List<Message> body = new ArrayList<>(messages);
        int handoff = -1;
        for (int i = 0; i < body.size() && i < 12; i++) {
            if (compactor.isCompactSummaryMessage(body.get(i))) {
                handoff = i;
                break;
            }
        }
        if (handoff >= 0) {
            body.remove(handoff);
        }
        int tailStart = Math.min(window.tailStart(), body.size());
        int headEnd = Math.min(window.headEnd(), tailStart);
        return new CompactionParts(
                window,
                body,
                new ArrayList<>(body.subList(0, headEnd)),
                new ArrayList<>(body.subList(headEnd, tailStart)),
                new ArrayList<>(body.subList(tailStart, body.size())));
    }

    private record CompactionParts(ContextCompactor.CompactionWindow window,
                                   List<Message> body,
                                   List<Message> head,
                                   List<Message> middle,
                                   List<Message> tail) {
    }

    private static String cacheHitRatio(Integer cachedPromptTokens, Integer promptTokens) {
        if (cachedPromptTokens == null || promptTokens == null || promptTokens <= 0) {
            return "n/a";
        }
        return String.format(Locale.ROOT, "%.2f", cachedPromptTokens / (double) promptTokens);
    }

    /**
     * 旧路径：把 middle 序列化成单独 user 文本，并使用压缩专用 system prompt。
     * 保留为没有父上下文或缓存对齐请求超长时的兜底。
     */
    private List<Message> fullCompactSerialized(String sessionId,
                                                String requestId,
                                                List<Message> messages,
                                                CompactionBudget budget) throws Exception {
        CompactionParts parts = splitForFullCompact(messages, budget);
        ContextCompactor.CompactionWindow window = parts.window();
        String previous = window.previousSummary();
        List<Message> body = parts.body();
        if (parts.middle().isEmpty()) {
            log.warn("full compact empty middle sessionId={} headEnd={} tailStart={} msgs={}",
                    sessionId, parts.head().size(), parts.body().size() - parts.tail().size(), body.size());
            return messages;
        }

        boolean iterative = StringUtils.isNotBlank(previous);
        int summaryCharBudget = summaryCharBudget(budget);
        String systemPrompt = iterative
                ? CompactionPrompt.getIterativeUpdatePrompt(summaryCharBudget)
                : CompactionPrompt.getCompactPrompt(summaryCharBudget);

        String modelName = resolveCompactModelName();
        LLM llm = new LLM(modelName, "", runtimeDependencies());

        AgentContext context = compactContext(sessionId, requestId);

        Message system = Message.systemMessage(systemPrompt, null);

        // 压缩请求自身 413/超上下文时，按 tool-safe 丢掉 middle 最旧段再重试。
        List<Message> middleForSummary = parts.middle();
        int ptlRetries = 0;
        int formatRetries = 0;
        while (true) {
            String serialized = compactor.serializeMiddleForSummarizer(middleForSummary, budget);
            String userPayload = iterative
                    ? CompactionPrompt.buildIterativeUserPayload(previous, serialized)
                    : serialized + "\n\nPlease provide the conversation checkpoint now.";
            if (formatRetries > 0) {
                userPayload += FORMAT_CORRECTION;
            }
            List<Message> askMessages = List.of(Message.userMessage(userPayload, null));
            java.util.concurrent.CompletableFuture<String> llmFuture = null;
            try {
                llmFuture = llm.ask(
                        context,
                        askMessages,
                        List.of(system),
                        true,
                        false,
                        budget.getTemperature(),
                        ExecutionLedgerConstants.CALL_KIND_INTERNAL_COMPACT
                );
                String raw = llmFuture.get(Math.max(1, budget.getSummarizerTimeoutSeconds()), TimeUnit.SECONDS);

                List<String> literalSources = literalSources(body);
                literalSources.add(serialized);
                return finishFullCompact(
                        sessionId,
                        "serialized-middle",
                        modelName,
                        parts,
                        middleForSummary.size(),
                        formatRetries + ptlRetries,
                        literalSources,
                        raw);
            } catch (Exception e) {
                if (llmFuture != null) {
                    llmFuture.cancel(true);
                }
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                if (e instanceof CompactionPrompt.CheckpointFormatException
                        && formatRetries < MAX_COMPACT_FORMAT_RETRIES) {
                    formatRetries++;
                    log.warn("compact format retry sessionId={} attempt={} reason={}",
                            sessionId, formatRetries, e.getMessage());
                    continue;
                }
                if (!isPromptTooLongForCompact(e)
                        || ptlRetries >= MAX_COMPACT_PTL_RETRIES) {
                    throw e;
                }
                List<Message> truncated = compactor.truncateHeadForCompactRetry(middleForSummary);
                if (truncated == null || truncated.size() >= middleForSummary.size()) {
                    throw e;
                }
                ptlRetries++;
                log.warn("compact request too long, truncate middle and retry sessionId={} attempt={} beforeMsgs={} afterMsgs={}",
                        sessionId, ptlRetries, middleForSummary.size(), truncated.size());
                middleForSummary = truncated;
            }
        }
    }

    private static int summaryCharBudget(CompactionBudget budget) {
        int targetTokens = (int) Math.ceil(
                Math.max(0.0d, budget.getSummaryTargetRatio()) * budget.threshold());
        return Math.max(800, Math.min(budget.getContentMaxChars(), targetTokens * 4));
    }

    protected List<Message> localFallback(List<Message> messages, CompactionBudget budget) {
        ContextCompactor.CompactionWindow window = compactor.splitForFullCompact(messages, budget);
        String previous = window.previousSummary();
        List<Message> body = new ArrayList<>(messages);
        int handoff = -1;
        for (int i = 0; i < body.size() && i < 12; i++) {
            if (compactor.isCompactSummaryMessage(body.get(i))) {
                handoff = i;
                break;
            }
        }
        if (handoff >= 0) {
            body.remove(handoff);
        }
        int tailStart = Math.min(window.tailStart(), body.size());
        int headEnd = Math.min(window.headEnd(), tailStart);
        List<Message> head = body.subList(0, headEnd);
        List<Message> middle = body.subList(headEnd, tailStart);
        List<Message> tail = body.subList(tailStart, body.size());
        String summary = CompactionPrompt.groundHistoricalTaskSnapshot(
                compactor.buildStaticFallbackSummary(middle, previous, latestActionableUser(body)),
                latestActionableUser(body));
        List<String> literalSources = literalSources(body);
        summary = CompactionPrompt.preserveLiteralIdentifiers(summary, literalSources);
        String wrapped = CompactionPrompt.wrapSummaryForReinject(summary, !tail.isEmpty());
        wrapped = CompactionPrompt.preserveLiteralIdentifiersInHandoff(wrapped, literalSources);
        return compactor.buildPostCompactMessages(head, wrapped, null, tail);
    }

    private static List<String> literalSources(List<Message> messages) {
        return new ArrayList<>(messages.stream()
                .filter(message -> message != null
                        && (message.getRole()
                        == org.wwz.ai.domain.agent.runtime.enums.RoleType.USER
                        || message.getRole()
                        == org.wwz.ai.domain.agent.runtime.enums.RoleType.ASSISTANT))
                .map(Message::getContent)
                .filter(StringUtils::isNotBlank)
                .toList());
    }

    private String latestActionableUser(List<Message> messages) {
        if (messages == null) return "";
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m != null && m.getRole() == org.wwz.ai.domain.agent.runtime.enums.RoleType.USER
                    && StringUtils.isNotBlank(m.getContent()) && !compactor.isCompactSummaryMessage(m)) return m.getContent();
        }
        return "";
    }

    private static boolean isSuccessfulTrimStrategy(String strategy) {
        return STRATEGY_LOCAL_FALLBACK.equals(strategy)
                || STRATEGY_DROP_OLDEST.equals(strategy)
                || STRATEGY_FULL_LLM.equals(strategy)
                || (strategy != null && strategy.contains(STRATEGY_DROP_OLDEST));
    }

    public static String classifyFailure(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof java.util.concurrent.TimeoutException
                    || current instanceof java.util.concurrent.CancellationException) {
                return "transient";
            }
            String message = StringUtils.defaultString(current.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("401") || message.contains("403") || message.contains("unauthorized")
                    || message.contains("forbidden") || message.contains("auth")
                    || message.contains("quota") || message.contains("billing")
                    || message.contains("insufficient_quota")) {
                return "permanent";
            }
            if (message.contains("timeout") || message.contains("timed out")
                    || message.contains("empty") || message.contains("5xx")
                    || message.contains("502") || message.contains("503") || message.contains("504")) {
                return "transient";
            }
            current = current.getCause();
        }
        return "transient";
    }

    private static boolean isPromptTooLongForCompact(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase();
                if (lower.contains("prompt is too long")
                        || lower.contains("prompt_too_long")
                        || lower.contains("context_length")
                        || lower.contains("context length")
                        || lower.contains("maximum context")
                        || lower.contains("max context")
                        || lower.contains("token limit")
                        || lower.contains("too many tokens")
                        || lower.contains("413")
                        || lower.contains("request too large")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    protected CompactionBudget resolveBudget() {
        // 唯一需要运行时解析的是模型窗口；其余配置全部来自构造期注入的 budget。
        return budget.toBuilder()
                .contextWindow(resolveContextWindow())
                .build();
    }

    private int resolveContextWindow() {
        int contextWindow = CompactionBudget.DEFAULT_CONTEXT_WINDOW;
        try {
            CuteConfig config = runtimeDependencies().requireCuteConfig();
            String modelName = resolveWindowModelName(config);
            LLMSettings settings = runtimeDependencies().resolveLlmSettings(modelName);
            if (settings != null && settings.getMaxInputTokens() > 0) {
                contextWindow = settings.getMaxInputTokens();
            }
        } catch (Exception e) {
            log.debug("resolve compact budget fallback defaults: {}", e.getMessage());
        }
        return contextWindow;
    }

    /**
     * mid-run 压缩已经固定使用主模型，窗口也必须取主模型；否则主模型 1M、
     * 摘要模型 128k 时会按 128k 提前触发。没有父模型时才回退摘要模型。
     */
    private String resolveWindowModelName(CuteConfig config) {
        LtmFlushParity parity = FLUSH_PARITY.get();
        if (parity != null && StringUtils.isNotBlank(parity.parentModel())) {
            return parity.parentModel().trim();
        }
        return resolveCompactModelName(config);
    }

    private String resolveCompactModelName() {
        try {
            return resolveCompactModelName(runtimeDependencies().requireCuteConfig());
        } catch (Exception e) {
            return "";
        }
    }

    private String resolveCompactModelName(CuteConfig config) {
        if (config == null) {
            return "";
        }
        if (StringUtils.isNotBlank(config.getSummaryModelName())) {
            return config.getSummaryModelName().trim();
        }
        if (StringUtils.isNotBlank(config.getReactModelName())) {
            return config.getReactModelName().trim();
        }
        return StringUtils.defaultString(config.getPlannerModelName());
    }

    private boolean isCircuitOpen(String sessionId, CompactionBudget budget) {
        if (StringUtils.isBlank(sessionId)) {
            return false;
        }
        AtomicInteger failures = consecutiveFailures.get(sessionId);
        return failures != null && failures.get() >= budget.getMaxConsecutiveFailures();
    }

    private void recordFailure(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return;
        }
        consecutiveFailures.computeIfAbsent(sessionId, k -> new AtomicInteger(0)).incrementAndGet();
    }

    private void clearFailures(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return;
        }
        consecutiveFailures.remove(sessionId);
    }

    private String maybePersistIfChanged(String sessionId,
                                         String requestId,
                                         List<Message> original,
                                         List<Message> result,
                                         String strategy,
                                         CompactionBudget budget,
                                         String error) {
        if (!budget.isPersistProjection() || STRATEGY_ABORT_UNCHANGED.equals(strategy) || result == null || result.isEmpty()) {
            return null;
        }
        if (result.equals(original)) {
            return null;
        }
        // 压缩收益只比较消息 token，避免 system/tools 固定 token 被误判为消息节省。
        int before = compactor.estimateTokens(original);
        int after = compactor.estimateTokens(result);
        boolean hasHandoff = false;
        for (Message message : result) {
            if (compactor.isCompactSummaryMessage(message)) {
                hasHandoff = true;
                break;
            }
        }
        boolean structural = result.size() < original.size() || hasHandoff;
        boolean tokenSaved = after < before;
        if (!structural && !tokenSaved) {
            return null;
        }
        if ("micro-only".equals(strategy) && !tokenSaved) {
            return null;
        }
        String compactRequestId = tryPersist(sessionId, requestId, original, result, strategy, budget, error);
        log.info("persist compaction checkpoint sessionId={} strategy={} tokens {}->{} compactRequestId={}",
                sessionId, strategy, before, after, compactRequestId);
        return compactRequestId;
    }

    private String tryPersist(String sessionId, String requestId, List<Message> original,
                              List<Message> compacted, String strategy,
                              CompactionBudget budget, String error) {
        if (sessionContextChainService == null || StringUtils.isBlank(sessionId)
                || compacted == null || compacted.isEmpty()) {
            return null;
        }
        try {
            String compactRequestId = COMPACT_REQUEST_PREFIX
                    + UUID.randomUUID().toString().replace("-", "");
            return sessionContextChainService.applyCompaction(sessionId, requestId, compactRequestId,
                    original, compacted, strategy,
                    compactor.estimateTokens(original), compactor.estimateTokens(compacted),
                    budget.threshold(), resolveCompactModelName(), error);
        } catch (Exception e) {
            // 检查点落库失败：内存链已压缩、本轮继续；下轮装配仍是压缩前状态，不丢信息。
            log.warn("persist compaction checkpoint failed sessionId={}: {}", sessionId, e.getMessage());
            return null;
        }
    }

}
