package org.wwz.ai.infrastructure.cute.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.memory.SessionWorkingMemoryService;
import org.wwz.ai.domain.agent.memory.WorkingMemoryMessage;
import org.wwz.ai.domain.agent.memory.WorkingMemoryProjector;
import org.wwz.ai.domain.agent.memory.WorkingMemoryScopes;
import org.wwz.ai.domain.agent.memory.WorkingMemoryTurn;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.llm.TokenCounter;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryMessageDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryTurnDao;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 会话工作记忆的持久化适配器。
 *
 * <p>服务以 turn 为父记录、message 为子记录，将运行时消息投影到可重建的 ready
 * 工作记忆。读写键为 {@code sessionId + memoryScope}（main 与 sub:{agentId} 隔离）。
 * 普通回合采用幂等追加；压缩不会改写旧消息，而是使旧 ready 投影失效并
 * 追加 compaction turn，从而保留 append-only 历史并维护提示词缓存前缀稳定性。</p>
 *
 * <p>读取失败按 best-effort 返回空列表，避免记忆存储故障阻断主 Agent 请求；写入
 * 失败同样只记录日志，主执行链路不依赖记忆投影的成功。</p>
 */
@Slf4j
@Service
public class SessionWorkingMemoryServiceImpl implements SessionWorkingMemoryService {

    private final IWorkingMemoryTurnDao workingMemoryTurnDao;
    private final IWorkingMemoryMessageDao workingMemoryMessageDao;
    private final ILlmInvocationLedgerDao llmInvocationLedgerDao;
    private final WorkingMemoryProjector projector = new WorkingMemoryProjector();
    private final TokenCounter tokenCounter = new TokenCounter();

    public SessionWorkingMemoryServiceImpl(IWorkingMemoryTurnDao workingMemoryTurnDao,
                                           IWorkingMemoryMessageDao workingMemoryMessageDao,
                                           ILlmInvocationLedgerDao llmInvocationLedgerDao) {
        this.workingMemoryTurnDao = workingMemoryTurnDao;
        this.workingMemoryMessageDao = workingMemoryMessageDao;
        this.llmInvocationLedgerDao = llmInvocationLedgerDao;
    }

