package org.wwz.ai.infrastructure.cute.service.impl;

import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.memory.ContextChainMessage;
import org.wwz.ai.domain.agent.memory.ContextCompactionEvent;
import org.wwz.ai.domain.agent.memory.ContextCompactor;
import org.wwz.ai.domain.agent.memory.ContextMessageProjector;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.TokenCounter;
import org.wwz.ai.infrastructure.dao.cute.IContextChainDao;
import org.wwz.ai.infrastructure.dao.cute.IContextCompactionDao;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 上下文链持久化适配器（spec 034 第 2 批）。
 *
 * <p>装配：agent_context_items 范围读 + runtime_messages 批量 join，
 * active compaction 决定 head/摘要/tail，禁止逐条查询。
 * 追加：正文写 runtime_messages、顺序与变体写 agent_context_items，
 * seq 由 agent_runtime_state 行锁串行分配。
 * 压缩：只写 agent_compactions 检查点（摘要 + 被替代范围），
 * microcompact 改写落 variant_json，不复制 head/tail 正文、无 INVALID 代际。</p>
 */
@Slf4j
@Service
public class SessionContextChainServiceImpl implements SessionContextChainService {

    private final IContextChainDao contextChainDao;
    private final IContextCompactionDao contextCompactionDao;
    private final ILlmInvocationLedgerDao llmInvocationLedgerDao;
    private final ContextMessageProjector projector = new ContextMessageProjector();
    private final ContextCompactor compactor = new ContextCompactor();
    private final TokenCounter tokenCounter = new TokenCounter();

    public SessionContextChainServiceImpl(IContextChainDao contextChainDao,
                                          IContextCompactionDao contextCompactionDao,
                                          ILlmInvocationLedgerDao llmInvocationLedgerDao) {
        this.contextChainDao = contextChainDao;
        this.contextCompactionDao = contextCompactionDao;
        this.llmInvocationLedgerDao = llmInvocationLedgerDao;
    }

    private record Identity(String agentId, String ownerUserId) {
    }

    private Identity identityOf(String sessionId) {
        if (contextChainDao == null || StringUtils.isBlank(sessionId)) {
            return null;
        }
        Map<String, Object> row = contextChainDao.queryAgentIdentity(sessionId);
        if (row == null || row.get("agentId") == null) {
            return null;
        }
        String owner = validOwner(row.get("ownerUserId"));
        if (owner == null) {
            // FR-012：归属不明（空或历史 'unknown' 兜底）默认不可见，fail-closed。
            return null;
        }
        return new Identity(String.valueOf(row.get("agentId")), owner);
    }

    /** 合法 owner：非空且不是历史 'unknown' 兜底值，否则归属不明。 */
    private static String validOwner(Object raw) {
        if (raw == null) {
            return null;
        }
        String owner = String.valueOf(raw).trim();
        return owner.isEmpty() || "unknown".equals(owner) ? null : owner;
    }

