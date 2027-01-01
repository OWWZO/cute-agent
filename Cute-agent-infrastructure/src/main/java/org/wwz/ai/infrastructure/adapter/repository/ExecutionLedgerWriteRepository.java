package org.wwz.ai.infrastructure.adapter.repository;

import org.springframework.beans.factory.annotation.Autowired;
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
@lombok.extern.slf4j.Slf4j
@Repository
public class ExecutionLedgerWriteRepository implements IExecutionLedgerWriteRepository {

    private final IDialogueRunLedgerDao dialogueRunLedgerDao;
    private final IDialogueSessionLedgerDao dialogueSessionLedgerDao;
    private final ILlmInvocationLedgerDao llmInvocationLedgerDao;
    private final IToolInvocationLedgerDao toolInvocationLedgerDao;
    private final IArtifactLedgerDao artifactLedgerDao;
    private final SkeletonLedgerService skeletonLedgerService;
    private final Batch3LedgerService batch3LedgerService;

    /** spec 034 第 4 批：run 结算瘦索引（setter 注入避免改构造器签名）。 */
    private org.wwz.ai.domain.agent.memory.file.MemoryIndexPort memoryIndexPort;

    @Autowired(required = false)
    public void setMemoryIndexPort(
            org.wwz.ai.domain.agent.memory.file.MemoryIndexPort memoryIndexPort) {
        this.memoryIndexPort = memoryIndexPort;
    }

    @Autowired
    public ExecutionLedgerWriteRepository(IDialogueRunLedgerDao dialogueRunLedgerDao,
                                          IDialogueSessionLedgerDao dialogueSessionLedgerDao,
                                          ILlmInvocationLedgerDao llmInvocationLedgerDao,
                                          IToolInvocationLedgerDao toolInvocationLedgerDao,
                                          IArtifactLedgerDao artifactLedgerDao,
                                          SkeletonLedgerService skeletonLedgerService,
                                          Batch3LedgerService batch3LedgerService) {
        this.dialogueRunLedgerDao = dialogueRunLedgerDao;
        this.dialogueSessionLedgerDao = dialogueSessionLedgerDao;
        this.llmInvocationLedgerDao = llmInvocationLedgerDao;
        this.toolInvocationLedgerDao = toolInvocationLedgerDao;
        this.artifactLedgerDao = artifactLedgerDao;
        this.skeletonLedgerService = skeletonLedgerService;
        this.batch3LedgerService = batch3LedgerService;
    }

    /** 测试夹具构造：骨架写入为空操作，生产走 Spring 注入的六参构造。 */
    public ExecutionLedgerWriteRepository(IDialogueRunLedgerDao dialogueRunLedgerDao,
                                          IDialogueSessionLedgerDao dialogueSessionLedgerDao,
                                          ILlmInvocationLedgerDao llmInvocationLedgerDao,
                                          IToolInvocationLedgerDao toolInvocationLedgerDao,
                                          IArtifactLedgerDao artifactLedgerDao) {
        this(dialogueRunLedgerDao, dialogueSessionLedgerDao, llmInvocationLedgerDao,
                toolInvocationLedgerDao, artifactLedgerDao, new SkeletonLedgerService(null),
                new Batch3LedgerService(null));
    }