    @Override
    public List<Message> loadReadyMessages(String sessionId, String memoryScope, String currentRequestId) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        String scope = WorkingMemoryScopes.normalize(memoryScope);
        try {
            List<WorkingMemoryTurn> turns = workingMemoryTurnDao.selectReadyBySessionIdAndScope(sessionId, scope);
            if (turns == null || turns.isEmpty()) {
                return List.of();
            }
            List<WorkingMemoryTurn> filtered = turns.stream()
                    .filter(t -> t != null && t.getId() != null)
                    .filter(t -> !StringUtils.equals(t.getRequestId(), currentRequestId))
                    .toList();
            if (filtered.isEmpty()) {
                return List.of();
            }
            List<Long> turnIds = filtered.stream().map(WorkingMemoryTurn::getId).toList();
            List<WorkingMemoryMessage> rows = workingMemoryMessageDao.selectByTurnIds(turnIds);
            if (rows == null || rows.isEmpty()) {
                return List.of();
            }
            Map<Long, List<WorkingMemoryMessage>> byTurn = rows.stream()
                    .collect(Collectors.groupingBy(WorkingMemoryMessage::getTurnId, LinkedHashMap::new, Collectors.toCollection(ArrayList::new)));

            List<Message> all = new ArrayList<>();
            for (WorkingMemoryTurn turn : filtered) {
                List<WorkingMemoryMessage> turnRows = byTurn.getOrDefault(turn.getId(), List.of());
                List<Message> msgs = projector.hydrate(turnRows);
                if (!msgs.isEmpty()) {
                    all.addAll(msgs);
                }
            }
            // 续接状态是附属信息：它的查询失败只能丢这一层，不能连带清空整段历史。
            try {
                applyProviderContinuationState(all);
            } catch (Exception e) {
                log.warn("loadReadyMessages provider-state hydrate failed sessionId={} scope={}",
                        sessionId, scope, e);
            }
            return all;
        } catch (Exception e) {
            log.warn("loadReadyMessages failed sessionId={} scope={}", sessionId, scope, e);
            return List.of();
        }
    }

    @Override
    public boolean persistTurn(String sessionId,
                               String memoryScope,
                               String requestId,
                               Long runId,
                               String entryAgent,
                               List<Message> turnMessages) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(requestId)) {
            return false;
        }
        if (turnMessages == null || turnMessages.isEmpty()) {
            return true;
        }
        String scope = WorkingMemoryScopes.normalize(memoryScope);
        try {
            WorkingMemoryTurn existing = workingMemoryTurnDao.selectByRequestId(requestId);
            if (existing != null) {
                return true; // idempotent
            }
            List<WorkingMemoryMessage> rows = projector.project(turnMessages, sessionId, scope, requestId, runId);
            if (rows.isEmpty()) {
                return true;
            }
            Integer maxSeq = workingMemoryTurnDao.selectMaxTurnSeq(sessionId, scope);
            int nextSeq = (maxSeq == null ? 0 : maxSeq) + 1;
            LocalDateTime now = LocalDateTime.now();
            WorkingMemoryTurn turn = WorkingMemoryTurn.builder()
                    .sessionId(sessionId)
                    .memoryScope(scope)
                    .requestId(requestId)
                    .runId(runId)
                    .turnSeq(nextSeq)
                    .entryAgent(StringUtils.defaultIfBlank(entryAgent, "react"))
                    .status(WorkingMemoryTurn.STATUS_READY)
                    .schemaVersion(1)
                    .messageCount(rows.size())
                    .tokenEstimate(estimateProjectableTokens(turnMessages))
                    .startedAt(now)
                    .finishedAt(now)
                    .deleted(0)
                    .build();
            workingMemoryTurnDao.insertTurn(turn);
            if (turn.getId() == null) {
                return false;
            }
            for (WorkingMemoryMessage row : rows) {
                row.setTurnId(turn.getId());
                row.setMemoryScope(scope);
            }
            workingMemoryMessageDao.batchInsertMessages(rows);
            return true;
        } catch (Exception e) {
            log.warn("persistTurn failed sessionId={} scope={} requestId={}", sessionId, scope, requestId, e);
            return false;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void replaceReadyProjection(String sessionId,
                                       String memoryScope,
                                       String compactRequestId,
                                       List<Message> compactedMessages) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(compactRequestId)
                || compactedMessages == null || compactedMessages.isEmpty()) {
            return;
        }
        String scope = WorkingMemoryScopes.normalize(memoryScope);
        try {
            WorkingMemoryTurn existing = workingMemoryTurnDao.selectByRequestId(compactRequestId);
            if (existing != null) {
                return;
            }
            List<WorkingMemoryMessage> rows = projector.project(compactedMessages, sessionId, scope, compactRequestId, null);
            if (rows.isEmpty()) {
                return;
            }
            workingMemoryTurnDao.markReadyInvalidBySessionIdAndScope(sessionId, scope);
            Integer maxSeq = workingMemoryTurnDao.selectMaxTurnSeq(sessionId, scope);
            int nextSeq = (maxSeq == null ? 0 : maxSeq) + 1;
            LocalDateTime now = LocalDateTime.now();
            WorkingMemoryTurn turn = WorkingMemoryTurn.builder()
                    .sessionId(sessionId)
                    .memoryScope(scope)
                    .requestId(compactRequestId)
                    .runId(null)
                    .turnSeq(nextSeq)
                    .entryAgent("compaction")
                    .status(WorkingMemoryTurn.STATUS_READY)
                    .schemaVersion(1)
                    .messageCount(rows.size())
                    .tokenEstimate(estimateProjectableTokens(compactedMessages))
                    .startedAt(now)
                    .finishedAt(now)
                    .deleted(0)
                    .build();
            workingMemoryTurnDao.insertTurn(turn);
            if (turn.getId() == null) {
                return;
            }
            for (WorkingMemoryMessage row : rows) {
                row.setTurnId(turn.getId());
                row.setMemoryScope(scope);
            }
            workingMemoryMessageDao.batchInsertMessages(rows);
            log.info("replaceReadyProjection sessionId={} scope={} compactRequestId={} messages={} tokens={}",
                    sessionId, scope, compactRequestId, rows.size(), turn.getTokenEstimate());
        } catch (Exception e) {
            log.warn("replaceReadyProjection failed sessionId={} scope={} compactRequestId={}",
                    sessionId, scope, compactRequestId, e);
            // 接口契约要求失败必须上抛，让事务边界回滚；调用方自行决定是否降级。
            throw e;
        }
    }

    private int estimateProjectableTokens(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        List<Message> projectable = new ArrayList<>();
        for (Message message : messages) {
            if (message != null && message.getRole() != null) {
                projectable.add(message);
            }
        }
        if (projectable.isEmpty()) {
            return 0;
        }
        return tokenCounter.estimateMessages(projectable);
    }

    /**
     * Responses 的隐藏续接状态按 LLM invocation 保存；working_memory 只保留
     * {@code llm:<invocationId>} 这个轻量锚点。hydrate 时按锚点批量补回，
     * 避免把 opaque payload 写进 15 万行级别的 working-memory 大表。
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
        if (byOriginKey.isEmpty()) {
            return;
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
