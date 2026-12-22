package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.ArtifactRecord;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;
import org.wwz.ai.infrastructure.dao.cute.IArtifactLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IDialogueRunLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IDialogueSessionLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IToolInvocationLedgerDao;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Phase 1 执行账本写仓储适配器。
 * 继续复用现有 DAO / entity / mapper XML，只把持久化细节封在 infrastructure。
 */
@Repository
@RequiredArgsConstructor
public class ExecutionLedgerWriteRepository implements IExecutionLedgerWriteRepository {

    private final IDialogueRunLedgerDao dialogueRunLedgerDao;
    private final IDialogueSessionLedgerDao dialogueSessionLedgerDao;
    private final ILlmInvocationLedgerDao llmInvocationLedgerDao;
    private final IToolInvocationLedgerDao toolInvocationLedgerDao;
    private final IArtifactLedgerDao artifactLedgerDao;

    @Override
    public int insertRun(DialogueRun run) {
        // repository 只做领域实体到 DAO 的适配，不在基础设施层重新定义账本业务语义。
        return dialogueRunLedgerDao.insertRun(run);
    }

    @Override
    public DialogueSession querySessionBySessionId(String sessionId) {
        return dialogueSessionLedgerDao.queryBySessionId(sessionId);
    }

    @Override
    public DialogueRun queryRunById(Long runId) {
        return runId == null ? null : dialogueRunLedgerDao.queryById(runId);
    }

    @Override
    public DialogueRun queryRunByRequestId(String requestId) {
        return dialogueRunLedgerDao.queryByRequestId(requestId);
    }

    @Override
    public int rewindTurn(String sessionId, String turnId) {
        // 先删时间线：run 行软删后仍能被同库子查询命中，但顺序固定更易审计。
        dialogueRunLedgerDao.softDeleteTimelineByTurn(sessionId, turnId);
        int affected = dialogueRunLedgerDao.softDeleteRunsByTurn(sessionId, turnId);
        if (affected <= 0) {
            return 0;
        }
        dialogueRunLedgerDao.recomputeSessionAfterRewind(sessionId);
        return affected;
    }

    @Override
    public boolean lockSessionForRewind(String sessionId) {
        return sessionId != null && !sessionId.isBlank()
                && dialogueSessionLedgerDao.lockSessionForRewind(sessionId) != null;
    }

    @Override
    public List<LlmInvocation> queryLlmInvocationsByRunId(Long runId) {
        return llmInvocationLedgerDao.queryByRunId(runId);
    }

    @Override
    public List<ToolInvocation> queryToolInvocationsByRunId(Long runId) {
        return toolInvocationLedgerDao.queryByRunId(runId);
    }

    @Override
    public List<ArtifactRecord> queryArtifactsByRunId(Long runId) {
        return artifactLedgerDao.queryByRunId(runId);
    }

    @Override
    public int updateRunFinish(DialogueRun run) {
        return dialogueRunLedgerDao.updateRunFinish(run);
    }

    /**
     * 全量 upsert 会话行；调用方必须提供完整的标题、状态和计数。
     * 仅用于完整快照写入，run 启动路径应使用 {@link #upsertSessionOnRunStart(DialogueSessionUpsertRecord)}。
     */
    @Override
    public void upsertSession(DialogueSessionUpsertRecord record) {
        dialogueSessionLedgerDao.upsertSession(record);
    }

    @Override
    public void insertSessionIfAbsent(DialogueSessionUpsertRecord record) {
        dialogueSessionLedgerDao.insertSessionIfAbsent(record);
    }

    /**
     * run 启动时的会话 upsert：已有行只原子递增 run_count，并保留既有 finished/failed 计数与 started_at。
     */
    @Override
    public void upsertSessionOnRunStart(DialogueSessionUpsertRecord record) {
        dialogueSessionLedgerDao.upsertSessionOnRunStart(record);
    }

    @Override
    public int updateSessionGeneratedTitle(String sessionId,
                                          String requestId,
                                          String title,
                                          LocalDateTime generatedAt) {
        return dialogueSessionLedgerDao.updateSessionGeneratedTitle(
                sessionId, requestId, title, generatedAt);
    }

    @Override
    public int updateSessionCustomTitle(String sessionId, String title) {
        return dialogueSessionLedgerDao.updateSessionCustomTitle(sessionId, title);
    }

    @Override
    public int updateSessionPinnedAt(String sessionId, LocalDateTime pinnedAt) {
        return dialogueSessionLedgerDao.updateSessionPinnedAt(sessionId, pinnedAt);
    }

    @Override
    public int softDeleteSession(String sessionId) {
        return dialogueSessionLedgerDao.softDeleteSession(sessionId);
    }

