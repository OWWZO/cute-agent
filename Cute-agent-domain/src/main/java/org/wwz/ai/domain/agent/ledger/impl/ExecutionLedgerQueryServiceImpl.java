package org.wwz.ai.domain.agent.ledger.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.channel.port.ChannelBindingOwnershipPort;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.ArtifactRecord;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.LlmUsageSummary;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ConversationMessageView;
import org.wwz.ai.domain.agent.ledger.model.ContextEventView;
import org.wwz.ai.domain.agent.ledger.model.ConversationSessionCursor;
import org.wwz.ai.domain.agent.ledger.model.ConversationSessionPage;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ExecutionRunDetail;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationView;
import org.wwz.ai.domain.agent.ledger.model.LatestRunSnapshot;
import org.wwz.ai.domain.agent.ledger.model.MemoryEventView;
import org.wwz.ai.domain.agent.ledger.model.RunCursor;
import org.wwz.ai.domain.agent.ledger.model.SessionTitlePolicy;
import org.wwz.ai.domain.agent.ledger.model.SessionTitleSource;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryCursor;
import org.wwz.ai.domain.agent.ledger.model.SubagentDispatchView;
import org.wwz.ai.domain.agent.ledger.model.ContextConversationRow;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolOutputNames;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolStructuredOutput;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.replay.ArtifactRelativePath;
import org.wwz.ai.domain.agent.ledger.tooloutput.ToolOutputReader;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsagePayload;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.memory.ContextCompactionEvent;
import org.wwz.ai.domain.agent.memory.ltm.LtmForkExecutionEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 执行账本内部查询服务。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ExecutionLedgerQueryServiceImpl implements ExecutionLedgerQueryService {

    private final IExecutionLedgerReadRepository executionLedgerReadRepository;
    private final ToolOutputReader toolOutputReader;

    @Autowired(required = false)
    private LlmModelCatalog llmModelCatalog;

    /**
     * 渠道 owner 判定端口：会话归属可能是绑定的 owner 而不是会话行上的 userId。
     * 渠道模块未启用时没有实现，按 deniesAll 处理。
     */
    @Autowired
    private ObjectProvider<ChannelBindingOwnershipPort> channelBindingOwnershipPortProvider;

    @Override
    public ExecutionRunDetail queryRunDetail(String requestId) {
        if (StringUtils.isBlank(requestId)) {
            return null;
        }
        DialogueRun run = executionLedgerReadRepository.queryRunByRequestId(requestId);
        if (run == null) {
            return null;
        }
        return buildRunDetail(run);
    }

    @Override
    public ExecutionRunDetail queryRunDetail(String userId, String requestId) {
        if (requireReadableRun(userId, requestId) == null) {
            return null;
        }
        DialogueRun run = executionLedgerReadRepository.queryRunByRequestId(requestId);
        if (run == null) {
            return null;
        }
        return buildRunDetail(run);
    }

    private ExecutionRunDetail buildRunDetail(DialogueRun run) {
        List<LlmInvocation> llmInvocations = executionLedgerReadRepository.queryLlmInvocationsByRunId(run.getId());
        List<ToolInvocation> toolInvocations = executionLedgerReadRepository.queryToolInvocationsByRunId(run.getId());
        List<ArtifactRecord> artifacts = executionLedgerReadRepository.queryArtifactsByRunIdWithSubagentFold(run.getId());
        List<ContextCompactionEvent> compactionEvents =
                executionLedgerReadRepository.queryCompactionEventsByTriggerRequestIds(
                        StringUtils.isBlank(run.getRequestId())
                                ? List.of()
                                : List.of(run.getRequestId())
                );
        List<LtmForkExecutionEvent> memoryForkEvents =
                executionLedgerReadRepository.queryMemoryForkEventsByTriggerRequestIds(
                        StringUtils.isBlank(run.getRequestId())
                                ? List.of()
                                : List.of(run.getRequestId())
                );
        ConversationData conversation = loadConversation(run.getSessionId());
        List<ToolInvocationView> toolViews = toToolViews(
                toolInvocations,
                run.getRequestId(),
                run.getSessionId(),
                artifacts
        );
        List<ArtifactView> artifactViews = toArtifactViews(artifacts);
        enrichStructuredOutputs(toolViews, artifactViews);
        // 先读取账本中的通用事实，再在 tool view 上延迟挂载 rich output；展示投影不能反向创建账本记录。
        // 先聚合三类通用事实，再补 rich tool output；查询层不读取旧 message/transcript 表。
        return ExecutionRunDetail.builder()
                .run(toRunView(run))
                .llmInvocations(toLlmViews(llmInvocations))
                .toolInvocations(toolViews)
                .artifacts(artifactViews)
                .contextEvents(toContextEventViews(compactionEvents))
                .memoryEvents(toMemoryEventViews(memoryForkEvents))
                .conversation(conversation.messages())
                .conversationSource(conversation.source())
                .build();
    }

    @Override
    public List<ArtifactView> querySessionArtifacts(String sessionId, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        int normalizedLimit = limit <= 0
                ? MAX_SESSION_ARTIFACTS
                : Math.min(limit, MAX_SESSION_ARTIFACTS);
        return dedupeSessionArtifacts(toArtifactViews(
                executionLedgerReadRepository.queryArtifactsBySessionId(
                        sessionId, normalizedLimit)));
    }

    /**
     * 会话文件集按 homePath（relativePath）去重保留最新一条：
     * 同一文件 write 后 edit 各登记一条账本产物（预览票不同），
     * 账本保留逐工具历史供回放，但会话文件列表是当前文件集，
     * 同路径只应出现一条且为最新登记。入参按 create_time/id
     * 升序，后到覆盖先到并移到末尾保持最新时序。
     */
    private List<ArtifactView> dedupeSessionArtifacts(List<ArtifactView> artifacts) {
        Map<String, ArtifactView> byPath = new LinkedHashMap<>();
        int anonymous = 0;
        for (ArtifactView artifact : artifacts) {
            String path = ArtifactRelativePath.resolve(artifact);
            String key = StringUtils.isBlank(path)
                    ? "\0anonymous-" + (anonymous++) : path;
            byPath.remove(key);
            byPath.put(key, artifact);
        }
        return new ArrayList<>(byPath.values());
    }

    @Override
    public List<ArtifactView> querySessionArtifacts(String userId, String sessionId) {
        if (!canReadSession(userId, sessionId)) {
            return List.of();
        }
        return querySessionArtifacts(sessionId);
    }

    @Override
    public DialogueRunView queryRunSummary(String requestId) {
        if (StringUtils.isBlank(requestId)) {
            return null;
        }
        return toRunView(executionLedgerReadRepository.queryRunSummaryByRequestId(requestId));
    }

    @Override
    public String queryRunPrompt(String requestId) {
        if (StringUtils.isBlank(requestId)) {
            return null;
        }
        DialogueRun run = executionLedgerReadRepository.queryRunByRequestId(requestId);
        return run == null ? null : run.getQueryText();
    }

    @Override
    public DialogueRunView queryRunSummary(String userId, String requestId) {
        return toRunView(requireReadableRun(userId, requestId));
    }

    @Override
    public Map<Long, ContextUsagePayload> queryRunContextUsage(List<Long> runIds) {
        Map<Long, ContextUsagePayload> result = new LinkedHashMap<>();
        if (CollectionUtils.isEmpty(runIds)) {
            return result;
        }
        for (LlmUsageSummary usage : executionLedgerReadRepository.queryUsageSummariesByRunIds(runIds)) {
            if (usage == null || usage.getRunId() == null) {
                continue;
            }
            int sys = Math.max(0, nullToZero(usage.getEstSystemTokens()));
            int tools = Math.max(0, nullToZero(usage.getEstToolTokens()));
            int history = Math.max(0, nullToZero(usage.getEstMessageTokens()));
            int estimated = Math.max(0, nullToZero(usage.getEstTotalTokens()));
            Integer promptTokens = usage.getPromptTokens() != null && usage.getPromptTokens() > 0
                    ? usage.getPromptTokens()
                    : null;
            int completionTokens = usage.getCompletionTokens() != null && usage.getCompletionTokens() > 0
                    ? usage.getCompletionTokens()
                    : 0;
            int used = promptTokens != null
                    ? ContextUsagePayload.measuredUsed(promptTokens, completionTokens)
                    : estimated > 0 ? estimated : sys + tools + history;
            if (used <= 0) {
                continue;
            }
            result.put(usage.getRunId(), ContextUsagePayload.builder()
                    .sys(sys)
                    .tools(tools)
                    .history(history)
                    .files(0)
                    .max(resolveContextWindow(usage.getModelName()))
                    .used(used)
                    .estimatedTotal(estimated > 0 ? estimated : sys + tools + history)
                    .promptTokens(promptTokens)
                    .completionTokens(completionTokens > 0 ? completionTokens : null)
                    .source(promptTokens != null ? "measured" : "estimate")
                    .breakdown(org.wwz.ai.domain.agent.runtime.llm.ContextUsageBreakdownCodec.fromJson(
                            usage.getContextBreakdownJson()))
                    .method(promptTokens != null ? "measured" : "estimated")
                    .confidence("low")
                    .tokenizer(org.wwz.ai.domain.agent.runtime.llm.ContextUsageEstimator.TOKENIZER)
                    .build());
        }
        return result;
    }

    private int nullToZero(Integer value) {
        return value == null ? 0 : value;
    }

    private int resolveContextWindow(String modelName) {
        if (StringUtils.isNotBlank(modelName) && llmModelCatalog != null) {
            try {
                LLMSettings settings = llmModelCatalog.resolve(modelName).orElse(null);
                if (settings != null && settings.getMaxInputTokens() > 0) {
                    return settings.getMaxInputTokens();
                }
            } catch (Exception ignored) {
                // 摘要页不能因模型目录暂时不可用而失败。
            }
        }
        return 100_000;
    }

    @Override
    public List<ExecutionRunDetail> queryRunDetails(List<DialogueRunView> runs) {
        return buildRunDetails(runs, true);
    }

    @Override
    public List<ExecutionRunDetail> queryRunFactsForRows(List<DialogueRunView> runs) {
        return buildRunDetails(runs, false);
    }

    private List<ExecutionRunDetail> buildRunDetails(List<DialogueRunView> runs,
                                                     boolean includeAuditFacts) {
        if (CollectionUtils.isEmpty(runs)) {
            return List.of();
        }

        Map<Long, DialogueRunView> runViewsById = new LinkedHashMap<>();
        for (DialogueRunView run : runs) {
            if (run != null && run.getId() != null) {
                runViewsById.putIfAbsent(run.getId(), run);
            }
        }
        if (runViewsById.isEmpty()) {
            return emptyRunDetails(runs);
        }

        List<Long> runIds = new ArrayList<>(runViewsById.keySet());
        Map<Long, List<ArtifactView>> artifactsByRunId = resolveArtifactViews(runs, runIds);
        List<ArtifactView> allArtifacts = artifactsByRunId.values().stream()
                .flatMap(List::stream)
                .toList();

        // 历史回放一次加载整个 session 的事实，再在内存中按 run 分组，避免 4*N 的账本查询。
        List<LlmInvocationView> llmViews = toLlmViews(
                executionLedgerReadRepository.queryLlmInvocationsByRunIds(runIds)
        );
        List<ToolInvocationView> toolViews = toToolViews(
                executionLedgerReadRepository.queryToolInvocationsByRunIds(runIds),
                runViewsById,
                artifactsByRunId
        );
        enrichStructuredOutputs(toolViews, allArtifacts);
        Map<Long, List<LlmInvocationView>> llmViewsByRunId =
                groupBy(llmViews, LlmInvocationView::getRunId);
        Map<Long, List<ToolInvocationView>> toolViewsByRunId =
                groupBy(toolViews, ToolInvocationView::getRunId);
        Map<String, List<ContextEventView>> contextViewsByRequestId = Map.of();
        Map<String, List<MemoryEventView>> memoryViewsByRequestId = Map.of();
        Map<String, ConversationData> conversationsBySessionId = Map.of();
        if (includeAuditFacts) {
            List<String> triggerRequestIds = runViewsById.values().stream()
                    .map(DialogueRunView::getRequestId)
                    .filter(StringUtils::isNotBlank)
                    .distinct()
                    .toList();
            contextViewsByRequestId = groupBy(
                    toContextEventViews(
                            executionLedgerReadRepository.queryCompactionEventsByTriggerRequestIds(
                                    triggerRequestIds
                            )
                    ),
                    ContextEventView::getTriggerRequestId
            );
            memoryViewsByRequestId = groupBy(
                    toMemoryEventViews(
                            executionLedgerReadRepository.queryMemoryForkEventsByTriggerRequestIds(
                                    triggerRequestIds
                            )
                    ),
                    MemoryEventView::getTriggerRequestId
            );
            conversationsBySessionId = loadConversations(runViewsById.values().stream()
                    .map(DialogueRunView::getSessionId)
                    .filter(StringUtils::isNotBlank)
                    .distinct()
                    .toList());
        }

        List<ExecutionRunDetail> details = new ArrayList<>(runs.size());
        for (DialogueRunView run : runs) {
            if (run == null || run.getId() == null) {
                details.add(emptyRunDetail(run));
                continue;
            }
            ConversationData conversation = includeAuditFacts
                    ? conversationsBySessionId.getOrDefault(
                            run.getSessionId(), ConversationData.unavailable())
                    : ConversationData.unavailable();
            details.add(ExecutionRunDetail.builder()
                    .run(run)
                    .llmInvocations(llmViewsByRunId.getOrDefault(run.getId(), List.of()))
                    .toolInvocations(toolViewsByRunId.getOrDefault(run.getId(), List.of()))
                    .artifacts(artifactsByRunId.getOrDefault(run.getId(), List.of()))
                    .contextEvents(includeAuditFacts
                            ? contextViewsByRequestId.getOrDefault(run.getRequestId(), List.of())
                            : List.of())
                    .memoryEvents(includeAuditFacts
                            ? memoryViewsByRequestId.getOrDefault(run.getRequestId(), List.of())
                            : List.of())
                    .conversation(conversation.messages())
                    .conversationSource(conversation.source())
                    .build());
        }
        return details;
    }

    private <T, K> Map<K, List<T>> groupBy(List<T> views,
                                           Function<? super T, ? extends K> classifier) {
        if (CollectionUtils.isEmpty(views)) {
            return Map.of();
        }
        return views.stream()
                .filter(view -> view != null && classifier.apply(view) != null)
                .collect(Collectors.groupingBy(
                        classifier,
                        LinkedHashMap::new,
                        Collectors.toCollection(ArrayList::new)
                ));
    }

    @Override
    public List<ToolInvocationView> queryRecentToolInvocations(String userId, String toolName, int limit) {
        if (StringUtils.isBlank(userId) || StringUtils.isBlank(toolName)) {
            return List.of();
        }
        int pageSize = limit <= 0
                ? MAX_RECENT_TOOL_INVOCATION_PAGE_SIZE
                : Math.min(limit, MAX_RECENT_TOOL_INVOCATION_PAGE_SIZE);
        List<ToolInvocationView> views = executionLedgerReadRepository.queryRecentToolInvocations(
                userId,
                toolName,
                pageSize
        );
        enrichStructuredOutputs(views, null);
        return views;
    }

    @Override
    public List<DialogueRunView> queryRecentSessionRuns(String sessionId, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        List<DialogueRunView> runViews = executionLedgerReadRepository.queryRecentRunsBySessionId(sessionId, normalizeLimit(limit));
        return attachArtifactSummaries(runViews);
    }

    @Override
    public List<DialogueRunView> queryRecentSessionRuns(String userId, String sessionId, int limit) {
        if (!canReadSession(userId, sessionId)) {
            return List.of();
        }
        return queryRecentSessionRuns(sessionId, limit);
    }

    @Override
    public List<DialogueRunView> querySessionRuns(String sessionId, int offset, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        return attachArtifactSummaries(executionLedgerReadRepository.queryRunsBySessionId(
                sessionId, normalizeOffset(offset), normalizeSessionRunLimit(limit)));
    }

    @Override
    public List<DialogueRunView> queryRunsByTurnId(String sessionId, String turnId) {
        if (StringUtils.isAnyBlank(sessionId, turnId)) {
            return List.of();
        }
        List<DialogueRunView> rows =
                executionLedgerReadRepository.queryRunsByTurnId(sessionId, turnId);
        return rows == null ? List.of() : rows;
    }

    @Override
    public List<DialogueRunView> queryRunsByTimeRange(LocalDateTime from,
                                                      LocalDateTime to,
                                                      int limit) {
        return queryRunsByTimeRange(from, to, null, null, null, limit);
    }

    @Override
    public List<DialogueRunView> queryRunsByTimeRange(
            LocalDateTime from,
            LocalDateTime to,
            List<Integer> statuses,
            LocalDateTime afterCreateTime,
            Long afterId,
            int limit) {
        if (from == null || to == null || !from.isBefore(to)) {
            throw new IllegalArgumentException("time range must satisfy from < to");
        }
        if ((afterCreateTime == null) != (afterId == null)) {
            throw new IllegalArgumentException(
                    "time range cursor requires createTime and id together"
            );
        }
        return executionLedgerReadRepository.queryRunsByTimeRangeAfter(
                from,
                to,
                statuses,
                afterCreateTime,
                afterId,
                normalizeSessionRunLimit(limit)
        );
    }

    @Override
    public List<DialogueRunView> querySessionRuns(String sessionId, RunCursor after, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        // cursor 未签名，sessionId 由调用方控制；必须绑定到当前会话，避免把别的会话
        // 的 (createTime, id) keyset 应用进来造成跳页/重复页。
        if (after != null && !after.matchesSession(sessionId)) {
            throw new IllegalArgumentException("cursor 不属于当前 session");
        }
        int normalizedLimit = Math.max(1, Math.min(limit, MAX_SESSION_RUN_PAGE_SIZE + 1));
        return executionLedgerReadRepository.queryRunsBySessionId(sessionId, after, normalizedLimit);
    }

    @Override
    public List<DialogueRunView> querySessionRunsBefore(String sessionId,
                                                        RunCursor before,
                                                        int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        if (before == null) {
            throw new IllegalArgumentException("更早记录缺少游标");
        }
        if (!before.matchesSession(sessionId)) {
            throw new IllegalArgumentException("cursor 不属于当前 session");
        }
        int normalizedLimit = Math.max(1, Math.min(limit, MAX_SESSION_RUN_PAGE_SIZE + 1));
        return attachArtifactSummaries(
                executionLedgerReadRepository.queryRunsBySessionIdBefore(
                        sessionId, before, normalizedLimit));
    }

    @Override
    public DialogueSessionView querySession(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        return restoreSessionTitle(executionLedgerReadRepository.querySession(sessionId));
    }

    @Override
    public DialogueSessionView querySessionHistorySummary(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        return executionLedgerReadRepository.querySessionHistorySummary(sessionId);
    }

    @Override
    public DialogueSessionView querySessionHistorySummary(String userId, String sessionId) {
        if (!canReadSession(userId, sessionId)) {
            return null;
        }
        return querySessionHistorySummary(sessionId);
    }

    @Override
    public List<DialogueSessionView> queryRecentSessions(int limit) {
        return restoreSessionTitles(executionLedgerReadRepository.queryRecentSessions(normalizeLimit(limit)));
    }

    @Override
    public DialogueSessionView querySession(String userId, String sessionId) {
        if (StringUtils.isAnyBlank(userId, sessionId)) {
            return null;
        }
        return restoreSessionTitle(executionLedgerReadRepository.querySession(userId, sessionId));
    }

    @Override
    public List<DialogueSessionView> queryRecentSessions(String userId, int limit) {
        if (StringUtils.isBlank(userId)) {
            return List.of();
        }
        return restoreSessionTitles(
                executionLedgerReadRepository.queryRecentSessions(userId, normalizeLimit(limit))
        );
    }

    @Override
    public List<DialogueSessionView> querySessionTree(String userId, String sessionId, int limit) {
        if (!canReadSession(userId, sessionId)) {
            return List.of();
        }
        return querySessionTree(sessionId, limit);
    }

    @Override
    public List<DialogueSessionView> querySessionTree(String sessionId, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        DialogueSessionView current = executionLedgerReadRepository.querySession(sessionId);
        if (current == null) {
            return List.of();
        }
        // root_session_id 是 parent_session_id 的派生缓存；历史行尚未回填时退化为「自己即根」，
        // 此时至少能返回该会话本身，不会把调用方打成空树。
        String rootSessionId = StringUtils.defaultIfBlank(current.getRootSessionId(), sessionId);
        return restoreSessionTitles(
                executionLedgerReadRepository.querySessionsByRootId(rootSessionId, normalizeLimit(limit))
        );
    }

    @Override
    public List<DialogueSessionView> queryDirectSubagents(String sessionId, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        int bounded = limit <= 0 ? 200 : Math.min(limit, 500);
        List<DialogueSessionView> rows =
                executionLedgerReadRepository.queryDirectSubagents(sessionId, bounded);
        return rows == null ? List.of() : rows;
    }

    @Override
    public List<String> queryDirectSubagentIds(String sessionId, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        int bounded = limit <= 0 ? 200 : Math.min(limit, 500);
        List<String> rows =
                executionLedgerReadRepository.queryDirectSubagentIds(sessionId, bounded);
        return rows == null ? List.of() : rows;
    }

    @Override
    public List<DialogueSessionView> querySessionsByIds(List<String> sessionIds) {
        if (CollectionUtils.isEmpty(sessionIds)) {
            return List.of();
        }
        List<DialogueSessionView> rows =
                executionLedgerReadRepository.querySessionsByIds(sessionIds);
        return rows == null ? List.of() : rows;
    }

    @Override
    public List<DialogueSessionView> queryDirectSubagentPage(String sessionId,
                                                             boolean endedOnly,
                                                             SubagentDirectoryCursor after,
                                                             int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        int bounded = limit <= 0 ? 20 : Math.min(limit, 100);
        List<DialogueSessionView> rows = executionLedgerReadRepository.queryDirectSubagentPage(
                sessionId,
                endedOnly,
                after == null ? null : after.getEndedAt(),
                after == null ? null : after.getChildSessionId(),
                bounded + 1
        );
        return rows == null ? List.of() : rows;
    }

    @Override
    public int countDirectSubagents(String sessionId, boolean endedOnly) {
        if (StringUtils.isBlank(sessionId)) {
            return 0;
        }
        return Math.max(0, executionLedgerReadRepository.countDirectSubagents(sessionId, endedOnly));
    }

    @Override
    public List<SubagentDispatchView> queryDirectSubagentDispatches(String sessionId, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        int bounded = limit <= 0 ? 200 : Math.min(limit, 500);
        List<SubagentDispatchView> rows =
                executionLedgerReadRepository.queryDirectSubagentDispatches(sessionId, bounded);
        return rows == null ? List.of() : rows;
    }

    @Override
    public List<SubagentDispatchView> queryDirectSubagentDispatchesByChildSessionIds(
            String sessionId,
            List<String> childSessionIds) {
        if (StringUtils.isBlank(sessionId) || CollectionUtils.isEmpty(childSessionIds)) {
            return List.of();
        }
        List<SubagentDispatchView> rows =
                executionLedgerReadRepository.queryDirectSubagentDispatchesByChildSessionIds(
                        sessionId, childSessionIds);
        return rows == null ? List.of() : rows;
    }

    @Override
    public Map<String, Integer> queryLatestRunStatusBySessionIds(List<String> sessionIds) {
        Map<String, Integer> statuses = new LinkedHashMap<>();
        for (DialogueRunView run : latestRuns(sessionIds)) {
            if (run != null && StringUtils.isNotBlank(run.getSessionId()) && run.getStatus() != null) {
                statuses.put(run.getSessionId(), run.getStatus());
            }
        }
        return statuses;
    }

    @Override
    public Map<String, String> queryLatestRunErrorCodeBySessionIds(List<String> sessionIds) {
        Map<String, String> errorCodes = new LinkedHashMap<>();
        for (DialogueRunView run : latestRuns(sessionIds)) {
            if (run != null && StringUtils.isNotBlank(run.getSessionId())) {
                errorCodes.put(run.getSessionId(), run.getErrorCode());
            }
        }
        return errorCodes;
    }

    @Override
    public Map<String, String> queryLatestFailureStageBySessionIds(List<String> sessionIds) {
        List<DialogueRunView> runs = latestRuns(sessionIds);
        return latestFailureStages(runs);
    }

    @Override
    public Map<String, LatestRunSnapshot> queryLatestRunSnapshots(List<String> sessionIds) {
        List<DialogueRunView> runs = latestRuns(sessionIds);
        if (runs.isEmpty()) {
            return Map.of();
        }
        Map<String, String> stages = latestFailureStages(runs);
        Map<String, LatestRunSnapshot> snapshots = new LinkedHashMap<>();
        for (DialogueRunView run : runs) {
            if (run == null || StringUtils.isBlank(run.getSessionId())) {
                continue;
            }
            snapshots.put(run.getSessionId(), new LatestRunSnapshot(
                    run.getStatus(),
                    run.getErrorCode(),
                    stages.get(run.getSessionId())
            ));
        }
        return snapshots;
    }

    private Map<String, String> latestFailureStages(List<DialogueRunView> runs) {
        if (runs.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> sessionByRunId = new LinkedHashMap<>();
        for (DialogueRunView run : runs) {
            if (run != null && run.getId() != null && StringUtils.isNotBlank(run.getSessionId())) {
                sessionByRunId.put(run.getId(), run.getSessionId());
            }
        }
        if (sessionByRunId.isEmpty()) {
            return Map.of();
        }
        Map<String, String> stages = new LinkedHashMap<>();
        List<LlmInvocation> invocations = executionLedgerReadRepository
                .queryLlmInvocationsByRunIds(new ArrayList<>(sessionByRunId.keySet()));
        Map<Long, LlmInvocation> latestInvocationByRun = new LinkedHashMap<>();
        for (LlmInvocation invocation : invocations) {
            if (invocation == null || invocation.getRunId() == null) {
                continue;
            }
            LlmInvocation previous = latestInvocationByRun.get(invocation.getRunId());
            if (previous == null || (invocation.getInvocationSeq() != null
                    && (previous.getInvocationSeq() == null
                    || invocation.getInvocationSeq() > previous.getInvocationSeq()))) {
                latestInvocationByRun.put(invocation.getRunId(), invocation);
            }
        }
        for (Map.Entry<Long, LlmInvocation> entry : latestInvocationByRun.entrySet()) {
            String stage = entry.getValue().getFailureStage();
            if (StringUtils.isNotBlank(stage)) {
                stages.put(sessionByRunId.get(entry.getKey()), stage);
            }
        }
        return stages;
    }

    private List<DialogueRunView> latestRuns(List<String> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return List.of();
        }
        List<String> normalized = sessionIds.stream()
                .filter(StringUtils::isNotBlank)
                .distinct()
                .toList();
        if (normalized.isEmpty()) {
            return List.of();
        }
        List<DialogueRunView> runs = executionLedgerReadRepository.queryLatestRunsBySessionIds(normalized);
        return runs == null ? List.of() : runs;
    }

    @Override
    public ConversationSessionPage queryRecentSessions(String userId,
                                                       ConversationSessionCursor after,
                                                       int limit) {
        if (StringUtils.isBlank(userId)) {
            return ConversationSessionPage.builder()
                    .sessions(List.of())
                    .hasMore(false)
                    .build();
        }

        int pageSize = normalizeRecentSessionPageSize(limit);
        List<DialogueSessionView> fetched = executionLedgerReadRepository.queryRecentSessions(
                userId,
                after,
                pageSize + 1
        );
        boolean hasMore = fetched.size() > pageSize;
        List<DialogueSessionView> sessions = new ArrayList<>(
                fetched.subList(0, Math.min(pageSize, fetched.size()))
        );
        String nextCursor = hasMore && !sessions.isEmpty()
                ? ConversationSessionCursor.from(sessions.get(sessions.size() - 1)).encode()
                : null;

        return ConversationSessionPage.builder()
                .sessions(restoreSessionTitles(sessions))
                .nextCursor(nextCursor)
                .hasMore(hasMore)
                .build();
    }

    @Override
    public List<DialogueSessionView> searchRecentSessions(String userId, String query, int limit) {
        if (StringUtils.isAnyBlank(userId, query)) {
            return List.of();
        }
        return restoreSessionTitles(executionLedgerReadRepository.searchRecentSessions(
                userId,
                escapeLikeQuery(query.trim()),
                normalizeRecentSessionPageSize(limit)
        ));
    }

    /**
     * LIKE 使用固定转义符 {@code !}：先转义自身，再转义通配符，避免用户输入被当成模式。
     */
    private static String escapeLikeQuery(String query) {
        return query.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    /**
     * 会话归属校验：会话本人，或该会话绑定的 IM 渠道 owner（与 case 层授权口径一致）。
     * <p>归属未建立（userId 为空）的会话在这里一律拒绝，不做「首个访问者自动绑定」，
     * 那是写路径授权服务的职责。</p>
     */
    private boolean canReadSession(String userId, String sessionId) {
        if (StringUtils.isAnyBlank(userId, sessionId)) {
            return false;
        }
        DialogueSession session = executionLedgerReadRepository.querySessionOwnership(sessionId);
        if (session == null || StringUtils.isBlank(session.getUserId())) {
            return false;
        }
        if (StringUtils.equals(session.getUserId(), userId)) {
            return true;
        }
        if (session.getBindingId() == null) {
            return false;
        }
        ChannelBindingOwnershipPort port = channelBindingOwnershipPortProvider == null
                ? ChannelBindingOwnershipPort.deniesAll()
                : channelBindingOwnershipPortProvider.getIfAvailable(ChannelBindingOwnershipPort::deniesAll);
        return port.isOwner(session.getBindingId(), userId);
    }

    /**
     * 先由 requestId 定位 run 所属 session，再走同一套归属校验。
     *
     * @return 可读时返回轻量 run 摘要；不存在或非 owner 返回 {@code null}
     */
    private DialogueRun requireReadableRun(String userId, String requestId) {
        if (StringUtils.isAnyBlank(userId, requestId)) {
            return null;
        }
        DialogueRun run = executionLedgerReadRepository.queryRunSummaryByRequestId(requestId);
        return run != null && canReadSession(userId, run.getSessionId()) ? run : null;
    }

    /**
     * 兼容旧的 continuation run：旧逻辑可能用空 query 把 session 标题覆盖成“新对话”。
     * 查询时从同一 execution ledger 的首个非空 run query 恢复展示标题，不写回第二套事实。
     */
    private DialogueSessionView restoreSessionTitle(DialogueSessionView session) {
        if (session == null || SessionTitlePolicy.isMeaningful(session.getTitle())) {
            return session;
        }
        return applyRestoredTitle(session, resolveFirstNonBlankQuery(session.getSessionId()));
    }

    private List<DialogueSessionView> restoreSessionTitles(List<DialogueSessionView> sessions) {
        if (CollectionUtils.isEmpty(sessions)) {
            return sessions == null ? List.of() : sessions;
        }
        // 标题恢复按整页批量取首个非空 query，避免一页 N 个会话触发 N 次分页扫描。
        List<String> sessionIdsToRestore = new ArrayList<>();
        for (DialogueSessionView session : sessions) {
            if (session != null
                    && !SessionTitlePolicy.isMeaningful(session.getTitle())
                    && StringUtils.isNotBlank(session.getSessionId())) {
                sessionIdsToRestore.add(session.getSessionId());
            }
        }
        Map<String, String> firstQueries = sessionIdsToRestore.isEmpty()
                ? Map.of()
                : executionLedgerReadRepository.queryFirstNonBlankQueriesBySessionIds(sessionIdsToRestore);
        for (DialogueSessionView session : sessions) {
            if (session == null || SessionTitlePolicy.isMeaningful(session.getTitle())) {
                continue;
            }
            applyRestoredTitle(session, firstQueries.get(session.getSessionId()));
        }
        return sessions;
    }

    private DialogueSessionView applyRestoredTitle(DialogueSessionView session, String firstQuery) {
        if (StringUtils.isNotBlank(firstQuery)) {
            session.setTitle(SessionTitlePolicy.firstInputTitle(firstQuery));
            SessionTitleSource source = SessionTitleSource.fromCode(session.getTitleSource());
            session.setTitleSource(source == SessionTitleSource.DEFAULT
                    ? SessionTitleSource.FIRST_INPUT.code()
                    : source.code());
            if (StringUtils.isBlank(session.getLatestQueryText())) {
                session.setLatestQueryText(firstQuery);
            }
        }
        return session;
    }

    private String resolveFirstNonBlankQuery(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        int offset = 0;
        final int pageSize = ExecutionLedgerQueryService.DEFAULT_SESSION_RUN_PAGE_SIZE;
        while (true) {
            List<DialogueRunView> page = executionLedgerReadRepository.queryRunsBySessionId(
                    sessionId, offset, pageSize);
            if (CollectionUtils.isEmpty(page)) {
                return null;
            }
            for (DialogueRunView run : page) {
                if (run != null && StringUtils.isNotBlank(run.getQueryText())) {
                    return run.getQueryText();
                }
            }
            if (page.size() < pageSize) {
                return null;
            }
            offset += pageSize;
        }
    }

    private List<DialogueRunView> attachArtifactSummaries(List<DialogueRunView> runViews) {
        if (CollectionUtils.isEmpty(runViews)) {
            return runViews == null ? List.of() : runViews;
        }
        List<Long> runIds = runViews.stream()
                .map(DialogueRunView::getId)
                .filter(id -> id != null)
                .toList();
        if (runIds.isEmpty()) {
            return runViews;
        }
        // 批量按 run 查询 artifact，避免会话列表产生 N+1；没有 id 的视图保持原样。
        // 会话摘要列表只需要轻量文件概览，这里统一补到 run 视图上，
        // 避免 controller / UI 再额外扫 artifact 表做第二次拼装。
        Map<Long, List<ArtifactView>> artifactViewsByRunId = executionLedgerReadRepository
                .queryArtifactsByRunIdsWithSubagentFold(runIds).stream()
                // ArtifactRecord.runId 可空（直接请求产物挂在 requestId 上）；groupingBy 不接受 null key。
                .filter(artifact -> artifact != null && artifact.getRunId() != null)
                .collect(Collectors.groupingBy(
                        ArtifactRecord::getRunId,
                        LinkedHashMap::new,
                        Collectors.mapping(this::toArtifactView, Collectors.toCollection(ArrayList::new))));
        for (DialogueRunView runView : runViews) {
            runView.setArtifactSummaries(artifactViewsByRunId.getOrDefault(runView.getId(), List.of()));
        }
        return runViews;
    }

    private int normalizeLimit(int limit) {
        // 最近会话列表和最近 run 摘要统一走同一套 limit 归一规则，
        // 默认 20、上限 100，避免不同入口出现分页语义分叉。
        if (limit <= 0) {
            return 20;
        }
        return Math.min(limit, 100);
    }

    private int normalizeSessionRunLimit(int limit) {
        if (limit <= 0) {
            return ExecutionLedgerQueryService.DEFAULT_SESSION_RUN_PAGE_SIZE;
        }
        return Math.min(limit, ExecutionLedgerQueryService.MAX_SESSION_RUN_PAGE_SIZE);
    }

    private int normalizeRecentSessionPageSize(int limit) {
        if (limit <= 0) {
            return ExecutionLedgerQueryService.DEFAULT_RECENT_SESSION_PAGE_SIZE;
        }
        return Math.min(limit, ExecutionLedgerQueryService.MAX_RECENT_SESSION_PAGE_SIZE);
    }

    private int normalizeOffset(int offset) {
        return Math.max(offset, 0);
    }

    private DialogueRunView toRunView(DialogueRun run) {
        if (run == null) {
            return null;
        }
        return DialogueRunView.builder()
                .id(run.getId())
                .runUid(run.getRunUid())
                .requestId(run.getRequestId())
                .turnId(run.getTurnId())
                .sessionId(run.getSessionId())
                .userId(run.getUserId())
                .entryAgent(run.getEntryAgent())
                .triggerSource(run.getTriggerSource())
                .turnOrigin(run.getTurnOrigin())
                .turnOriginMetaJson(run.getTurnOriginMetaJson())
                .status(run.getStatus())
                .queryText(run.getQueryText())
                .finalSummaryText(run.getFinalSummaryText())
                .llmCallCount(run.getLlmCallCount())
                .toolCallCount(run.getToolCallCount())
                .artifactCount(run.getArtifactCount())
                .promptTokensTotal(run.getPromptTokensTotal())
                .completionTokensTotal(run.getCompletionTokensTotal())
                .totalTokensTotal(run.getTotalTokensTotal())
                .errorCode(run.getErrorCode())
                .errorMsg(run.getErrorMsg())
                .startedAt(run.getStartedAt())
                .finishedAt(run.getFinishedAt())
                .durationMs(run.getDurationMs())
                .createTime(run.getCreateTime())
                .build();
    }

    private List<LlmInvocationView> toLlmViews(List<LlmInvocation> invocations) {
        if (invocations == null) {
            return List.of();
        }
        List<LlmInvocationView> views = new ArrayList<>(invocations.size());
        for (LlmInvocation invocation : invocations) {
            views.add(LlmInvocationView.builder()
                    .id(invocation.getId())
                    .runId(invocation.getRunId())
                    .invocationSeq(invocation.getInvocationSeq())
                    .agentName(invocation.getAgentName())
                    .stepNo(invocation.getStepNo())
                    .callKind(invocation.getCallKind())
                    .streaming(invocation.getStreaming())
                    .modelName(invocation.getModelName())
                    .responseText(invocation.getResponseText())
                    .reasoningContent(invocation.getReasoningContent())
                    .toolCallCount(invocation.getToolCallCount())
                    .promptTokens(invocation.getPromptTokens())
                    .completionTokens(invocation.getCompletionTokens())
                    .totalTokens(invocation.getTotalTokens())
                    .cachedPromptTokens(invocation.getCachedPromptTokens())
                    .cacheWritePromptTokens(invocation.getCacheWritePromptTokens())
                    .promptTextTokens(invocation.getPromptTextTokens())
                    .promptAudioTokens(invocation.getPromptAudioTokens())
                    .promptImageTokens(invocation.getPromptImageTokens())
                    .completionTextTokens(invocation.getCompletionTextTokens())
                    .completionAudioTokens(invocation.getCompletionAudioTokens())
                    .reasoningTokens(invocation.getReasoningTokens())
                    .systemFingerprint(invocation.getSystemFingerprint())
                    .estTotalTokens(invocation.getEstTotalTokens())
                    .estSystemTokens(invocation.getEstSystemTokens())
                    .estMessageTokens(invocation.getEstMessageTokens())
                    .estToolTokens(invocation.getEstToolTokens())
                    .messageCount(invocation.getMessageCount())
                    .toolCount(invocation.getToolCount())
                    .cacheStatus(invocation.getCacheStatus())
                    .cacheRiskFlags(invocation.getCacheRiskFlags())
                    .finishReason(invocation.getFinishReason())
                    .status(invocation.getStatus())
                    .errorMsg(invocation.getErrorMsg())
                    .startedAt(invocation.getStartedAt())
                    .firstTokenAt(invocation.getFirstTokenAt())
                    .finishedAt(invocation.getFinishedAt())
                    .durationMs(invocation.getDurationMs())
                    .createTime(invocation.getCreateTime())
                    .build());
        }
        return views;
    }

    private List<ToolInvocationView> toToolViews(List<ToolInvocation> invocations,
                                                  String requestId,
                                                  String sessionId,
                                                  List<ArtifactRecord> artifacts) {
        if (invocations == null) {
            return List.of();
        }
        Map<Long, Integer> artifactCountByToolInvocationId = new LinkedHashMap<>();
        if (artifacts != null) {
            // artifact 数量从同一批查询结果聚合，避免为每个 tool invocation 再访问数据库。
            for (ArtifactRecord artifact : artifacts) {
                if (artifact == null || artifact.getToolInvocationId() == null) {
                    continue;
                }
                artifactCountByToolInvocationId.merge(artifact.getToolInvocationId(), 1, Integer::sum);
            }
        }
        List<ToolInvocationView> views = new ArrayList<>(invocations.size());
        for (ToolInvocation invocation : invocations) {
            views.add(toToolView(
                    invocation,
                    requestId,
                    sessionId,
                    artifactCountByToolInvocationId.getOrDefault(invocation.getId(), 0)
            ));
        }
        return views;
    }

    private List<ToolInvocationView> toToolViews(List<ToolInvocation> invocations,
                                                  Map<Long, DialogueRunView> runViewsById,
                                                  Map<Long, List<ArtifactView>> artifactsByRunId) {
        if (CollectionUtils.isEmpty(invocations)) {
            return List.of();
        }
        Map<Long, Integer> artifactCountByToolInvocationId = new LinkedHashMap<>();
        if (artifactsByRunId != null) {
            for (List<ArtifactView> artifacts : artifactsByRunId.values()) {
                if (artifacts == null) {
                    continue;
                }
                for (ArtifactView artifact : artifacts) {
                    if (artifact == null || artifact.getToolInvocationId() == null) {
                        continue;
                    }
                    artifactCountByToolInvocationId.merge(artifact.getToolInvocationId(), 1, Integer::sum);
                }
            }
        }
        List<ToolInvocationView> views = new ArrayList<>(invocations.size());
        for (ToolInvocation invocation : invocations) {
            DialogueRunView run = runViewsById.get(invocation.getRunId());
            views.add(toToolView(
                    invocation,
                    run == null ? null : run.getRequestId(),
                    run == null ? null : run.getSessionId(),
                    artifactCountByToolInvocationId.getOrDefault(invocation.getId(), 0)
            ));
        }
        return views;
    }

    private ToolInvocationView toToolView(ToolInvocation invocation,
                                           String requestId,
                                           String sessionId,
                                           int artifactCount) {
        return ToolInvocationView.builder()
                .id(invocation.getId())
                .runId(invocation.getRunId())
                .llmInvocationId(invocation.getLlmInvocationId())
                .requestId(requestId)
                .sessionId(sessionId)
                .toolCallId(invocation.getToolCallId())
                .parentToolCallId(invocation.getParentToolCallId())
                .subAgentId(invocation.getSubAgentId())
                .subAgentType(invocation.getSubAgentType())
                .subAgentDescription(invocation.getSubAgentDescription())
                .childSessionId(invocation.getChildSessionId())
                .childRequestId(invocation.getChildRequestId())
                .dispatchIndex(invocation.getDispatchIndex())
                .agentName(invocation.getAgentName())
                .stepNo(invocation.getStepNo())
                .toolName(invocation.getToolName())
                .toolProvider(invocation.getToolProvider())
                .inputJson(invocation.getInputJson())
                .modelContentJson(invocation.getModelContentJson())
                .toolResult(invocation.getToolResult())
                .status(invocation.getStatus())
                .errorMsg(invocation.getErrorMsg())
                .durationMs(invocation.getDurationMs())
                .artifactCount(artifactCount)
                .startedAt(invocation.getStartedAt())
                .finishedAt(invocation.getFinishedAt())
                .createTime(invocation.getCreateTime())
                .build();
    }

    private void enrichStructuredOutputs(List<ToolInvocationView> views, List<ArtifactView> artifacts) {
        if (CollectionUtils.isEmpty(views) || toolOutputReader == null) {
            return;
        }
        List<ToolInvocationView> richViews = views.stream()
                .filter(view -> view != null
                        && view.getId() != null
                        && ToolOutputNames.isPersistedTool(view.getToolName()))
                .toList();
        if (richViews.isEmpty()) {
            return;
        }
        Map<Long, ToolStructuredOutput> outputs = toolOutputReader.readByInvocationIds(richViews, artifacts);
        if (outputs == null || outputs.isEmpty()) {
            return;
        }
        for (ToolInvocationView view : richViews) {
            ToolStructuredOutput output = outputs.get(view.getId());
            if (output != null) {
                view.setStructuredOutput(output);
            }
        }
    }

    private Map<Long, List<ArtifactView>> resolveArtifactViews(List<DialogueRunView> runs, List<Long> runIds) {
        boolean summariesLoaded = true;
        for (DialogueRunView run : runs) {
            if (run != null && run.getId() != null && run.getArtifactSummaries() == null) {
                summariesLoaded = false;
                break;
            }
        }

        List<ArtifactView> artifacts;
        if (summariesLoaded) {
            artifacts = runs.stream()
                    .filter(run -> run != null && run.getArtifactSummaries() != null)
                    .flatMap(run -> run.getArtifactSummaries().stream())
                    .filter(artifact -> artifact != null)
                    .toList();
        } else {
            artifacts = toArtifactViews(executionLedgerReadRepository.queryArtifactsByRunIdsWithSubagentFold(runIds));
        }
        return artifacts.stream()
                .filter(artifact -> artifact.getRunId() != null)
                .collect(Collectors.groupingBy(
                        ArtifactView::getRunId,
                        LinkedHashMap::new,
                        Collectors.toCollection(ArrayList::new)
                ));
    }

    private List<ExecutionRunDetail> emptyRunDetails(List<DialogueRunView> runs) {
        List<ExecutionRunDetail> details = new ArrayList<>(runs.size());
        for (DialogueRunView run : runs) {
            details.add(emptyRunDetail(run));
        }
        return details;
    }

    private ExecutionRunDetail emptyRunDetail(DialogueRunView run) {
        return ExecutionRunDetail.builder()
                .run(run)
                .llmInvocations(List.of())
                .toolInvocations(List.of())
                .artifacts(run == null || run.getArtifactSummaries() == null
                        ? List.of()
                        : run.getArtifactSummaries())
                .contextEvents(List.of())
                .memoryEvents(List.of())
                .conversation(List.of())
                .conversationSource("unavailable")
                .build();
    }

    private List<ContextEventView> toContextEventViews(
            List<ContextCompactionEvent> events) {
        if (events == null) {
            return List.of();
        }
        List<ContextEventView> views = new ArrayList<>(events.size());
        for (ContextCompactionEvent event : events) {
            if (event != null) {
                views.add(toContextEventView(event));
            }
        }
        return views;
    }

    private ContextEventView toContextEventView(ContextCompactionEvent event) {
        String status = compactionStatus(event.getStatus());
        return ContextEventView.builder()
                .eventId(event.getCompactionId() == null
                        ? "compaction:unknown"
                        : "compaction:" + event.getCompactionId())
                .type("compaction")
                .sessionId(event.getSessionId())
                .triggerRequestId(event.getTriggerRequestId())
                .compactRequestId(event.getCompactRequestId())
                .status(status)
                .strategy(event.getStrategy())
                .beforeTokens(event.getTokensBefore())
                .afterTokens(event.getTokensAfter())
                .beforeMessageCount(null)
                .afterMessageCount(null)
                .thresholdTokens(event.getThresholdTokens())
                .summaryHash(hashText(event.getSummaryText()))
                .errorCode("failed".equals(status)
                        ? classifyCompactionError(event.getErrorMessage())
                        : null)
                .startedAt(null)
                // 审计行在压缩完成后写入，create_time 只能作为完成时间上界。
                .finishedAt(event.getCreateTime())
                .build();
    }

    private String compactionStatus(String status) {
        if (status == null) {
            return "unknown";
        }
        return switch (status) {
            case ContextCompactionEvent.STATUS_COMPLETED -> "success";
            case ContextCompactionEvent.STATUS_FAILED -> "failed";
            default -> "unknown";
        };
    }

    private String classifyCompactionError(String errorMessage) {
        if (StringUtils.isBlank(errorMessage)) {
            return "COMPACTION_FAILED_UNSPECIFIED";
        }
        String normalized = errorMessage.toLowerCase(Locale.ROOT);
        if (normalized.contains("circuit")) {
            return "COMPACTION_CIRCUIT_OPEN";
        }
        if (normalized.contains("timeout") || normalized.contains("timed out")) {
            return "COMPACTION_TIMEOUT";
        }
        if (normalized.contains("rate limit") || normalized.contains("429")) {
            return "COMPACTION_RATE_LIMITED";
        }
        if (normalized.contains("json")
                || normalized.contains("parse")
                || normalized.contains("malformed")) {
            return "COMPACTION_INVALID_RESPONSE";
        }
        if (normalized.contains("permission")
                || normalized.contains("unauthorized")
                || normalized.contains("forbidden")
                || normalized.contains("401")
                || normalized.contains("403")) {
            return "COMPACTION_PERMISSION_DENIED";
        }
        if (normalized.contains("token")
                || normalized.contains("context length")
                || normalized.contains("too long")) {
            return "COMPACTION_CONTEXT_LIMIT";
        }
        return "COMPACTION_FAILED";
    }

    private String hashText(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private List<MemoryEventView> toMemoryEventViews(
            List<LtmForkExecutionEvent> events) {
        if (events == null) {
            return List.of();
        }
        List<MemoryEventView> views = new ArrayList<>(events.size());
        for (LtmForkExecutionEvent event : events) {
            if (event != null) {
                views.add(toMemoryEventView(event));
            }
        }
        return views;
    }

    private MemoryEventView toMemoryEventView(LtmForkExecutionEvent event) {
        String status = memoryForkStatus(event.getStatus());
        return MemoryEventView.builder()
                .eventId(event.getId() == null
                        ? "memory-fork:unknown"
                        : "memory-fork:" + event.getId())
                .type("memory_fork")
                .sessionId(event.getSessionId())
                .triggerRequestId(event.getTriggerRequestId())
                .forkRequestId(event.getForkRequestId())
                .forkKind(event.getForkKind())
                .status(status)
                .skipReason(safeForkSkipReason(event.getSkipReason()))
                .ownerType(event.getOwnerType())
                .ownerHash(hashText(event.getOwnerId()))
                .userTurns(event.getUserTurns())
                .snapshotMessageCount(event.getSnapshotMessageCount())
                .maxSteps(event.getMaxSteps())
                .timeoutSeconds(event.getTimeoutSeconds())
                .durationMs(event.getDurationMs())
                .entriesBefore(event.getEntriesBefore())
                .entriesAfter(event.getEntriesAfter())
                .appliedCount(event.getAppliedCount())
                .errorCode(("failed".equals(status) || "timeout".equals(status))
                        ? classifyMemoryForkError(event.getErrorMessage())
                        : null)
                .startedAt(null)
                // 审计行在 fork 结束后写入，create_time 只能作为完成时间上界。
                .finishedAt(event.getCreateTime())
                .build();
    }

    private String memoryForkStatus(Integer status) {
        if (status == null) {
            return "unknown";
        }
        return switch (status) {
            case LtmForkExecutionEvent.STATUS_SUCCESS -> "success";
            case LtmForkExecutionEvent.STATUS_FAILED -> "failed";
            case LtmForkExecutionEvent.STATUS_SKIPPED -> "skipped";
            case LtmForkExecutionEvent.STATUS_TIMEOUT -> "timeout";
            default -> "unknown";
        };
    }

    private String safeForkSkipReason(String reason) {
        if (StringUtils.isBlank(reason)) {
            return null;
        }
        String normalized = reason.trim();
        return switch (normalized) {
            case "disabled", "empty-messages", "nested-fork", "null-owner",
                    "duplicate-request", "session-in-flight", "min-turns",
                    "store-null", "deps-null", "in-flight", "executor-error",
                    "executor-rejected", "deps-or-store-or-owner-null",
                    "parity-null", "blank-directive" -> normalized;
            default -> "other";
        };
    }

    private String classifyMemoryForkError(String errorMessage) {
        if (StringUtils.isBlank(errorMessage)) {
            return "MEMORY_FORK_FAILED_UNSPECIFIED";
        }
        String normalized = errorMessage.toLowerCase(Locale.ROOT);
        if (normalized.contains("timeout") || normalized.contains("timed out")) {
            return "MEMORY_FORK_TIMEOUT";
        }
        if (normalized.contains("rate limit") || normalized.contains("429")) {
            return "MEMORY_FORK_RATE_LIMITED";
        }
        if (normalized.contains("json")
                || normalized.contains("parse")
                || normalized.contains("malformed")) {
            return "MEMORY_FORK_INVALID_RESPONSE";
        }
        if (normalized.contains("permission")
                || normalized.contains("unauthorized")
                || normalized.contains("forbidden")
                || normalized.contains("401")
                || normalized.contains("403")) {
            return "MEMORY_FORK_PERMISSION_DENIED";
        }
        if (normalized.contains("database")
                || normalized.contains("sql")
                || normalized.contains("store")) {
            return "MEMORY_FORK_STORE_ERROR";
        }
        if (normalized.contains("token")
                || normalized.contains("context length")
                || normalized.contains("too long")) {
            return "MEMORY_FORK_CONTEXT_LIMIT";
        }
        return "MEMORY_FORK_FAILED";
    }

    private ConversationData loadConversation(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return ConversationData.unavailable();
        }
        try {
            List<ContextConversationRow> rows =
                    executionLedgerReadRepository.queryConversationBySessionId(sessionId);
            return rows == null
                    ? ConversationData.unavailable()
                    : new ConversationData("context_chain", toConversationViews(rows));
        } catch (RuntimeException e) {
            log.warn("load context-chain conversation failed sessionId={}: {}",
                    sessionId, e.toString());
            return ConversationData.unavailable();
        }
    }

    private Map<String, ConversationData> loadConversations(List<String> sessionIds) {
        if (CollectionUtils.isEmpty(sessionIds)) {
            return Map.of();
        }
        try {
            List<ContextConversationRow> rows =
                    executionLedgerReadRepository.queryConversationBySessionIds(sessionIds);
            if (rows == null) {
                return unavailableConversations(sessionIds);
            }
            Map<String, List<ContextConversationRow>> rowsBySessionId =
                    rows.stream()
                            .filter(row -> row != null && row.getSessionId() != null)
                            .collect(Collectors.groupingBy(
                                    ContextConversationRow::getSessionId,
                                    LinkedHashMap::new,
                                    Collectors.toCollection(ArrayList::new)
                            ));
            Map<String, ConversationData> conversations = new LinkedHashMap<>();
            for (String sessionId : sessionIds) {
                conversations.put(sessionId, new ConversationData(
                        "context_chain",
                        toConversationViews(rowsBySessionId.getOrDefault(
                                sessionId, List.of()))
                ));
            }
            return conversations;
        } catch (RuntimeException e) {
            log.warn("load context-chain conversations failed sessionCount={}: {}",
                    sessionIds.size(), e.toString());
            return unavailableConversations(sessionIds);
        }
    }

    private Map<String, ConversationData> unavailableConversations(List<String> sessionIds) {
        Map<String, ConversationData> conversations = new LinkedHashMap<>();
        for (String sessionId : sessionIds) {
            conversations.put(sessionId, ConversationData.unavailable());
        }
        return conversations;
    }

    private static Long parseLongOrNull(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private List<ConversationMessageView> toConversationViews(
            List<ContextConversationRow> rows) {
        if (rows == null) {
            return List.of();
        }
        List<ConversationMessageView> views = new ArrayList<>(rows.size());
        for (ContextConversationRow row : rows) {
            if (row == null) {
                continue;
            }
            applyVariant(row);
            views.add(ConversationMessageView.builder()
                    .messageId(row.getMessageId() == null
                            ? "unknown"
                            : String.valueOf(row.getMessageId()))
                    .conversationId(row.getSessionId())
                    .turnId(null)
                    .turnIndex(null)
                    .requestId(row.getRequestId())
                    .runId(parseLongOrNull(row.getRunId()))
                    .seqNo(row.getSeq() == null ? null : row.getSeq().intValue())
                    .role(row.getRole())
                    .actor(row.getRole())
                    .content(StringUtils.defaultString(row.getContent()))
                    .toolCallId(row.getToolCallId())
                    .toolCallsJson(row.getToolCallsJson())
                    .messageKind(row.getMessageKind())
                    .visibility(row.getVisibility())
                    .tokenEstimate(row.getTokenEstimate())
                    .timestamp(row.getCreateTime())
                    .build());
        }
        return views;
    }

    /** variant_json 里的原始 kind/visibility/tool 字段覆盖 runtime 口径。 */
    private static void applyVariant(ContextConversationRow row) {
        if (row.getVariantJson() == null || row.getVariantJson().isBlank()) {
            return;
        }
        try {
            com.alibaba.fastjson.JSONObject variant =
                    com.alibaba.fastjson.JSON.parseObject(row.getVariantJson());
            if (variant == null) {
                return;
            }
            if (variant.getString("toolCallId") != null) {
                row.setToolCallId(variant.getString("toolCallId"));
            }
            if (variant.getString("toolCallsJson") != null) {
                row.setToolCallsJson(variant.getString("toolCallsJson"));
            }
            if (variant.getString("messageKind") != null) {
                row.setMessageKind(variant.getString("messageKind"));
            }
            if (variant.getString("visibility") != null) {
                row.setVisibility(variant.getString("visibility"));
            }
            if (variant.containsKey("microContent")) {
                row.setContent(variant.getString("microContent"));
            }
        } catch (Exception ignored) {
            // variant 解析失败时保留 runtime 口径，不阻断回放。
        }
    }

    private record ConversationData(String source, List<ConversationMessageView> messages) {
        private static ConversationData unavailable() {
            return new ConversationData("unavailable", List.of());
        }
    }

    private List<ArtifactView> toArtifactViews(List<ArtifactRecord> artifacts) {
        if (artifacts == null) {
            return List.of();
        }
        List<ArtifactView> views = new ArrayList<>(artifacts.size());
        for (ArtifactRecord artifact : artifacts) {
            views.add(toArtifactView(artifact));
        }
        return views;
    }

    private ArtifactView toArtifactView(ArtifactRecord artifact) {
        return ArtifactView.builder()
                .id(artifact.getId())
                .runId(artifact.getRunId())
                .requestId(artifact.getRequestId())
                .toolInvocationId(artifact.getToolInvocationId())
                .toolCallId(artifact.getToolCallId())
                .artifactRole(artifact.getArtifactRole())
                .visibility(artifact.getVisibility())
                .sourceType(artifact.getSourceType())
                .sourceName(artifact.getSourceName())
                .fileName(artifact.getFileName())
                .storageKey(artifact.getStorageKey())
                .downloadUrl(artifact.getDownloadUrl())
                .previewUrl(artifact.getPreviewUrl())
                .mimeType(artifact.getMimeType())
                .fileSize(artifact.getFileSize())
                .fileHash(artifact.getFileHash())
                .metadataJson(artifact.getMetadataJson())
                .createTime(artifact.getCreateTime())
                .build();
    }
}
