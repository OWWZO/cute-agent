package org.wwz.ai.domain.agent.runtime.settlement;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.memory.WorkingMemoryReplayService;
import org.wwz.ai.domain.agent.memory.WorkingMemoryScopes;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.subagent.BackgroundSubAgentExecutor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 结算方写终态：独立线程池 + 幂等步骤，不依赖 worker 是否退出。
 */
@Slf4j
@Service
public class DefaultRunSettlementService implements RunSettlementService {

    private final AgentExecutionRecorder recorder;
    private final IExecutionLedgerWriteRepository writeRepository;
    private final IExecutionLedgerReadRepository readRepository;
    private final WorkingMemoryReplayService replayService;
    private final ObjectProvider<SessionInboxPort> inboxProvider;
    private final ExecutorService settlementExecutor;

    @Value("${autobots.agent.run-settlement.async-enabled:true}")
    private boolean asyncEnabled = true;

    public DefaultRunSettlementService(AgentExecutionRecorder recorder,
                                       IExecutionLedgerWriteRepository writeRepository,
                                       IExecutionLedgerReadRepository readRepository,
                                       WorkingMemoryReplayService replayService,
                                       ObjectProvider<SessionInboxPort> inboxProvider) {
        this.recorder = recorder;
        this.writeRepository = writeRepository;
        this.readRepository = readRepository;
        this.replayService = replayService;
        this.inboxProvider = inboxProvider;
        this.settlementExecutor = new ThreadPoolExecutor(
                2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(256),
                settlementThreadFactory(),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    @Override
    public void settle(SettlementRequest request) {
        if (request == null) {
            return;
        }
        if (!asyncEnabled) {
            settleNow(request);
            return;
        }
        settlementExecutor.execute(() -> {
            // 上游可能带着中断标记（例如从被 cancel 的线程提交），先清掉再碰 JDBC。
            Thread.interrupted();
            try {
                settleNow(request);
            } catch (Exception e) {
                log.warn("async run settlement failed requestId={} runId={}",
                        request.requestId(), request.runId(), e);
            }
        });
    }

    @Override
    public void settleNow(SettlementRequest request) {
        if (request == null) {
            return;
        }
        DialogueRun run = resolveRun(request);
        Long runId = run == null ? request.runId() : run.getId();
        String requestId = run == null ? request.requestId() : run.getRequestId();
        String sessionId = run == null ? request.sessionId() : run.getSessionId();
        if (runId == null) {
            log.warn("run settlement skipped: run not found requestId={} runId={}",
                    request.requestId(), request.runId());
            return;
        }
        LocalDateTime now = LocalDateTime.now();

        finishRun(runId, requestId, request, now);
        closeRunningInvocations(runId, request, now);
        replayWorkingMemory(sessionId, requestId, runId, run, request);
        releaseInboxClaims(sessionId, requestId, request);
        notifyParentTask(request);
    }

    private DialogueRun resolveRun(SettlementRequest request) {
        if (StringUtils.isNotBlank(request.requestId())) {
            DialogueRun run = writeRepository.queryRunByRequestId(request.requestId());
            if (run != null) {
                return run;
            }
        }
        return request.runId() == null ? null : writeRepository.queryRunById(request.runId());
    }

    private void finishRun(Long runId, String requestId, SettlementRequest request, LocalDateTime now) {
        if (StringUtils.isBlank(requestId)) {
            return;
        }
        try {
            String summary = request.summary();
            if (request.status() == ExecutionLedgerConstants.STATUS_STOPPED
                    && StringUtils.isBlank(summary)) {
                summary = ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY;
            }
            recorder.finishRun(DialogueRunFinishRecord.builder()
                    .runId(runId)
                    .requestId(requestId)
                    .status(request.status())
                    .finalSummaryText(summary)
                    .errorCode(request.errorCode())
                    .errorMsg(StringUtils.trimToNull(request.errorMsg()))
                    .finishedAt(now)
                    .build());
        } catch (Exception e) {
            log.warn("settlement finishRun failed requestId={} runId={}", requestId, runId, e);
        }
    }

    /**
     * 关闭该 run 名下所有未终态的 llm / tool 行；两个 update 都带
     * {@code status=RUNNING AND finished_at IS NULL} 守卫，重复调用无副作用。
     */
    private void closeRunningInvocations(Long runId, SettlementRequest request, LocalDateTime now) {
        String errorMsg = StringUtils.firstNonBlank(request.errorMsg(), request.errorCode());
        try {
            List<ToolInvocation> tools = writeRepository.queryToolInvocationsByRunId(runId);
            if (tools != null) {
                for (ToolInvocation tool : tools) {
                    if (tool == null || !isRunning(tool.getStatus())) {
                        continue;
                    }
                    tool.setStatus(ExecutionLedgerConstants.STATUS_STOPPED);
                    tool.setErrorMsg(errorMsg);
                    tool.setFinishedAt(now);
                    writeRepository.updateToolInvocationFinish(tool);
                }
            }
        } catch (Exception e) {
            log.warn("settlement close tool invocations failed runId={}", runId, e);
        }
        try {
            List<LlmInvocation> invocations = writeRepository.queryLlmInvocationsByRunId(runId);
            if (invocations != null) {
                for (LlmInvocation invocation : invocations) {
                    if (invocation == null || !isRunning(invocation.getStatus())) {
                        continue;
                    }
                    invocation.setStatus(ExecutionLedgerConstants.STATUS_STOPPED);
                    invocation.setFinishReason("cancelled");
                    invocation.setFailureCode(request.errorCode());
                    invocation.setFailureStage("CANCELLED");
                    invocation.setErrorMsg(errorMsg);
                    invocation.setFinishedAt(now);
                    writeRepository.updateLlmInvocationReconcileFinish(invocation);
                }
            }
        } catch (Exception e) {
            log.warn("settlement close llm invocations failed runId={}", runId, e);
        }
    }

    private void replayWorkingMemory(String sessionId,
                                     String requestId,
                                     Long runId,
                                     DialogueRun run,
                                     SettlementRequest request) {
        if (!request.replayWorkingMemory()) {
            return;
        }
        if (StringUtils.isBlank(sessionId)) {
            return;
        }
        try {
            String entryAgent = run == null ? "react" : run.getEntryAgent();
            replayService.replayIfMissing(sessionId, WorkingMemoryScopes.MAIN,
                    requestId, runId, entryAgent);
        } catch (Exception e) {
            log.warn("settlement working memory replay failed runId={}", runId, e);
        }
    }

    private void releaseInboxClaims(String sessionId, String requestId, SettlementRequest request) {
        if (StringUtils.isAnyBlank(sessionId, requestId)) {
            return;
        }
        SessionInboxPort inbox = inboxProvider == null ? null : inboxProvider.getIfAvailable();
        if (inbox == null) {
            return;
        }
        try {
            if (request.status() == ExecutionLedgerConstants.STATUS_STOPPED) {
                inbox.releaseClaimsForStop(sessionId, requestId, null);
            } else {
                inbox.releaseClaimsForRetry(
                        sessionId,
                        requestId,
                        null,
                        StringUtils.defaultIfBlank(request.errorCode(), "RUN_SETTLED"),
                        StringUtils.defaultIfBlank(request.errorMsg(), "run 收口前未投递 Inbox 消息"));
            }
        } catch (Exception e) {
            log.warn("settlement release inbox claims failed sessionId={} requestId={}",
                    sessionId, requestId, e);
        }
    }

    private void notifyParentTask(SettlementRequest request) {
        if (StringUtils.isBlank(request.taskId()) || request.dependencies() == null) {
            return;
        }
        try {
            BackgroundSubAgentExecutor.notifyTerminalTask(
                    request.taskId(), request.rootSessionId(), request.dependencies(),
                    recorder, readRepository);
        } catch (Exception e) {
            log.warn("settlement notify parent task failed taskId={}", request.taskId(), e);
        }
    }

    private static boolean isRunning(Integer status) {
        return status != null && status == ExecutionLedgerConstants.STATUS_RUNNING;
    }

    private static java.util.concurrent.ThreadFactory settlementThreadFactory() {
        AtomicInteger seq = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "run-settlement-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    @PreDestroy
    public void shutdown() {
        settlementExecutor.shutdownNow();
    }
}
