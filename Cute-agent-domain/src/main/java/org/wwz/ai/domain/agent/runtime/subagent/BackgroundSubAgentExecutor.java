package org.wwz.ai.domain.agent.runtime.subagent;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskUiSettlementEvent;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskUiSettlementPort;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskCompletionEvent;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.stream.ToolResultStreamPayload;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionNotificationHub;
import org.wwz.ai.domain.agent.runtime.tasklist.StreamSettlePolicy;
import org.wwz.ai.domain.agent.runtime.tasklist.TaskNotification;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentOutputFormatter;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 后台子 Agent 提交与结算。创建（Agent）与续跑（SendMessage）共用。
 */
@Slf4j
public final class BackgroundSubAgentExecutor {

    /**
     * 后台子 Agent 以 LLM、网络和文件等待为主，使用虚拟线程避免阻塞平台线程。
     * 业务并发仍由 SubAgentRunner 的许可和后续树级配额控制。
     */
    private static final ExecutorService BACKGROUND_EXECUTOR = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("bg-subagent-", 1).factory());

    private BackgroundSubAgentExecutor() {
    }

    public static ToolResultPayload submit(AgentContext parent,
                                           SubAgentRunner subAgentRunner,
                                           ActiveAgentRunRegistry runRegistry,
                                           String description,
                                           String prompt,
                                           String subagentType,
                                           String resumeAgentId,
                                           String parentToolUseId,
                                           String parentToolName) {
        return submit(parent, subAgentRunner, runRegistry, description, prompt, subagentType,
                resumeAgentId, null, parentToolUseId, parentToolName);
    }

    public static ToolResultPayload submit(AgentContext parent,
                                           SubAgentRunner subAgentRunner,
                                           ActiveAgentRunRegistry runRegistry,
                                           String description,
                                           String prompt,
                                           String subagentType,
                                           String resumeAgentId,
                                           String preferredAgentIdOverride,
                                           String parentToolUseId,
                                           String parentToolName) {
        RuntimeBackgroundTaskRegistry registry = parent.requireBackgroundTasks();
        final String toolName = StringUtils.defaultIfBlank(parentToolName, AgentDispatchTool.NAME);
        boolean resume = StringUtils.isNotBlank(resumeAgentId);
        final String preferredAgentId = resume
                ? resumeAgentId.trim()
                : StringUtils.defaultIfBlank(preferredAgentIdOverride, SubAgentContextFactory.newAgentId());
        // 先原子占位再登记任务：isActive / isBackgroundRunning 的检查与 submit 之间没有原子性，
        // 两次并发的 SendMessage 会各自登记一条 run，并共享同一 childSessionId/working memory。
        if (!registry.tryClaimAgentRun(preferredAgentId)) {
            String error = "该子 Agent 正在启动或收尾，请稍后重试。";
            return ToolResultPayload.failureFrom(error,
                    AgentOutputFormatter.failedData("failed", "AGENT_BUSY", error));
        }
        int childDepth = SubAgentContextFactory.childDelegationDepth(parent);
        if (childDepth > SubAgentTreeLimits.MAX_DELEGATION_DEPTH) {
            registry.releaseAgentRun(preferredAgentId);
            String error = "Agent 执行失败：子 Agent 深度上限为 "
                    + SubAgentTreeLimits.MAX_DELEGATION_DEPTH;
            return ToolResultPayload.failureFrom(
                    error, AgentOutputFormatter.failedData("failed", "MAX_DEPTH", error));
        }
        RuntimeBackgroundTaskRegistry.TreeQuotaDecision quota = registry.reserveTreeAgent(
                SubAgentContextFactory.rootSessionId(parent),
                SubAgentContextFactory.currentAgentId(parent),
                preferredAgentId);
        if (!quota.allowed()) {
            registry.releaseAgentRun(preferredAgentId);
            String error = "Agent 执行失败：" + quota.reason();
            return ToolResultPayload.failureFrom(
                    error, AgentOutputFormatter.failedData("failed", "TREE_QUOTA_EXCEEDED", error));
        }

        RuntimeBackgroundTask task;
        try {
            task = registry.registerLocalAgent(description, subagentType, prompt);
        } catch (RuntimeException e) {
            registry.releaseAgentRun(preferredAgentId);
            registry.rollbackTreeAgent(
                    SubAgentContextFactory.rootSessionId(parent),
                    SubAgentContextFactory.currentAgentId(parent), preferredAgentId);
            throw e;
        }
        RunCancellation taskCancel = task.getCancellation() != null
                ? task.getCancellation()
                : new RunCancellation();
        task.setCancellation(taskCancel);

        task.setAgentId(preferredAgentId);
        // childSessionId 由 agentId 确定性派生，与 SubAgentRunner 落库使用的完全一致；
        // 先写入 task，运行中/终态投影即可带上它，无需等待子会话行真正落库。
        final String childSessionId = SubAgentContextFactory.newChildSessionId(preferredAgentId);
        task.setChildSessionId(childSessionId);
        final String childRequestId = SubAgentContextFactory.newChildRequestId(preferredAgentId);
        task.setChildRequestId(childRequestId);
        String parentAgentId = parent.isSubAgent()
                ? parent.getSubAgentId()
                : StringUtils.defaultIfBlank(parent.getSessionId(), parent.getRequestId());
        String rootSessionId = StringUtils.defaultIfBlank(parent.getRootSessionId(), parent.getSessionId());
        task.setParentSessionId(parent.getSessionId());
        task.setParentRequestId(parent.getRequestId());
        task.setParentToolUseId(parentToolUseId);
        task.setParentAgentId(parentAgentId);
        task.setOwnerAgentId(parentAgentId);
        task.setRootSessionId(rootSessionId);
        task.setDelegationDepth((parent.getDelegationDepth() == null ? 0 : parent.getDelegationDepth()) + 1);
        task.setPhase(RuntimeBackgroundTask.PHASE_RUNNING);
        // 该入口始终提交到后台虚拟线程执行器；上游 task 池的 CallerRuns
        // 只代表 Agent 工具调用回到当前线程，不代表后台任务本身被内联执行。
        task.setExecutionMode(RuntimeBackgroundTask.EXECUTION_MODE_POOL);
        task.setClosingTurnCount(0);
        registry.bindAgentId(task.getId(), preferredAgentId);

        final String desc = description;
        final String pmt = prompt;
        final String type = subagentType;
        final String resumeId = resume ? resumeAgentId.trim() : null;
        final String taskId = task.getId();
        final String sessionKey = StringUtils.defaultIfBlank(parent.getSessionId(), parent.getRequestId());
        SessionAgentMailboxHub.queue(sessionKey, preferredAgentId);
        final SubAgentReadyGate readyGate = new SubAgentReadyGate();
        final AtomicBoolean unstartedCleaned = new AtomicBoolean(false);
        final String rootSessionIdForTask = StringUtils.defaultIfBlank(
                task.getRootSessionId(), SubAgentContextFactory.rootSessionId(parent));

        Future<?> future;
        try {
            future = BACKGROUND_EXECUTOR.submit(() -> {
            try {
                SubAgentResult result = subAgentRunner.run(
                        parent, desc, pmt, type, resumeId, taskCancel, preferredAgentId,
                        parentToolUseId, taskId, childRequestId, readyGate);
                if (!readyGate.isReady()) {
                    cleanupUnstartedTask(registry, task, parent, preferredAgentId, sessionKey,
                            unstartedCleaned);
                    return;
                }
                if (result == null) {
                    boolean stopped = taskCancel.isCancelled()
                            || RuntimeBackgroundTask.STATUS_STOPPED.equals(
                            registry.get(taskId).map(RuntimeBackgroundTask::getStatus).orElse(null));
                    result = SubAgentResult.builder()
                            .status(stopped ? SubAgentResult.STATUS_STOPPED : SubAgentResult.STATUS_FAILED)
                            .agentCreated(true)
                            .agentId(preferredAgentId)
                            .agentType(type)
                            .description(desc)
                            .prompt(pmt)
                            .childSessionId(childSessionId)
                            .childRequestId(childRequestId)
                            .content(registry.get(taskId).map(RuntimeBackgroundTask::getOutput).orElse(null))
                            .errorMsg(stopped ? null : "子 Agent 未返回执行结果")
                            .build();
                } else if (StringUtils.isBlank(result.getChildRequestId())) {
                    result.setChildRequestId(childRequestId);
                }
                final SubAgentResult settledResult = result;
                registry.bindAgentId(taskId, settledResult.getAgentId());
                if (taskCancel.isCancelled()
                        || RuntimeBackgroundTask.STATUS_STOPPED.equals(
                        registry.get(taskId).map(RuntimeBackgroundTask::getStatus).orElse(null))) {
                    // 父 run 取消时任务状态可能仍是 running；统一收敛为 stopped，避免重启后被当失败补投。
                    registry.stop(taskId);
                    registry.get(taskId).ifPresent(t -> {
                        if (StringUtils.isBlank(t.getOutput()) && StringUtils.isNotBlank(settledResult.getContent())) {
                            t.setOutput(settledResult.getContent());
                        }
                        if (StringUtils.isBlank(t.getAgentId())) {
                            t.setAgentId(settledResult.getAgentId());
                        }
                        t.setAgentType(settledResult.getAgentType());
                        t.setTotalToolUseCount(settledResult.getTotalToolUseCount());
                        t.setTotalDurationMs(settledResult.getTotalDurationMs());
                        t.setTotalTokens(settledResult.getTotalTokens());
                    });
                    SubAgentResult stopped = settledResult;
                    stopped.setStatus(SubAgentResult.STATUS_STOPPED);
                    // 子 Agent 已停止也要回传确定的终态，否则父 Agent 的 AgentList/轮询永远看不到完成。
                    boolean wakeHandled = notifyCompletion(parent, registry.get(taskId).orElse(task), parentToolUseId);
                    emitBackgroundSettlement(parent, parentToolUseId, toolName, desc, pmt, type, stopped, false,
                            runRegistry, childSessionId, childRequestId, false);
                    return;
                }
                if (settledResult.isCompleted()) {
                    registry.complete(taskId, settledResult);
                    RuntimeBackgroundTask completedTask = registry.get(taskId).orElse(task);
                    boolean wakeHandled = notifyCompletion(parent, completedTask, parentToolUseId);
                    emitBackgroundSettlement(parent, parentToolUseId, toolName, desc, pmt, type, settledResult, true,
                            runRegistry, childSessionId, childRequestId, !wakeHandled);
                } else if (settledResult.isWaiting()) {
                    // 候选回复只留在子会话；线程释放，父 Agent 继续等同一个逻辑任务。
                    registry.markWaiting(taskId);
                    BackgroundTaskWakePort wakePort = backgroundWakePort(parent);
                    if (wakePort != null) {
                        try {
                            wakePort.onInboxChanged(childSessionId);
                        } catch (Exception wakeError) {
                            log.warn("{} waiting subagent wake check failed taskId={}",
                                    parent.getRequestId(), taskId, wakeError);
                        }
                    }
                } else {
                    registry.fail(taskId, settledResult);
                    RuntimeBackgroundTask failedTask = registry.get(taskId).orElse(task);
                    boolean wakeHandled = notifyCompletion(parent, failedTask, parentToolUseId);
                    emitBackgroundSettlement(parent, parentToolUseId, toolName, desc, pmt, type, settledResult, false,
                            runRegistry, childSessionId, childRequestId, !wakeHandled);
                }
            } catch (Exception e) {
                if (!readyGate.isReady()) {
                    readyGate.fail(e);
                    log.warn("{} background subagent failed before ready taskId={}: {}",
                            parent.getRequestId(), taskId, e.getMessage());
                    cleanupUnstartedTask(registry, task, parent, preferredAgentId, sessionKey,
                            unstartedCleaned);
                    return;
                }
                log.error("{} background subagent failed taskId={}", parent.getRequestId(), taskId, e);
                if (taskCancel.isCancelled() || RuntimeBackgroundTask.STATUS_STOPPED.equals(
                        registry.get(taskId).map(RuntimeBackgroundTask::getStatus).orElse(null))) {
                    // TaskStop 取消：先登记终态，最后广播确定终态。
                    registry.stop(taskId);
                    SubAgentResult stopped = SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_STOPPED)
                            .agentCreated(true)
                            .agentId(preferredAgentId)
                            .agentType(type)
                            .description(desc)
                            .prompt(pmt)
                            .childSessionId(childSessionId)
                            .build();
                    boolean wakeHandled = notifyCompletion(parent, registry.get(taskId).orElse(task), parentToolUseId);
                    emitBackgroundSettlement(parent, parentToolUseId, toolName, desc, pmt, type, stopped, false,
                            runRegistry, childSessionId, childRequestId, false);
                    return;
                }
                String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                registry.fail(taskId, err);
                SubAgentResult failed = SubAgentResult.builder()
                        .status(SubAgentResult.STATUS_FAILED)
                        .agentCreated(true)
                        .agentId(preferredAgentId)
                        .agentType(type)
                        .description(desc)
                        .prompt(pmt)
                        .childSessionId(childSessionId)
                        .childRequestId(childRequestId)
                        .errorMsg(err)
                        .build();
                RuntimeBackgroundTask failedTask = registry.get(taskId).orElse(task);
                boolean wakeHandled = notifyCompletion(parent, failedTask, parentToolUseId);
                emitBackgroundSettlement(parent, parentToolUseId, toolName, desc, pmt, type, failed, false,
                        runRegistry, childSessionId, childRequestId, !wakeHandled);
            } finally {
                // 无论正常结束、取消还是异常，都必须释放 agentId 占位，否则该子 Agent 永远无法再次唤醒。
                if (readyGate.isReady()) {
                    RuntimeBackgroundTask current = registry.get(taskId).orElse(null);
                    if (current == null || !RuntimeBackgroundTask.STATUS_RUNNING.equals(current.getStatus())) {
                        registry.releaseTreeAgent(rootSessionIdForTask, preferredAgentId);
                    }
                    registry.releaseAgentRun(preferredAgentId);
                } else {
                    cleanupUnstartedTask(registry, task, parent, preferredAgentId, sessionKey,
                            unstartedCleaned);
                }
            }
            });
        } catch (RejectedExecutionException e) {
            // 执行器关闭等拒绝场景：必须结算已登记的 RUNNING 任务，否则 TaskOutput 永远等不到终态。
            log.warn("{} background subagent rejected, taskId={}, agentId={}",
                    parent.getRequestId(), taskId, preferredAgentId);
            cleanupUnstartedTask(registry, task, parent, preferredAgentId, sessionKey,
                    unstartedCleaned);
            String error = "Agent 执行失败：后台执行器拒绝启动";
            return ToolResultPayload.failureFrom(
                    error, AgentOutputFormatter.failedData("failed", "BACKGROUND_UNAVAILABLE", error));
        }
        registry.bindFuture(taskId, future);

        Runnable disposeReadyAbort = taskCancel.registerAbort(() ->
                readyGate.fail(new SubAgentReadyGate.SubAgentStartFailure(
                        "子 Agent 在就绪前被停止", "CANCELLED_BEFORE_READY")));
        List<Runnable> disposeParentAborts = new ArrayList<>();
        if (parent != null) {
            for (RunCancellation token : parent.getRunCancellationChain()) {
                disposeParentAborts.add(token.registerAbort(() -> {
                    taskCancel.cancel(RunCancellation.REASON_TASK_STOP);
                    readyGate.fail(new SubAgentReadyGate.SubAgentStartFailure(
                            "父 run 已停止，子 Agent 未能就绪", "CANCELLED_BEFORE_READY"));
                }));
            }
        }
        try {
            readyGate.await(SubAgentReadyGate.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            readyGate.fail(new SubAgentReadyGate.SubAgentStartFailure(
                    "等待子 Agent 就绪被中断", "INTERRUPTED", e));
            taskCancel.cancel(RunCancellation.REASON_TASK_STOP);
            cleanupUnstartedTask(registry, task, parent, preferredAgentId, sessionKey,
                    unstartedCleaned);
            String error = "Agent 执行失败：等待子 Agent 就绪被中断";
            return ToolResultPayload.failureFrom(
                    error, AgentOutputFormatter.failedData("failed", "INTERRUPTED", error));
        } catch (SubAgentReadyGate.SubAgentStartFailure e) {
            readyGate.fail(e);
            taskCancel.cancel(RunCancellation.REASON_TASK_STOP);
            cleanupUnstartedTask(registry, task, parent, preferredAgentId, sessionKey,
                    unstartedCleaned);
            SubAgentResult failedResult = e.result();
            String error = StringUtils.defaultIfBlank(
                    failedResult == null ? null : failedResult.getErrorMsg(), e.getMessage());
            String errorCode = StringUtils.defaultIfBlank(
                    failedResult == null ? null : failedResult.getErrorCode(), e.errorCode());
            return ToolResultPayload.failureFrom(
                    error, AgentOutputFormatter.failedData("failed", errorCode, error));
        } finally {
            disposeReadyAbort.run();
            for (Runnable dispose : disposeParentAborts) {
                dispose.run();
            }
        }
        return ToolResultPayload.builder()
                .llmData(AgentOutputFormatter.backgroundData(
                        preferredAgentId, subagentType, description, prompt, childSessionId))
                .childSessionId(childSessionId)
                .childRequestId(childRequestId)
                .failed(Boolean.FALSE)
                .build();
    }

    /**
     * 跨线程/跨 run 完成 WAITING 逻辑任务：父目标、toolCallId 和 registry 都从任务行恢复，
     * 不依赖最初派发线程的闭包。
     */
    public static Optional<RuntimeBackgroundTask> completePersistedTask(
            RuntimeBackgroundTask task,
            SubAgentResult result,
            CuteRuntimeDependencies dependencies,
            AgentExecutionRecorder recorder,
            IExecutionLedgerReadRepository readRepository) {
        return finishPersistedTask(task, result, dependencies, recorder, readRepository, true);
    }

    /** 后台收尾轮耗尽等无法继续执行的情况，按失败终态回传父 Agent。 */
    public static Optional<RuntimeBackgroundTask> failPersistedTask(
            RuntimeBackgroundTask task,
            SubAgentResult result,
            CuteRuntimeDependencies dependencies,
            AgentExecutionRecorder recorder,
            IExecutionLedgerReadRepository readRepository) {
        return finishPersistedTask(task, result, dependencies, recorder, readRepository, false);
    }

    private static Optional<RuntimeBackgroundTask> finishPersistedTask(
            RuntimeBackgroundTask task,
            SubAgentResult result,
            CuteRuntimeDependencies dependencies,
            AgentExecutionRecorder recorder,
            IExecutionLedgerReadRepository readRepository,
            boolean completed) {
        if (task == null || result == null || dependencies == null
                || StringUtils.isBlank(task.getParentSessionId())) {
            return Optional.empty();
        }
        // 子 Agent 与父 Agent 共享根会话的 registry；直接拿 parentSessionId 会在
        // 孙 Agent 场景下落到另一个 registry，导致任务查不到或重复实例。
        RuntimeBackgroundTaskRegistry registry = SessionBackgroundTaskHub.getOrCreate(
                StringUtils.defaultIfBlank(task.getRootSessionId(), task.getParentSessionId()),
                dependencies.getOptionalTasklistPersistencePort());
        RuntimeBackgroundTask current = registry.get(task.getId()).orElse(task);
        if (!RuntimeBackgroundTask.STATUS_RUNNING.equals(current.getStatus())) {
            settlePersistedChildRun(current, result, recorder, readRepository);
            return Optional.of(current);
        }
        settlePersistedChildRun(task, result, recorder, readRepository);
        if (SubAgentResult.STATUS_STOPPED.equals(result.getStatus())) {
            registry.stop(task.getId());
        } else if (completed) {
            registry.complete(task.getId(), result);
        } else {
            registry.fail(task.getId(), result);
        }
        RuntimeBackgroundTask settled = registry.get(task.getId()).orElse(current);
        AgentContext parent = AgentContext.builder()
                .sessionId(settled.getParentSessionId())
                .requestId(settled.getParentRequestId())
                .rootSessionId(StringUtils.defaultIfBlank(
                        settled.getRootSessionId(), settled.getParentSessionId()))
                .runtimeDependencies(dependencies)
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
        notifyCompletion(parent, settled, settled.getParentToolUseId());
        registry.releaseTreeAgent(settled.getRootSessionId(), settled.getAgentId());
        return Optional.of(settled);
    }

    /**
     * 停止结算专用：不依赖 worker 线程是否退出，按任务行补发终态通知并修正子 run 终态。
     * <p>只处理已终态任务；任务仍是 running 时交给 worker / 看门狗。</p>
     */
    public static void notifyTerminalTask(String taskId,
                                          String rootSessionId,
                                          CuteRuntimeDependencies dependencies,
                                          AgentExecutionRecorder recorder,
                                          IExecutionLedgerReadRepository readRepository) {
        if (StringUtils.isBlank(taskId) || dependencies == null) {
            return;
        }
        RuntimeBackgroundTaskRegistry registry = SessionBackgroundTaskHub.getOrCreate(
                StringUtils.defaultIfBlank(rootSessionId, null),
                dependencies.getOptionalTasklistPersistencePort());
        RuntimeBackgroundTask task = registry.get(taskId).orElse(null);
        if (task == null || RuntimeBackgroundTask.STATUS_RUNNING.equals(task.getStatus())) {
            return;
        }
        String parentSessionId = task.getParentSessionId();
        if (StringUtils.isBlank(parentSessionId)) {
            return;
        }
        AgentContext parent = AgentContext.builder()
                .sessionId(parentSessionId)
                .requestId(task.getParentRequestId())
                .rootSessionId(StringUtils.defaultIfBlank(task.getRootSessionId(), parentSessionId))
                .runtimeDependencies(dependencies)
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
        SubAgentResult terminalResult = SubAgentResult.builder()
                .status(RuntimeBackgroundTask.STATUS_COMPLETED.equals(task.getStatus())
                        ? SubAgentResult.STATUS_COMPLETED
                        : RuntimeBackgroundTask.STATUS_STOPPED.equals(task.getStatus())
                        ? SubAgentResult.STATUS_STOPPED
                        : SubAgentResult.STATUS_FAILED)
                .agentId(task.getAgentId())
                .agentType(task.getAgentType())
                .description(task.getDescription())
                .prompt(task.getPrompt())
                .childSessionId(task.getChildSessionId())
                .childRequestId(task.getChildRequestId())
                .content(task.getOutput())
                .totalToolUseCount(task.getTotalToolUseCount() == null ? 0 : task.getTotalToolUseCount())
                .totalDurationMs(task.getTotalDurationMs() == null ? 0L : task.getTotalDurationMs())
                .totalTokens(task.getTotalTokens())
                .errorMsg(task.getErrorMsg())
                .build();
        settlePersistedChildRun(task, terminalResult, recorder, readRepository);
        notifyCompletion(parent, task, task.getParentToolUseId());
        registry.releaseTreeAgent(task.getRootSessionId(), task.getAgentId());
    }

    private static void settlePersistedChildRun(RuntimeBackgroundTask task,
                                                SubAgentResult result,
                                                AgentExecutionRecorder recorder,
                                                IExecutionLedgerReadRepository readRepository) {
        if (task == null || result == null || StringUtils.isBlank(task.getChildSessionId())
                || recorder == null || readRepository == null) {
            return;
        }
        String childRequestId = StringUtils.firstNonBlank(
                task.getChildRequestId(), result.getChildRequestId());
        if (StringUtils.isBlank(childRequestId)) {
            log.warn("skip persisted child run correction without childRequestId taskId={}", task.getId());
            return;
        }
        DialogueRun run = readRepository.queryRunByRequestId(childRequestId);
        if (run == null || run.getId() == null) {
            return;
        }
        int targetStatus = toRunStatus(task.getStatus(), result.getStatus());
        if (run.getStatus() == targetStatus) {
            return;
        }
        String summary = StringUtils.defaultIfBlank(
                result.getContent(),
                StringUtils.defaultIfBlank(task.getOutput(), run.getFinalSummaryText()));
        LocalDateTime finishedAt = resolveFinishedAt(task);
        try {
            if (run.isTerminal()) {
                recorder.finishRunWithoutTimeline(DialogueRunFinishRecord.builder()
                        .runId(run.getId())
                        .requestId(run.getRequestId())
                        .status(targetStatus)
                        .finalSummaryText(summary)
                        .errorCode(targetStatus == ExecutionLedgerConstants.STATUS_STOPPED
                                ? "TASK_STOP"
                                : run.getErrorCode())
                        .errorMsg(result.getErrorMsg())
                        .finishedAt(finishedAt)
                        .build());
                return;
            }
            recorder.finishRun(DialogueRunFinishRecord.builder()
                    .runId(run.getId())
                    .requestId(run.getRequestId())
                    .status(targetStatus)
                    .finalSummaryText(summary)
                    .errorCode(targetStatus == ExecutionLedgerConstants.STATUS_STOPPED
                            ? "TASK_STOP"
                            : run.getErrorCode())
                    .errorMsg(result.getErrorMsg())
                    .finishedAt(finishedAt)
                    .build());
        } catch (RuntimeException e) {
            log.warn("persisted child run correction failed taskId={} childRequestId={}",
                    task.getId(), childRequestId, e);
        }
    }

    private static int toRunStatus(String taskStatus, String resultStatus) {
        if (RuntimeBackgroundTask.STATUS_COMPLETED.equals(taskStatus)
                || SubAgentResult.STATUS_COMPLETED.equals(resultStatus)) {
            return ExecutionLedgerConstants.STATUS_SUCCESS;
        }
        if (RuntimeBackgroundTask.STATUS_STOPPED.equals(taskStatus)
                || SubAgentResult.STATUS_STOPPED.equals(resultStatus)) {
            return ExecutionLedgerConstants.STATUS_STOPPED;
        }
        return ExecutionLedgerConstants.STATUS_FAILED;
    }

    public static boolean shouldSettleParentStream(AgentContext parent) {
        if (!shouldReleaseParentRun(parent)) {
            return false;
        }
        RuntimeBackgroundTaskRegistry registry = parent == null
                ? null
                : parent.sessionControl().getBackgroundTasks();
        if (registry != null && !registry.listRunning().isEmpty()) {
            return false;
        }
        SessionInboxPort inbox = parent == null ? null : parent.sessionInboxPort();
        if (inbox == null) {
            return true;
        }
        try {
            return !inbox.hasDeliverableKindExceptRun(parent.getSessionId(),
                    SessionInboxItem.KIND_USER_MESSAGE, parent.getRequestId())
                    && !inbox.hasDeliverableKindExceptRun(parent.getSessionId(),
                    SessionInboxItem.KIND_BACKGROUND_NOTIFICATION, parent.getRequestId());
        } catch (Exception e) {
            log.warn("session inbox outstanding check failed sessionId={} requestId={}",
                    parent.getSessionId(), parent.getRequestId(), e);
            return true;
        }
    }

    private static boolean shouldReleaseParentRun(AgentContext parent) {
        return parent != null && parent.isTurnClosed();
    }

    /**
     * 后台任务到达终态：入队模型可见通知，并询问应用层是否接管续跑。
     *
     * @return true 表示续跑已被接管（调用方不要发 stream_settle）
     */
    private static boolean notifyCompletion(AgentContext parent,
                                            RuntimeBackgroundTask task,
                                            String parentToolUseId) {
        if (parent == null || task == null) {
            return false;
        }
        publishUiSettlement(parent, task, parentToolUseId);
        // spawn 账本收口：最新轮次写入本轮报告，旧轮次报告不变。
        if (parent.getRuntimeDependencies() != null
                && parent.getRuntimeDependencies().getOptionalSubagentLedgerRepository() != null
                && StringUtils.isNotBlank(task.getAgentId())) {
            try {
                parent.getRuntimeDependencies().getOptionalSubagentLedgerRepository()
                        .completeLatestSpawn(task.getAgentId(),
                                RuntimeBackgroundTask.STATUS_COMPLETED.equals(task.getStatus())
                                        ? "completed"
                                        : RuntimeBackgroundTask.STATUS_STOPPED.equals(task.getStatus())
                                                ? "cancelled" : "failed",
                                StringUtils.defaultIfBlank(task.getOutput(), task.getErrorMsg()));
            } catch (RuntimeException e) {
                log.warn("complete spawn ledger failed agentId={}", task.getAgentId(), e);
            }
        }
        CuteRuntimeDependencies deps = parent.getRuntimeDependencies();
        if (deps != null && deps.getCuteConfig() != null
                && !deps.getCuteConfig().isBackgroundAutoContinuation()) {
            if (RuntimeBackgroundTask.STATUS_STOPPED.equals(task.getStatus())) {
                parent.requireBackgroundTasks().markNotified(List.of(task.getId()));
            }
            return false;
        }
        // running 不产生通知；stopped 也要回传确定终态，避免父 Agent 永久等待。
        if (!RuntimeBackgroundTask.STATUS_COMPLETED.equals(task.getStatus())
                && !RuntimeBackgroundTask.STATUS_FAILED.equals(task.getStatus())
                && !RuntimeBackgroundTask.STATUS_STOPPED.equals(task.getStatus())
                && !RuntimeBackgroundTask.STATUS_LOST.equals(task.getStatus())) {
            return false;
        }
        if (!parent.requireBackgroundTasks().claimNotification(task.getId())) {
            return false;
        }
        String sessionKey = SessionBackgroundTaskHub.keyFor(parent.getSessionId(), parent.getRequestId());
        TaskNotification notification = TaskNotification.from(task, parentToolUseId);
        SessionInboxPort inbox = deps == null ? null : deps.getOptionalSessionInboxPort();
        if (inbox != null) {
            try {
                inbox.offer(SessionInboxItem.builder()
                        .sessionId(parent.getSessionId())
                        .kind(SessionInboxItem.KIND_BACKGROUND_NOTIFICATION)
                        .visibility(SessionInboxItem.VISIBILITY_MODEL_ONLY)
                        .state(SessionInboxItem.STATE_PENDING)
                        .idempotencyKey("background:" + task.getId())
                        .payloadJson(SessionInboxPayloads.backgroundNotification(notification))
                        .sourceRunId(parent.getRequestId())
                        .build());
            } catch (Exception e) {
                // 通知仍会进入进程内队列；后台任务表的 notified=0 负责下一次补投。
                log.warn("persist session inbox background notification failed taskId={}", task.getId(), e);
            }
        }
        // 进程内队列保留为即时唤醒提示；数据库 Inbox 才负责跨 run/重启补投。
        SessionNotificationHub.offer(sessionKey, notification);
        BackgroundTaskWakePort wakePort = deps == null ? null : deps.getOptionalBackgroundTaskWakePort();
        if (wakePort == null) {
            return false;
        }
        try {
            return wakePort.onBackgroundTaskCompleted(new BackgroundTaskCompletionEvent(
                    parent.getSessionId(),
                    parent.getRequestId(),
                    task.getId(),
                    task.getAgentId(),
                    task.getChildSessionId(),
                    task.getStatus(),
                    task.getDescription()));
        } catch (Exception e) {
            log.warn("background wake decision failed taskId={}", task.getId(), e);
            return false;
        }
    }

    private static void publishUiSettlement(AgentContext parent,
                                            RuntimeBackgroundTask task,
                                            String parentToolUseId) {
        CuteRuntimeDependencies deps = parent.getRuntimeDependencies();
        BackgroundTaskUiSettlementPort port = deps == null
                ? null : deps.getOptionalBackgroundTaskUiSettlementPort();
        if (port == null || StringUtils.isBlank(parent.getSessionId())) {
            return;
        }
        try {
            port.publishSettled(new BackgroundTaskUiSettlementEvent(
                    parent.getSessionId(),
                    StringUtils.defaultIfBlank(task.getParentRequestId(), parent.getRequestId()),
                    StringUtils.defaultIfBlank(parentToolUseId, task.getParentToolUseId()),
                    task.getId(),
                    task.getStatus(),
                    task.getErrorMsg(),
                    task.getChildSessionId(),
                    task.getChildRequestId(),
                    task.getEndedAtMs()));
        } catch (RuntimeException e) {
            log.warn("background ui settlement publish failed taskId={}", task.getId(), e);
        }
    }

    private static LocalDateTime resolveFinishedAt(RuntimeBackgroundTask task) {
        if (task != null && task.getEndedAtMs() != null) {
            return LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(task.getEndedAtMs()),
                    ZoneId.systemDefault());
        }
        return LocalDateTime.now();
    }

    private static void emitBackgroundSettlement(AgentContext parent,
                                                 String parentToolUseId,
                                                 String parentToolName,
                                                 String description,
                                                 String prompt,
                                                 String subagentType,
                                                 SubAgentResult result,
                                                 boolean completed,
                                                 ActiveAgentRunRegistry runRegistry,
                                                 String childSessionId,
                                                 String childRequestId,
                                                 boolean settleAllowed) {
        if (parent == null) {
            return;
        }
        Printer printer = parent.getPrinter();
        if (printer == null) {
            return;
        }
        String toolName = StringUtils.defaultIfBlank(parentToolName, AgentDispatchTool.NAME);
        try {
            if (StringUtils.isNotBlank(parentToolUseId)) {
                Map<String, Object> data = result == null
                        ? new LinkedHashMap<>()
                        : SubAgentObservationBuilder.buildInternal(result);
                if (StringUtils.isNotBlank(childSessionId)) {
                    data.put("childSessionId", childSessionId);
                }
                if (StringUtils.isNotBlank(childRequestId)) {
                    data.put("childRequestId", childRequestId);
                }
                if (result == null) {
                    data.put("status", completed
                            ? SubAgentResult.STATUS_COMPLETED
                            : SubAgentResult.STATUS_FAILED);
                    data.put("description", description);
                    data.put("agentType", subagentType);
                } else if (!completed && StringUtils.isBlank(String.valueOf(data.get("status")))) {
                    data.put("status", SubAgentResult.STATUS_FAILED);
                }

                Map<String, Object> toolParam = new LinkedHashMap<>();
                toolParam.put("description", description);
                toolParam.put("prompt", prompt);
                toolParam.put("subagent_type",
                        StringUtils.defaultIfBlank(subagentType, SubAgentRegistry.TYPE_GENERAL_PURPOSE));
                toolParam.put("run_in_background", true);

                String observation = ToolObservationSerializer.serializeSuccess(data);
                ToolResultStreamPayload toolResult = ToolResultStreamPayload.builder()
                        .toolName(toolName)
                        .toolCallId(parentToolUseId)
                        .toolParam(toolParam)
                        .toolResult(observation)
                        .build();
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("run_in_background", true);
                extra.put("status", completed
                        ? "success"
                        : SubAgentResult.STATUS_STOPPED.equals(result == null ? null : result.getStatus())
                        ? SubAgentResult.STATUS_STOPPED
                        : "failed");
                extra.put("isFinal", true);
                printer.send(parentToolUseId, "tool_result", toolResult, extra, null, true);
            }
            if (settleAllowed && shouldReleaseParentRun(parent)) {
                // 没有 wake port 时 Inbox 无法自动续跑；此时必须关流，避免客户端永久等待。
                if (shouldSettleParentStream(parent) || backgroundWakePort(parent) == null) {
                    Map<String, Object> settle = new LinkedHashMap<>();
                    settle.put("reason", "background_idle");
                    printer.send("stream_settle", settle);
                }
                if (runRegistry != null && StringUtils.isNotBlank(parent.getRequestId())) {
                    runRegistry.end(parent.getRequestId());
                    notifyRunSettled(parent);
                }
            }
        } catch (Exception e) {
            log.debug("background settlement emit skipped: {}", e.getMessage());
        }
    }

    private static void notifyRunSettled(AgentContext parent) {
        BackgroundTaskWakePort wakePort = backgroundWakePort(parent);
        if (wakePort == null) {
            return;
        }
        try {
            wakePort.onRunSettled(parent.getSessionId(), parent.getRequestId());
        } catch (Exception e) {
            log.warn("background settlement wake check failed sessionId={} requestId={}",
                    parent.getSessionId(), parent.getRequestId(), e);
        }
    }

    private static BackgroundTaskWakePort backgroundWakePort(AgentContext parent) {
        CuteRuntimeDependencies deps = parent == null ? null : parent.getRuntimeDependencies();
        return deps == null ? null : deps.getOptionalBackgroundTaskWakePort();
    }

    private static void cleanupUnstartedTask(RuntimeBackgroundTaskRegistry registry,
                                             RuntimeBackgroundTask task,
                                             AgentContext parent,
                                             String agentId,
                                             String sessionKey,
                                             AtomicBoolean cleaned) {
        if (registry == null || task == null || StringUtils.isBlank(task.getId())) {
            return;
        }
        if (cleaned != null && !cleaned.compareAndSet(false, true)) {
            return;
        }
        registry.remove(task.getId());
        registry.rollbackTreeAgent(
                StringUtils.defaultIfBlank(
                        task.getRootSessionId(), SubAgentContextFactory.rootSessionId(parent)),
                SubAgentContextFactory.currentAgentId(parent),
                agentId);
        registry.releaseAgentRun(agentId);
        SessionAgentMailboxHub.evict(sessionKey, agentId);
    }
}