    /** 追加路径用：身份缺失时按 sessions 行补建，无会话或归属不明 fail-closed。 */
    private Identity ensureIdentity(String sessionId) {
        Identity identity = identityOf(sessionId);
        if (identity != null || contextChainDao == null || StringUtils.isBlank(sessionId)) {
            return identity;
        }
        Map<String, Object> session = contextChainDao.querySessionOwner(sessionId);
        if (session == null) {
            return null;
        }
        String owner = validOwner(session.get("ownerUserId"));
        if (owner == null) {
            // 归属不明不补建身份、不以 'unknown' 继续读写（FR-012）。
            return null;
        }
        String root = session.get("rootSessionId") == null
                ? sessionId : String.valueOf(session.get("rootSessionId"));
        String kind = "conversation".equals(String.valueOf(session.get("sessionKind")))
                ? "main" : "unknown";
        String agentId = UUID.nameUUIDFromBytes(
                ("agent:" + sessionId).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        contextChainDao.insertAgentIdentityIfAbsent(agentId, owner, sessionId, root, kind);
        return identityOf(sessionId);
    }

    @Override
    public List<Message> loadReadyMessages(String sessionId, String currentRequestId) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        try {
            Identity identity = identityOf(sessionId);
            if (identity == null) {
                return List.of();
            }
            ContextCompactionEvent active = contextCompactionDao == null ? null
                    : contextCompactionDao.queryActiveCompaction(identity.agentId(), identity.ownerUserId());
            List<ContextChainMessage> rows = contextChainDao.selectAssemblyRows(
                    identity.agentId(), identity.ownerUserId(),
                    active == null ? null : active.getReplacedFirstSeq(),
                    active == null ? null : active.getFirstKeptSeq(),
                    currentRequestId);
            List<Message> all = assemble(rows, active);
            try {
                applyProviderContinuationState(all);
            } catch (Exception e) {
                log.warn("loadReadyMessages provider-state hydrate failed sessionId={}", sessionId, e);
            }
            return all;
        } catch (Exception e) {
            log.warn("loadReadyMessages failed sessionId={}", sessionId, e);
            return List.of();
        }
    }

    /** head 行 + 摘要消息 + tail 行；摘要角色与压缩组装口径一致（USER handoff）。 */
    List<Message> assemble(List<ContextChainMessage> rows, ContextCompactionEvent active) {
        if (rows == null || rows.isEmpty()) {
            if (active != null && StringUtils.isNotBlank(active.getSummaryText())) {
                return List.of(summaryMessage(active));
            }
            return List.of();
        }
        if (active == null || StringUtils.isBlank(active.getSummaryText())) {
            return projector.hydrate(rows);
        }
        List<ContextChainMessage> head = new ArrayList<>();
        List<ContextChainMessage> tail = new ArrayList<>();
        for (ContextChainMessage row : rows) {
            if (row.getSeq() != null && row.getSeq() < active.getReplacedFirstSeq()) {
                head.add(row);
            } else {
                tail.add(row);
            }
        }
        List<Message> all = new ArrayList<>(projector.hydrate(head));
        all.add(summaryMessage(active));
        all.addAll(projector.hydrate(tail));
        return all;
    }

