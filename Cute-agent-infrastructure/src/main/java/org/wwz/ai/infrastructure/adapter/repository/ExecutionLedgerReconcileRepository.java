package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.reconcile.IExecutionLedgerReconcileRepository;
import org.wwz.ai.domain.agent.ledger.reconcile.OrphanBackgroundTaskRow;
import org.wwz.ai.domain.agent.ledger.reconcile.RunTaskMismatch;
import org.wwz.ai.infrastructure.dao.cute.IBackgroundTaskDao;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.infrastructure.dao.cute.IDialogueRunLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IDialogueSessionLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IToolInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.po.BackgroundTaskPO;
import org.wwz.ai.infrastructure.tasklist.MyBatisTasklistPersistence;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 启动对账账本适配器：只做「三类孤儿扫描 + 终态写入」的 DAO 适配，业务判定在
 * {@link org.wwz.ai.domain.agent.ledger.reconcile.BackgroundRunReconciler}。
 */
@Repository
@RequiredArgsConstructor
@Slf4j
public class ExecutionLedgerReconcileRepository implements IExecutionLedgerReconcileRepository {

    private final IDialogueRunLedgerDao dialogueRunLedgerDao;
    private final IDialogueSessionLedgerDao dialogueSessionLedgerDao;
    private final ILlmInvocationLedgerDao llmInvocationLedgerDao;
    private final IToolInvocationLedgerDao toolInvocationLedgerDao;
    private final IBackgroundTaskDao backgroundTaskDao;

    @Override
    public List<DialogueRun> queryOrphanedRunningRuns(LocalDateTime startedBefore, int limit) {
        return nullToEmpty(dialogueRunLedgerDao.queryOrphanedRunningRuns(startedBefore, limit));
    }

    @Override
    public List<LlmInvocation> queryOrphanedRunningLlmInvocations(LocalDateTime startedBefore, int limit) {
        return nullToEmpty(llmInvocationLedgerDao.queryOrphanedRunningLlmInvocations(startedBefore, limit));
    }

    @Override
    public List<ToolInvocation> queryOrphanedRunningToolInvocations(LocalDateTime startedBefore, int limit) {
        return nullToEmpty(toolInvocationLedgerDao.queryOrphanedRunningToolInvocations(startedBefore, limit));
    }

    @Override
    public List<OrphanBackgroundTaskRow> queryOrphanedRunningBackgroundTasks(long startedBeforeMs, int limit) {
        List<BackgroundTaskPO> rows = backgroundTaskDao.selectOrphanedRunning(startedBeforeMs, limit);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<OrphanBackgroundTaskRow> result = new ArrayList<>(rows.size());
        for (BackgroundTaskPO row : rows) {
            if (row == null) {
                continue;
            }
            if (row.getSessionId() == null || row.getSessionId().isBlank()) {
                log.warn("skip orphan background task with blank sessionId taskId={}", row.getTaskId());
                continue;
            }
            RuntimeBackgroundTask task = MyBatisTasklistPersistence.toBackgroundTask(row);
            result.add(OrphanBackgroundTaskRow.builder()
                    .sessionId(row.getSessionId())
                    .task(task)
                    .build());
        }
        return result;
    }

    @Override
    public List<RunTaskMismatch> queryRunsWithTerminalTask(String currentBootId,
                                                          LocalDateTime staleBefore,
                                                          int limit) {
        return nullToEmpty(dialogueRunLedgerDao.queryRunsWithTerminalTask(
                currentBootId, staleBefore, limit));
    }

    @Override
    public int touchRunningRunHeartbeats(String bootId, LocalDateTime now) {
        return dialogueRunLedgerDao.touchRunningRunHeartbeats(bootId, now);
    }

    @Override
    public int updateRunFinish(DialogueRun run) {
        return dialogueRunLedgerDao.updateRunFinish(run);
    }

    @Override
    public int updateLlmInvocationReconcileFinish(LlmInvocation invocation) {
        return llmInvocationLedgerDao.updateLlmInvocationReconcileFinish(invocation);
    }

    @Override
    public int updateToolInvocationFinish(ToolInvocation invocation) {
        return toolInvocationLedgerDao.updateToolInvocationFinish(invocation);
    }

    @Override
    public DialogueSession querySessionBySessionId(String sessionId) {
        return dialogueSessionLedgerDao.queryBySessionId(sessionId);
    }

    @Override
    public int updateSessionRunFinish(String sessionId,
                                      int status,
                                      String latestSummaryText,
                                      int finishedDelta,
                                      int failedDelta,
                                      LocalDateTime lastActiveAt) {
        return dialogueSessionLedgerDao.updateSessionRunFinish(
                sessionId, status, latestSummaryText, finishedDelta, failedDelta, lastActiveAt);
    }

    @Override
    public int updateSessionRunFinishKeepingSummary(String sessionId,
                                                    int status,
                                                    int finishedDelta,
                                                    int failedDelta,
                                                    LocalDateTime lastActiveAt) {
        return dialogueSessionLedgerDao.updateSessionRunFinishKeepingSummary(
                sessionId, status, finishedDelta, failedDelta, lastActiveAt);
    }

    private static <T> List<T> nullToEmpty(List<T> rows) {
        return rows == null ? List.of() : rows;
    }
}
