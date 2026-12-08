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
    /**
     * 同一 (session, scope) 的追加必须串行：seq 由「当前最大值 + 1」推导，
     * 并发读会把两段消息算到同一段 seq 上，后写的那段被 INSERT IGNORE 静默吞掉。
     * 固定大小分段锁，避免按 session 建锁导致无界增长。
     */
    private final Object[] appendLocks = new Object[64];

    {
        for (int i = 0; i < appendLocks.length; i++) {
            appendLocks[i] = new Object();
        }
    }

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
        // 兼容旧调用点：写入语义与增量追加一致，避免「先 append 建 turn、再 persistTurn
        // 因 requestId 命中而把 delta 静默丢掉」的两套实现。
        return appendTurnMessages(sessionId, memoryScope, requestId, runId, entryAgent, turnMessages);
    }

    @Override
    public boolean appendTurnMessages(String sessionId,
                                      String memoryScope,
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
        String scope = WorkingMemoryScopes.normalize(memoryScope);
        synchronized (appendLock(sessionId, scope)) {
            return appendLocked(sessionId, scope, requestId, runId, entryAgent, messages);
        }
    }

    private boolean appendLocked(String sessionId,
                                 String scope,
                                 String requestId,
                                 Long runId,
                                 String entryAgent,
                                 List<Message> messages) {
        try {
            // 落点永远是「最新 READY turn」：mid-run compaction 会新建 compaction turn，
            // 后续追加自动接在它后面，Agent 不需要维护 turn 身份。
            WorkingMemoryTurn turn = workingMemoryTurnDao.selectLatestReadyTurn(sessionId, scope);
            boolean created = false;
            if (turn == null) {
                turn = newReadyTurn(sessionId, scope, requestId, runId, entryAgent);
                created = true;
            }
            // seq 从已落库的最大值续写，而不是 message_count：后者在「插入成功、统计失败」后
            // 会滞后，继续用它会与已存在的 seq 撞唯一键，导致新消息被 INSERT IGNORE 静默吞掉。
            Integer maxSeqNo = created ? null : workingMemoryMessageDao.selectMaxSeqNo(turn.getId());
            int startSeq = maxSeqNo == null ? 0 : maxSeqNo + 1;
            List<WorkingMemoryMessage> rows = projector.project(
                    messages, sessionId, scope, requestId, runId, startSeq);
            if (rows.isEmpty()) {
                return true;
            }
            int newCount = startSeq + rows.size();
            int baseTokens = turn.getTokenEstimate() == null ? 0 : turn.getTokenEstimate();
            int newTokens = baseTokens + estimateProjectableTokens(messages);
            if (created) {
                // 首段直接随 turn 一起写入，避免「先建空 turn 再补统计」的两步窗口。
                turn.setMessageCount(newCount);
                turn.setTokenEstimate(newTokens);
                workingMemoryTurnDao.insertTurn(turn);
                if (turn.getId() == null) {
                    return false;
                }
            }
            for (WorkingMemoryMessage row : rows) {
                row.setTurnId(turn.getId());
                row.setMemoryScope(scope);
            }
            int inserted = workingMemoryMessageDao.batchInsertMessages(rows);
            if (inserted <= 0) {
                return true;
            }
            if (!created) {
                workingMemoryTurnDao.updateTurnStats(
                        turn.getId(), newCount, newTokens, LocalDateTime.now());
            }
            return true;
        } catch (Exception e) {
            log.warn("appendTurnMessages failed sessionId={} scope={} requestId={}",
                    sessionId, scope, requestId, e);
            return false;
        }
    }

    private Object appendLock(String sessionId, String scope) {
        int hash = 31 * StringUtils.defaultString(sessionId).hashCode()
                + StringUtils.defaultString(scope).hashCode();
        return appendLocks[Math.floorMod(hash, appendLocks.length)];
    }

    @Override
    public boolean hasMessagesForRun(Long runId) {
        if (runId == null) {
            return false;
        }
        try {
            return workingMemoryMessageDao.countByRunId(runId) > 0;
        } catch (Exception e) {
            log.warn("hasMessagesForRun failed runId={}", runId, e);
            return false;
        }
    }

    private WorkingMemoryTurn newReadyTurn(String sessionId,
                                           String scope,
                                           String requestId,
                                           Long runId,
                                           String entryAgent) {
        Integer maxSeq = workingMemoryTurnDao.selectMaxTurnSeq(sessionId, scope);
        LocalDateTime now = LocalDateTime.now();
        return WorkingMemoryTurn.builder()
                .sessionId(sessionId)
                .memoryScope(scope)
                .requestId(requestId)
                .runId(runId)
                .turnSeq((maxSeq == null ? 0 : maxSeq) + 1)
                .entryAgent(StringUtils.defaultIfBlank(entryAgent, "react"))
                // 创建即可读：读路径只认 READY；语义是「已落库」，不是「已完工」。
                .status(WorkingMemoryTurn.STATUS_READY)
                .schemaVersion(1)
                .messageCount(0)
                .tokenEstimate(0)
                .startedAt(now)
                .finishedAt(now)
                .deleted(0)
                .build();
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
        // 与增量追加共用同一把锁：压缩换 turn 和追加落 turn 不能交错，
        // 否则追加可能写进刚被标 INVALID 的旧 turn，读路径再也看不到。
        synchronized (appendLock(sessionId, scope)) {
            replaceReadyProjectionLocked(sessionId, scope, compactRequestId, compactedMessages);
        }
    }

    private void replaceReadyProjectionLocked(String sessionId,
                                              String scope,
                                              String compactRequestId,
                                              List<Message> compactedMessages) {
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