    private Message summaryMessage(ContextCompactionEvent active) {
        Message message = Message.userMessage(active.getSummaryText(), null);
        message.setOriginMessageKey("compaction:" + active.getCompactionId());
        return message;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean appendTurnMessages(String sessionId,
                                      String requestId,
                                      Long runId,
                                      String entryAgent,
                                      List<Message> messages) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(requestId)) {
            return false;
        }
        if (messages == null || messages.isEmpty()) {
            return true;
        }
        try {
            Identity identity = ensureIdentity(sessionId);
            if (identity == null) {
                log.warn("appendTurnMessages skipped: no agent identity sessionId={}", sessionId);
                return false;
            }
            contextChainDao.insertRuntimeStateIfAbsent(identity.agentId(), identity.ownerUserId());
            Long current = contextChainDao.lockCurrentContextSeq(identity.agentId());
            long seq = current == null ? 0 : current;
            List<ContextChainMessage> rows = projector.project(
                    messages, sessionId, requestId, runId, seq);
            if (rows.isEmpty()) {
                return true;
            }
            // 追加重试去重：同一 origin 已落库则跳过，不再分配新 seq 复制一行。
            java.util.Set<String> existingOrigins = new java.util.HashSet<>();
            List<String> existing = contextChainDao.selectOriginKeysByRequest(
                    identity.agentId(), identity.ownerUserId(), requestId);
            if (existing != null) {
                existingOrigins.addAll(existing);
            }
            rows.removeIf(row -> existingOrigins.contains(row.getOriginMessageKey()));
            if (rows.isEmpty()) {
                return true;
            }
            String latestUserMessageId = null;
            for (ContextChainMessage row : rows) {
                seq++;
                String messageId = UUID.nameUUIDFromBytes(
                        (identity.agentId() + ":" + row.getOriginMessageKey())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                int tokenEstimate = estimateTokens(row);
                contextChainDao.insertRuntimeMessage(messageId, identity.ownerUserId(), sessionId,
                        identity.agentId(), requestId, row.getRunId(),
                        row.getRole().toLowerCase(java.util.Locale.ROOT),
                        ContextMessageProjector.runtimeMessageKind(row.getMessageKind()),
                        row.getContent(), row.getContentBlocksJson(),
                        "final_summary".equals(row.getMessageKind()) ? 1 : 0,
                        ContextMessageProjector.runtimeVisibility(row.getVisibility()));
                contextChainDao.insertContextItem(UUID.randomUUID().toString(), identity.ownerUserId(),
                        sessionId, identity.agentId(), seq, row.getItemKind(), requestId, row.getRunId(),
                        messageId, row.getRole().toLowerCase(java.util.Locale.ROOT), null,
                        ContextMessageProjector.runtimeVisibility(row.getVisibility()),
                        row.getVariantJson(), tokenEstimate, row.getToolCallId());
                if ("USER".equals(row.getRole())) {
                    latestUserMessageId = messageId;
                }
            }
            contextChainDao.advanceRuntimeState(identity.agentId(), seq, latestUserMessageId);
            refreshResumeProjection(identity, sessionId, seq);
            return true;
        } catch (Exception e) {
            log.warn("appendTurnMessages failed sessionId={} requestId={}", sessionId, requestId, e);
            org.springframework.transaction.interceptor.TransactionAspectSupport
                    .currentTransactionStatus().setRollbackOnly();
            return false;
        }
    }