    @Override
    public void updateSessionPreferences(String sessionId,
                                         String model,
                                         Boolean thinking,
                                         String thinkingEffort,
                                         String collaborationMode) {
        dialogueSessionLedgerDao.updateSessionPreferences(
                sessionId, model, thinking, thinkingEffort, collaborationMode);
    }

    @Override
    public void updateSessionRuntimeBinding(String sessionId,
                                            String mainAgentKey,
                                            String collaborationMode,
                                            String promptVersion,
                                            String promptHash,
                                            String promptSnapshot) {
        dialogueSessionLedgerDao.updateSessionRuntimeBinding(
                sessionId, mainAgentKey, collaborationMode,
                promptVersion, promptHash, promptSnapshot);
    }

    @Override
    public int updateSessionRunFinish(String sessionId,
                                      int status,
                                      String latestSummaryText,
                                      int finishedDelta,
                                      int failedDelta,
                                      java.time.LocalDateTime lastActiveAt) {
        return dialogueSessionLedgerDao.updateSessionRunFinish(
                sessionId, status, latestSummaryText, finishedDelta, failedDelta, lastActiveAt);
    }

    @Override
    public List<DialogueRunView> queryRunsBySessionId(String sessionId, int limit) {
        int normalizedLimit = limit <= 0
                ? DEFAULT_RUN_SCAN_LIMIT
                : Math.min(limit, DEFAULT_RUN_SCAN_LIMIT);
        List<DialogueRunView> runs =
                dialogueRunLedgerDao.queryBySessionId(sessionId, 0, normalizedLimit);
        return runs == null ? List.of() : runs;
    }

    @Override
    public void insertLlmInvocation(LlmInvocation invocation) {
        llmInvocationLedgerDao.insertLlmInvocation(invocation);
    }

    @Override
    public LlmInvocation queryLlmInvocationById(Long invocationId) {
        return invocationId == null ? null : llmInvocationLedgerDao.queryById(invocationId);
    }

    @Override
    public void updateLlmInvocationFinish(LlmInvocation invocation) {
        llmInvocationLedgerDao.updateLlmInvocationFinish(invocation);
    }

    @Override
    public int updateLlmInvocationReconcileFinish(LlmInvocation invocation) {
        return llmInvocationLedgerDao.updateLlmInvocationReconcileFinish(invocation);
    }

    @Override
    public void insertToolInvocation(ToolInvocation invocation) {
        toolInvocationLedgerDao.insertToolInvocation(invocation);
    }

    @Override
    public ToolInvocation queryToolInvocationById(Long invocationId) {
        return invocationId == null ? null : toolInvocationLedgerDao.queryById(invocationId);
    }

    @Override
    public ToolInvocation queryToolInvocation(Long runId, String toolCallId) {
        return runId == null || toolCallId == null || toolCallId.isBlank()
                ? null
                : toolInvocationLedgerDao.queryByRunIdAndToolCallId(runId, toolCallId);
    }

    @Override
    public int batchInsertToolInvocations(List<ToolInvocation> invocations) {
        if (invocations == null || invocations.isEmpty()) {
            return 0;
        }
        return toolInvocationLedgerDao.batchInsertToolInvocations(invocations);
    }

    @Override
    public int updateToolInvocationFinish(ToolInvocation invocation) {
        return toolInvocationLedgerDao.updateToolInvocationFinish(invocation);
    }

    @Override
    public int updateToolInvocationChildIdentity(Long runId,
                                                 String toolCallId,
                                                 String childSessionId,
                                                 String childRequestId) {
        return toolInvocationLedgerDao.updateToolInvocationChildIdentity(
                runId, toolCallId, childSessionId, childRequestId);
    }

    @Override
    public int batchInsertArtifacts(List<ArtifactRecord> records) {
        return artifactLedgerDao.batchInsertArtifacts(records);
    }

    @Override
    public void bumpSessionEventSeq(String sessionId, long eventSeq) {
        dialogueSessionLedgerDao.bumpEventSeq(sessionId, eventSeq);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public long allocateTimelineOrder(String sessionId, int count) {
        if (sessionId == null || sessionId.isBlank() || count <= 0) {
            throw new IllegalArgumentException("sessionId and positive count are required");
        }
        int updated = dialogueSessionLedgerDao.allocateTimelineSeq(sessionId, count);
        if (updated != 1) {
            throw new IllegalStateException("timeline sequence allocation failed: " + sessionId);
        }
        long lastAllocated = dialogueSessionLedgerDao.queryLastInsertId();
        return lastAllocated - count + 1;
    }
}