    @Override
    @Transactional
    public int insertRun(DialogueRun run) {
        int affected = dialogueRunLedgerDao.insertRun(run);
        skeletonLedgerService.onRunStart(run);
        batch3LedgerService.onRunStart(run);
        return affected;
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
    @Transactional
    public int updateRunFinish(DialogueRun run) {
        int affected = dialogueRunLedgerDao.updateRunFinish(run);
        if (affected > 0) {
            // finish 实体通常只带终态字段，骨架写入需要会话身份，按 id 回填
            if (run.getSessionId() == null && run.getId() != null) {
                DialogueRun existing = dialogueRunLedgerDao.queryById(run.getId());
                if (existing != null) {
                    run.setSessionId(existing.getSessionId());
                    run.setUserId(existing.getUserId());
                    run.setRunUid(existing.getRunUid());
                    run.setRequestId(existing.getRequestId());
                }
            }
            skeletonLedgerService.onRunFinish(run);
            batch3LedgerService.onRunFinish(run);
            // spec 034 第 4 批：原文瘦索引只写用户输入与最终回复
            if (memoryIndexPort != null && run.getUserId() != null) {
                DialogueRun full = run;
                try {
                    if ((full.getQueryText() == null || full.getFinalSummaryText() == null)
                            && full.getId() != null) {
                        DialogueRun existing = dialogueRunLedgerDao.queryById(full.getId());
                        if (existing != null) {
                            full = existing;
                        }
                    }
                    memoryIndexPort.indexRunMessages(run.getUserId(), run.getSessionId(),
                            run.getRequestId() == null ? run.getRunUid() : run.getRequestId(),
                            full.getQueryText(), full.getFinalSummaryText());
                } catch (RuntimeException e) {
                    // 瘦索引失败不阻断 run 结算，但不吞：入 outbox 重试/死信。
                    try {
                        memoryIndexPort.enqueueRunIndexRetry(run.getUserId(), run.getSessionId(),
                                run.getRequestId() == null ? run.getRunUid() : run.getRequestId(),
                                full.getQueryText(), full.getFinalSummaryText());
                    } catch (RuntimeException enqueueFailure) {
                        log.error("run index retry enqueue failed sessionId={}",
                                run.getSessionId(), enqueueFailure);
                    }
                }
            }
        }
        return affected;
    }

    /**
     * 全量 upsert 会话行；调用方必须提供完整的标题、状态和计数。
     * 仅用于完整快照写入，run 启动路径应使用 {@link #upsertSessionOnRunStart(DialogueSessionUpsertRecord)}。
     */
    @Override
    @Transactional
    public void upsertSession(DialogueSessionUpsertRecord record) {
        dialogueSessionLedgerDao.upsertSession(record);
        skeletonLedgerService.ensureAgent(record, record.getStatus() == null ? null
                : SkeletonLedgerService.statusOf(record.getStatus()));
    }

    @Override
    @Transactional
    public void insertSessionIfAbsent(DialogueSessionUpsertRecord record) {
        dialogueSessionLedgerDao.insertSessionIfAbsent(record);
        skeletonLedgerService.ensureAgent(record, record.getStatus() == null ? null
                : SkeletonLedgerService.statusOf(record.getStatus()));
    }

    /**
     * run 启动时的会话 upsert：已有行只原子递增 run_count，并保留既有 finished/failed 计数与 started_at。
     */
    @Override
    @Transactional
    public void upsertSessionOnRunStart(DialogueSessionUpsertRecord record) {
        dialogueSessionLedgerDao.upsertSessionOnRunStart(record);
        skeletonLedgerService.ensureAgent(record, record.getStatus() == null ? null
                : SkeletonLedgerService.statusOf(record.getStatus()));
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
    public int updateSessionCwdRel(String sessionId, String cwdRel) {
        return dialogueSessionLedgerDao.updateSessionCwdRel(sessionId, cwdRel);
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
    @Transactional
    public int updateSessionRunFinish(String sessionId,
                                      int status,
                                      String latestSummaryText,
                                      int finishedDelta,
                                      int failedDelta,
                                      java.time.LocalDateTime lastActiveAt) {
        int affected = dialogueSessionLedgerDao.updateSessionRunFinish(
                sessionId, status, latestSummaryText, finishedDelta, failedDelta, lastActiveAt);
        if (affected > 0) {
            skeletonLedgerService.updateAgentStatus(sessionId, status);
        }
        return affected;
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
    @Transactional
    public void insertLlmInvocation(LlmInvocation invocation) {
        llmInvocationLedgerDao.insertLlmInvocation(invocation);
        batch3LedgerService.onLlmInvocation(invocation, queryRunById(invocation.getRunId()));
    }

    @Override
    public LlmInvocation queryLlmInvocationById(Long invocationId) {
        return invocationId == null ? null : llmInvocationLedgerDao.queryById(invocationId);
    }

    @Override
    @Transactional
    public void updateLlmInvocationFinish(LlmInvocation invocation) {
        llmInvocationLedgerDao.updateLlmInvocationFinish(invocation);
        Long runId = invocation.getRunId();
        if (runId == null && invocation.getId() != null) {
            LlmInvocation existing = llmInvocationLedgerDao.queryById(invocation.getId());
            runId = existing == null ? null : existing.getRunId();
        }
        DialogueRun run = queryRunById(runId);
        batch3LedgerService.onLlmInvocation(invocation, run);
        if (run != null) {
            skeletonLedgerService.onToolOrLlm(run.getUserId(), run.getSessionId(), run.getRequestId(),
                    String.valueOf(invocation.getRunId()), "llm_response",
                    invocation.getId() == null ? null : String.valueOf(invocation.getId()), null, null,
                    "llm-finish:" + invocation.getId());
        }
    }

    @Override
    public int updateLlmInvocationReconcileFinish(LlmInvocation invocation) {
        return llmInvocationLedgerDao.updateLlmInvocationReconcileFinish(invocation);
    }

    @Override
    @Transactional
    public void insertToolInvocation(ToolInvocation invocation) {
        toolInvocationLedgerDao.insertToolInvocation(invocation);
        batch3LedgerService.onToolInvocation(invocation, queryRunById(invocation.getRunId()));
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
    @Transactional
    public int batchInsertToolInvocations(List<ToolInvocation> invocations) {
        if (invocations == null || invocations.isEmpty()) {
            return 0;
        }
        int affected = toolInvocationLedgerDao.batchInsertToolInvocations(invocations);
        for (ToolInvocation invocation : invocations) {
            DialogueRun run = queryRunById(invocation.getRunId());
            batch3LedgerService.onToolInvocation(invocation, run);
            if (run != null) {
                skeletonLedgerService.onToolOrLlm(run.getUserId(), run.getSessionId(), run.getRequestId(),
                        String.valueOf(invocation.getRunId()), "tool_call", invocation.getToolCallId(),
                        invocation.getToolName(), null,
                        "tool-start:" + invocation.getRunId() + ":" + invocation.getToolCallId());
            }
        }
        return affected;
    }

    @Override
    @Transactional
    public int updateToolInvocationFinish(ToolInvocation invocation) {
        int affected = toolInvocationLedgerDao.updateToolInvocationFinish(invocation);
        if (affected > 0) {
            ToolInvocation existing = invocation.getId() == null
                    ? null : toolInvocationLedgerDao.queryById(invocation.getId());
            Long runId = invocation.getRunId() != null ? invocation.getRunId()
                    : existing == null ? null : existing.getRunId();
            String toolCallId = invocation.getToolCallId() != null ? invocation.getToolCallId()
                    : existing == null ? null : existing.getToolCallId();
            String toolName = invocation.getToolName() != null ? invocation.getToolName()
                    : existing == null ? null : existing.getToolName();
            DialogueRun run = queryRunById(runId);
            // 终态输出在 finish 入参，existing 的 output join 可能尚无行，先合并再落侧表。
            ToolInvocation merged = existing != null ? existing : invocation;
            if (invocation.getToolResult() != null) merged.setToolResult(invocation.getToolResult());
            if (invocation.getModelContentJson() != null) merged.setModelContentJson(invocation.getModelContentJson());
            if (invocation.getErrorMsg() != null) merged.setErrorMsg(invocation.getErrorMsg());
            if (invocation.getStatus() != null) merged.setStatus(invocation.getStatus());
            batch3LedgerService.onToolInvocation(merged, run);
            if (run != null) {
                skeletonLedgerService.onToolOrLlm(run.getUserId(), run.getSessionId(), run.getRequestId(),
                        String.valueOf(runId), "tool_output", toolCallId,
                        toolName, invocation.getStatus() != null && invocation.getStatus() == 1,
                        "tool-finish:" + runId + ":" + toolCallId);
            }
        }
        return affected;
    }

    @Override
    public int updateToolInvocationChildIdentity(Long runId,
                                                 String toolCallId,
                                                 String childSessionId,
                                                 String childRequestId) {
        int affected = toolInvocationLedgerDao.updateToolInvocationChildIdentity(
                runId, toolCallId, childSessionId, childRequestId);
        if (affected > 0) {
            ToolInvocation invocation = toolInvocationLedgerDao.queryByRunIdAndToolCallId(runId, toolCallId);
            if (invocation != null) {
                batch3LedgerService.onToolInvocation(invocation, queryRunById(runId));
            }
        }
        return affected;
    }

    @Override
    public int batchInsertArtifacts(List<ArtifactRecord> records) {
        int inserted = artifactLedgerDao.batchInsertArtifacts(records);
        // 产物资源与消息附件引用同事务登记，引用完整性不靠事后对账。
        if (records != null) {
            for (ArtifactRecord record : records) {
                if (record != null && record.getId() != null) {
                    artifactLedgerDao.insertAttachmentForArtifact(record);
                }
            }
        }
        return inserted;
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