    private int estimateTokens(ContextChainMessage row) {
        if (row.getContent() == null) {
            return 0;
        }
        return tokenCounter.estimateTokens(row.getContent());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markFinalReply(String sessionId, String requestId, String finalText) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(finalText)) {
            return;
        }
        Identity identity = identityOf(sessionId);
        if (identity == null) {
            return;
        }
        contextChainDao.markFinalReply(identity.ownerUserId(), sessionId,
                StringUtils.isBlank(requestId) ? null : requestId, finalText);
    }

    @Override
    public boolean hasMessagesForRun(Long runId) {
        if (runId == null || contextChainDao == null) {
            return false;
        }
        try {
            return contextChainDao.countByRunId(String.valueOf(runId)) > 0;
        } catch (Exception e) {
            log.warn("hasMessagesForRun failed runId={}", runId, e);
            return false;
        }
    }

    /**
     * 检查点范围对账：把压缩结果与已落库可见链按 origin 锚点（兜底 role+toolCallId/正文顺序匹配）
     * 对齐，head 为摘要前保留行、tail 为摘要后保留行，被替代范围为两者之间。
     * 未落库的本轮消息不进范围：保留的随后追加在 first_kept 之后自然可见，
     * 丢弃的不会再被追加。micro 改写（正文变化的保留行）落 variant_json。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public String applyCompaction(String sessionId,
                                  String triggerRequestId,
                                  String compactRequestId,
                                  List<Message> original,
                                  List<Message> result,
                                  String strategy,
                                  int tokensBefore,
                                  int tokensAfter,
                                  int thresholdTokens,
                                  String modelName,
                                  String errorMessage) {
        Identity identity = identityOf(sessionId);
        if (identity == null || result == null || result.isEmpty()) {
            return null;
        }
        if (contextCompactionDao.queryByCompactRequestId(compactRequestId) != null) {
            return compactRequestId;
        }
        ContextCompactionEvent active = contextCompactionDao.queryActiveCompaction(
                identity.agentId(), identity.ownerUserId());
        List<ContextChainMessage> visible = contextChainDao.selectAssemblyRows(
                identity.agentId(), identity.ownerUserId(),
                active == null ? null : active.getReplacedFirstSeq(),
                active == null ? null : active.getFirstKeptSeq(),
                null);
        Match match = matchResult(visible, result);
        // micro 改写落 variant（保留行正文被清/截断）
        for (Map.Entry<ContextChainMessage, Message> entry : match.keptByRow().entrySet()) {
            ContextChainMessage row = entry.getKey();
            Message message = entry.getValue();
            if (message.getContent() != null && !message.getContent().equals(row.getContent())) {
                String variant = ContextMessageProjector.buildVariantJson(
                        row, message.getContent(), message.getModelContent() == null);
                contextChainDao.updateVariantJson(row.getContextItemId(), identity.ownerUserId(), variant);
            }
        }
        boolean hasSummary = match.summary() != null;
        boolean droppedVisible = match.droppedCount() > 0;
        if (!hasSummary && !droppedVisible) {
            // 纯 micro：只更新 variant，不建检查点、不动 active 指针。
            return compactRequestId;
        }
        long currentSeq = visible.isEmpty() ? 0
                : visible.stream().mapToLong(r -> r.getSeq() == null ? 0 : r.getSeq()).max().orElse(0);
        long firstKeptSeq = match.firstTailSeq() != null ? match.firstTailSeq() : currentSeq + 1;
        long replacedFirstSeq;
        if (match.lastHeadSeq() != null) {
            replacedFirstSeq = match.lastHeadSeq() + 1;
        } else if (active != null) {
            replacedFirstSeq = active.getReplacedFirstSeq();
        } else if (!visible.isEmpty()) {
            replacedFirstSeq = visible.get(0).getSeq();
        } else {
            replacedFirstSeq = firstKeptSeq;
        }
        long replacedLastSeq = firstKeptSeq - 1;
        String summaryText = hasSummary ? match.summary().getContent() : "";
        String compactionId = UUID.randomUUID().toString();
        contextChainDao.insertRuntimeStateIfAbsent(identity.agentId(), identity.ownerUserId());
        contextCompactionDao.insertCompaction(compactionId, identity.ownerUserId(), sessionId,
                identity.agentId(), summaryText, strategy, ContextCompactionEvent.STATUS_COMPLETED,
                replacedFirstSeq, replacedLastSeq, firstKeptSeq,
                active == null ? null : active.getCompactionId(),
                tokensBefore, tokensAfter, thresholdTokens,
                triggerRequestId, compactRequestId, modelName, errorMessage);
        contextCompactionDao.setActiveCompaction(identity.agentId(), compactionId);
        refreshResumeProjection(identity, sessionId, currentSeq);
        log.info("applyCompaction sessionId={} strategy={} replaced=[{},{}] firstKept={} tokens {}->{}",
                sessionId, strategy, replacedFirstSeq, replacedLastSeq, firstKeptSeq,
                tokensBefore, tokensAfter);
        return compactRequestId;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recordCompactionFailure(String sessionId,
                                        String triggerRequestId,
                                        String strategy,
                                        int tokensBefore,
                                        int thresholdTokens,
                                        String errorMessage) {
        try {
            Identity identity = identityOf(sessionId);
            if (identity == null) {
                return;
            }
            ContextCompactionEvent active = contextCompactionDao.queryActiveCompaction(
                    identity.agentId(), identity.ownerUserId());
            long firstKept = active == null ? 1 : active.getFirstKeptSeq();
            contextCompactionDao.insertCompaction(UUID.randomUUID().toString(), identity.ownerUserId(),
                    sessionId, identity.agentId(), "", strategy, ContextCompactionEvent.STATUS_FAILED,
                    firstKept, firstKept - 1, firstKept,
                    active == null ? null : active.getCompactionId(),
                    tokensBefore, tokensBefore, thresholdTokens,
                    triggerRequestId, "compact-failed-" + UUID.randomUUID(), null,
                    StringUtils.left(errorMessage, 1000));
        } catch (Exception e) {
            log.warn("recordCompactionFailure failed sessionId={}", sessionId, e);
        }
    }

    private record Match(Message summary,
                         Map<ContextChainMessage, Message> keptByRow,
                         Long lastHeadSeq,
                         Long firstTailSeq,
                         int droppedCount) {
    }

    private Match matchResult(List<ContextChainMessage> visible, List<Message> result) {
        Map<String, ContextChainMessage> byOrigin = new HashMap<>();
        for (ContextChainMessage row : visible) {
            if (StringUtils.isNotBlank(row.getOriginMessageKey())) {
                byOrigin.putIfAbsent(row.getOriginMessageKey(), row);
            }
        }
        Message summary = null;
        int summaryIndex = -1;
        Map<ContextChainMessage, Message> kept = new LinkedHashMap<>();
        Map<ContextChainMessage, Integer> keptIndex = new HashMap<>();
        int cursor = 0;
        for (int i = 0; i < result.size(); i++) {
            Message message = result.get(i);
            if (message == null) {
                continue;
            }
            if (summary == null && compactor.isCompactSummaryMessage(message)) {
                summary = message;
                summaryIndex = i;
                continue;
            }
            ContextChainMessage row = null;
            if (StringUtils.isNotBlank(message.getOriginMessageKey())) {
                row = byOrigin.get(message.getOriginMessageKey());
            }
            if (row == null) {
                // 顺序兜底：从 cursor 起找 role 一致且 toolCallId/正文一致的行
                for (int j = cursor; j < visible.size(); j++) {
                    ContextChainMessage candidate = visible.get(j);
                    if (kept.containsKey(candidate)) {
                        continue;
                    }
                    if (!StringUtils.equalsIgnoreCase(candidate.getRole(),
                            message.getRole() == null ? null : message.getRole().name())) {
                        continue;
                    }
                    boolean sameTool = StringUtils.isNotBlank(message.getToolCallId())
                            && message.getToolCallId().equals(candidate.getToolCallId());
                    boolean sameContent = message.getContent() != null
                            && message.getContent().equals(candidate.getContent());
                    if (sameTool || sameContent) {
                        row = candidate;
                        cursor = j + 1;
                        break;
                    }
                }
            }
            if (row != null && !kept.containsKey(row)) {
                kept.put(row, message);
                keptIndex.put(row, i);
            }
        }
        Long lastHeadSeq = null;
        Long firstTailSeq = null;
        for (Map.Entry<ContextChainMessage, Integer> entry : keptIndex.entrySet()) {
            long seq = entry.getKey().getSeq() == null ? 0 : entry.getKey().getSeq();
            if (summaryIndex >= 0 && entry.getValue() < summaryIndex) {
                lastHeadSeq = lastHeadSeq == null ? seq : Math.max(lastHeadSeq, seq);
            } else {
                firstTailSeq = firstTailSeq == null ? seq : Math.min(firstTailSeq, seq);
            }
        }
        int dropped = 0;
        for (ContextChainMessage row : visible) {
            if (!kept.containsKey(row)) {
                dropped++;
            }
        }
        return new Match(summary, kept, lastHeadSeq, firstTailSeq, dropped);
    }

    private void refreshResumeProjection(Identity identity, String sessionId, long currentSeq) {
        try {
            ContextCompactionEvent active = contextCompactionDao == null ? null
                    : contextCompactionDao.queryActiveCompaction(identity.agentId(), identity.ownerUserId());
            JSONObject projection = new JSONObject(true);
            projection.put("sessionId", sessionId);
            projection.put("currentContextSeq", currentSeq);
            projection.put("activeCompactionId", active == null ? null : active.getCompactionId());
            projection.put("firstKeptSeq", active == null ? null : active.getFirstKeptSeq());
            // last_event_seq 由 SQL 取会话单一 SSE 时钟水位真推进，不再恒 0。
            contextChainDao.upsertResumeProjection(identity.agentId(), identity.ownerUserId(),
                    projection.toJSONString(), 0L);
        } catch (Exception e) {
            // 派生失败不吞：进 outbox pending 由重试任务收口，超次进 dead。
            log.warn("refreshResumeProjection failed, enqueue retry sessionId={}", sessionId, e);
            try {
                contextChainDao.insertDerivedOutbox(UUID.randomUUID().toString(),
                        identity.ownerUserId(), "resume_projection",
                        "{\"sessionId\":\"" + sessionId + "\"}");
            } catch (Exception enqueueFailure) {
                log.error("resume projection retry enqueue failed sessionId={}",
                        sessionId, enqueueFailure);
            }
        }
    }

    @Override
    public void refreshResumeProjection(String sessionId) {
        Identity identity = identityOf(sessionId);
        if (identity == null) {
            throw new IllegalStateException("no agent identity for session " + sessionId);
        }
        Long current = contextChainDao.lockCurrentContextSeq(identity.agentId());
        refreshResumeProjection(identity, sessionId, current == null ? 0L : current);
        ContextResumeProjection loaded = loadResumeProjection(sessionId);
        if (loaded == null) {
            throw new IllegalStateException("resume projection missing after refresh " + sessionId);
        }
    }

    @Override
    public ContextResumeProjection loadResumeProjection(String sessionId) {
        try {
            Map<String, Object> row = contextChainDao.queryResumeProjection(sessionId);
            if (row == null) {
                return null;
            }
            long seq = row.get("currentContextSeq") instanceof Number n ? n.longValue() : 0L;
            long eventSeq = row.get("lastEventSeq") instanceof Number n ? n.longValue() : 0L;
            String active = row.get("activeCompactionId") == null
                    ? null : String.valueOf(row.get("activeCompactionId"));
            return new ContextResumeProjection(seq, active, eventSeq);
        } catch (Exception e) {
            log.warn("loadResumeProjection failed sessionId={}", sessionId, e);
            return null;
        }
    }

    /**
     * Responses 隐藏续接状态按 LLM invocation 保存；上下文链只保留
     * {@code llm:<invocationId>} 锚点，hydrate 时批量补回（第 3 批迁 provider state 表）。
     */
    private void applyProviderContinuationState(List<Message> messages) {
        if (llmInvocationLedgerDao == null || messages == null || messages.isEmpty()) {
            return;
        }
        Map<Long, Boolean> invocationIds = new LinkedHashMap<>();
        for (Message message : messages) {
            Long invocationId = invocationId(message == null ? null : message.getOriginMessageKey());
            if (invocationId != null) {
                invocationIds.put(invocationId, Boolean.TRUE);
            }
        }
        if (invocationIds.isEmpty()) {
            return;
        }
        List<LlmInvocation> states = llmInvocationLedgerDao.queryProviderStatesByIds(
                new ArrayList<>(invocationIds.keySet()));
        if (states == null || states.isEmpty()) {
            return;
        }
        Map<String, String> byOriginKey = new HashMap<>();
        for (LlmInvocation state : states) {
            if (state != null && state.getId() != null && StringUtils.isNotBlank(state.getProviderStateJson())) {
                byOriginKey.put("llm:" + state.getId(), state.getProviderStateJson());
            }
        }
        for (Message message : messages) {
            if (message == null || StringUtils.isBlank(message.getOriginMessageKey())) {
                continue;
            }
            String state = byOriginKey.get(message.getOriginMessageKey());
            if (state != null) {
                message.setProviderStateJson(state);
            }
        }
    }

    private Long invocationId(String originMessageKey) {
        if (StringUtils.isBlank(originMessageKey) || !originMessageKey.startsWith("llm:")) {
            return null;
        }
        try {
            return Long.valueOf(originMessageKey.substring("llm:".length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
