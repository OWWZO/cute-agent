package org.wwz.ai.application.agent.run;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.CancelReason;
import org.wwz.ai.domain.agent.runtime.cancel.CancelRequest;
import org.wwz.ai.domain.agent.runtime.cancel.CancelResult;
import org.wwz.ai.domain.agent.runtime.cancel.CancelScope;
import org.wwz.ai.domain.agent.runtime.cancel.RunCanceller;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.service.execute.support.ReactTurnCloseSupport;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 用户主动停止本轮 Agent run（协作式取消）。
 */
@Slf4j
@Service
public class AgentRunStopApplicationService {

    private final ActiveAgentRunRegistry activeAgentRunRegistry;
    private final AgentRunLaunchGate agentRunLaunchGate;
    private final AgentExecutionRecorder agentExecutionRecorder;
    private final IExecutionLedgerReadRepository executionLedgerReadRepository;
    private final SessionProjectionService sessionProjectionService;

    @Autowired(required = false)
    private SessionInboxPort sessionInboxPort;

    @Autowired(required = false)
    private RunCanceller runCanceller;

    @Autowired
    public AgentRunStopApplicationService(ActiveAgentRunRegistry activeAgentRunRegistry,
                                          AgentRunLaunchGate agentRunLaunchGate,
                                          AgentExecutionRecorder agentExecutionRecorder,
                                          IExecutionLedgerReadRepository executionLedgerReadRepository,
                                          SessionProjectionService sessionProjectionService) {
        this.activeAgentRunRegistry = activeAgentRunRegistry;
        this.agentRunLaunchGate = agentRunLaunchGate;
        this.agentExecutionRecorder = agentExecutionRecorder;
        this.executionLedgerReadRepository = executionLedgerReadRepository;
        this.sessionProjectionService = sessionProjectionService;
    }

    /**
     * 兼容旧测试/无账本补偿的构造入口；生产注入始终使用完整构造器。
     */
    public AgentRunStopApplicationService(ActiveAgentRunRegistry activeAgentRunRegistry,
                                          AgentRunLaunchGate agentRunLaunchGate) {
        this(activeAgentRunRegistry, agentRunLaunchGate, null, null, null);
    }

    public Map<String, Object> stop(String sessionId, String requestId) {
        // 停止先置取消令牌（在途模型请求会立刻 dispose / cancel），再写 stopped ledger。
        // launch 尚未开始时直接摘掉注册；已经启动则保留令牌，等 bindContext 把同一令牌注入 context。
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("requestId", requestId);
        result.put("sessionId", sessionId);

        if (StringUtils.isBlank(requestId)) {
            result.put("stopped", false);
            result.put("message", "requestId 不能为空");
            return result;
        }

        Optional<ActiveAgentRunRegistry.ActiveRun> found = activeAgentRunRegistry.find(requestId);
        if (found.isEmpty()) {
            // 进程重启/崩溃后内存里的 ActiveRun 已经消失，但账本可能仍是 RUNNING。
            // 停止是用户可见操作，必须按账本做幂等补偿，不能只回一句“未找到”。
            LedgerStopResult ledgerResult = settleStoppedRunFromLedger(sessionId, requestId);
            result.put("stopped", ledgerResult != LedgerStopResult.NOT_FOUND);
            result.put("message", switch (ledgerResult) {
                case SETTLED -> "已按账本补偿停止";
                case ALREADY_TERMINAL -> "run 已结束";
                case NOT_FOUND -> "未找到进行中的 run（可能已结束）";
            });
            return result;
        }

        ActiveAgentRunRegistry.ActiveRun run = found.get();
        if (StringUtils.isNotBlank(sessionId)
                && StringUtils.isNotBlank(run.getSessionId())
                && !sessionId.equals(run.getSessionId())) {
            result.put("stopped", false);
            result.put("message", "sessionId 与 run 不匹配");
            return result;
        }

        // 用户 stop 与 TaskStop 共用同一套取消/结算入口，只有 scope/reason 不同。
        boolean first;
        if (runCanceller != null) {
            CancelResult cancelResult = runCanceller.cancel(CancelRequest.builder()
                    .scope(CancelScope.ROOT)
                    .reason(CancelReason.USER_STOP)
                    .sessionId(sessionId)
                    .requestId(requestId)
                    .build());
            first = cancelResult.cancelled();
        } else {
            first = activeAgentRunRegistry.cancel(requestId, RunCancellation.REASON_USER_STOP);
        }
        if (sessionInboxPort != null) {
            try {
                sessionInboxPort.holdPendingUserMessages(sessionId);
            } catch (Exception e) {
                log.warn("hold session inbox failed sessionId={} requestId={}", sessionId, requestId, e);
            }
        }
        boolean launchStillPending = agentRunLaunchGate.cancel(requestId);
        AgentContext ctx = run.getAgentContext();
        if (ctx == null && launchStillPending) {
            activeAgentRunRegistry.end(requestId);
        }
        boolean settledWithoutContext = false;
        if (ctx != null) {
            // finishRun 只记录一次用户停止事实，Printer 通知是即时 UI 反馈，两者职责不同，
            // 不能用关闭 SSE 代替 ledger 状态迁移。
            try {
                // 停止也是账本事实：暂停后刷新页面仍要看到同一句停止说明。
                // 这里不能写 null，否则运行循环来不及收口时，冷回放会丢失这句终答。
                ExecutionLedgerRunSupport.finishRun(
                        ctx,
                        ExecutionLedgerConstants.STATUS_STOPPED,
                        ReactTurnCloseSupport.STOPPED_USER_FACING_ANSWER,
                        "USER_STOP",
                        "用户停止本轮对话");
            } catch (Exception e) {
                log.error("finish stopped run ledger failed, requestId={}", requestId, e);
            }
            notifyStopped(ctx);
        } else {
            // 停止可能落在 Prepare 阶段：此时 AgentContext 还没绑定，但 run 已经
            // 建了账本行。先把停止事实落账本并刷新活投影，前端不用等 run 循环
            // 走到 Close；如果账本行还没建出来，则保留流，等 run 循环自己收口。
            settledWithoutContext =
                    settleStoppedRunFromLedger(sessionId, requestId) != LedgerStopResult.NOT_FOUND;
        }

        AgentMessageStream stream = run.getStream();
        // 用户主动停止无条件关流结算，不再被 backgroundRunning 挡住：
        // deferBackgroundSettle 只管正常 root 完成时是否留流等后台推送，
        // 不管用户 stop。关流只是传输层收口，后台子 Agent / shell 任务的
        // 终态仍落账本 + inbox，不因关流被误杀或丢失。
        // ctx 还没有、账本也还没有可结算的 run 时，绝不能提前关流：
        // 关掉后 run 循环随后写出的停止结果就再也没有通道，活投影会永远停在
        // “工作中”。等 run 循环写账本、发 result 后由它自己 complete。
        boolean canCloseNow = ctx != null || launchStillPending || settledWithoutContext;
        if (stream != null && canCloseNow) {
            try {
                stream.complete();
            } catch (Exception e) {
                log.warn("complete stream after stop failed, requestId={}", requestId, e);
            }
        }

        result.put("stopped", true);
        result.put("firstCancel", first);
        result.put("message", first ? "已请求停止" : "run 已在停止中");
        return result;
    }

    /**
     * 单独停止一个子 Agent，不连带父 run 与同树其他子 Agent。
     *
     * <p>子 run 在 {@code SubAgentRunner.registerChildRun} 注册进
     * {@link ActiveAgentRunRegistry} 并绑定子上下文，所以能按 childRequestId /
     * childSessionId 定位并以 AGENT scope 取消（ROOT scope 会扩到整棵树）。
     * 归属校验：子 run 的树根必须等于调用方声明的父会话，防拿 child id 停别人会话。
     * 后台子 Agent 还要停掉后台任务行，否则父侧 TaskOutput / 完成通知会一直等。
     * 同步子 Agent 没有后台任务行，取消令牌即全部。</p>
     */
    public Map<String, Object> stopChild(String parentSessionId,
                                         String childSessionId,
                                         String childRequestId,
                                         String agentId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", parentSessionId);
        result.put("childSessionId", childSessionId);
        result.put("childRequestId", childRequestId);
        if (StringUtils.isBlank(parentSessionId)
                || (StringUtils.isBlank(childSessionId)
                && StringUtils.isBlank(childRequestId)
                && StringUtils.isBlank(agentId))) {
            result.put("stopped", false);
            result.put("message", "sessionId 与子 Agent 标识不能为空");
            return result;
        }

        Optional<ActiveAgentRunRegistry.ActiveRun> found =
                StringUtils.isNotBlank(childRequestId)
                        ? activeAgentRunRegistry.find(childRequestId)
                        : activeAgentRunRegistry.findBySessionId(childSessionId);
        if (found.isEmpty()) {
            // 子 run 不在活跃表：可能刚结束，也可能只剩后台任务行。
            // 后台任务行属于父会话 registry，停掉它仍是真停止（取消钩子在行上）。
            boolean backgroundStopped = stopBackgroundTask(
                    parentSessionId, childSessionId, agentId) != null;
            result.put("stopped", backgroundStopped);
            result.put("message", backgroundStopped
                    ? "已请求停止该子 Agent"
                    : "未找到进行中的子 Agent（可能已结束）");
            return result;
        }

        ActiveAgentRunRegistry.ActiveRun run = found.get();
        if (StringUtils.isNotBlank(childSessionId)
                && !childSessionId.equals(run.getSessionId())) {
            result.put("stopped", false);
            result.put("message", "childSessionId 与子 run 不匹配");
            return result;
        }
        String rootSessionId = activeAgentRunRegistry.resolveRootSessionId(run);
        if (!parentSessionId.equals(rootSessionId)) {
            result.put("stopped", false);
            result.put("message", "该子 Agent 不属于当前会话");
            return result;
        }

        String backgroundTaskId = stopBackgroundTask(
                parentSessionId, run.getSessionId(), agentId);
        boolean first;
        if (runCanceller != null) {
            CancelResult cancelResult = runCanceller.cancel(CancelRequest.builder()
                    .scope(CancelScope.AGENT)
                    .reason(CancelReason.TASK_STOP)
                    .sessionId(run.getSessionId())
                    .requestId(run.getRequestId())
                    .agentId(agentId)
                    .taskId(backgroundTaskId)
                    .build());
            first = cancelResult.cancelled();
        } else {
            first = activeAgentRunRegistry.cancel(
                    run.getRequestId(), RunCancellation.REASON_TASK_STOP);
        }
        result.put("stopped", true);
        result.put("firstCancel", first);
        result.put("childSessionId", run.getSessionId());
        result.put("childRequestId", run.getRequestId());
        result.put("message", first ? "已请求停止该子 Agent" : "该子 Agent 已在停止中");
        return result;
    }

    /**
     * 停掉父会话后台任务表里对应的子 Agent 行，返回 taskId（没有则 null）。
     * 只 peek 不创建 registry：查不到说明不是后台子 Agent 或已清理，不该有副作用。
     */
    private String stopBackgroundTask(String parentSessionId,
                                      String childSessionId,
                                      String agentId) {
        RuntimeBackgroundTaskRegistry registry =
                SessionBackgroundTaskHub.peek(parentSessionId);
        if (registry == null) {
            return null;
        }
        Optional<RuntimeBackgroundTask> task = Optional.empty();
        if (StringUtils.isNotBlank(childSessionId)) {
            task = registry.findActiveByChildSessionId(childSessionId);
        }
        if (task.isEmpty() && StringUtils.isNotBlank(agentId)) {
            task = registry.findLatestByAgentId(agentId)
                    .filter(item -> RuntimeBackgroundTask.STATUS_RUNNING
                            .equals(item.getStatus()));
        }
        if (task.isEmpty()) {
            return null;
        }
        registry.stopIfRunning(task.get().getId());
        return task.get().getId();
    }

    private LedgerStopResult settleStoppedRunFromLedger(String sessionId, String requestId) {
        try {
            DialogueRun run = executionLedgerReadRepository.queryRunByRequestId(requestId);
            if (run == null || run.getId() == null) {
                return LedgerStopResult.NOT_FOUND;
            }
            if (!run.isRunning()) {
                // 已经终态：不覆盖既有结果，只让投影重新读一次账本。
                sessionProjectionService.resync(sessionId);
                return LedgerStopResult.ALREADY_TERMINAL;
            }
            agentExecutionRecorder.finishRun(DialogueRunFinishRecord.builder()
                    .runId(run.getId())
                    .requestId(requestId)
                    .status(ExecutionLedgerConstants.STATUS_STOPPED)
                    .finalSummaryText(ReactTurnCloseSupport.STOPPED_USER_FACING_ANSWER)
                    .errorCode("USER_STOP")
                    .errorMsg("用户停止本轮对话")
                    .build());
            sessionProjectionService.resync(sessionId);
            return LedgerStopResult.SETTLED;
        } catch (Exception e) {
            // 停止是用户可见操作：账本补偿失败不能反过来让 /stop 500；
            // 保留流给 run 循环收口即可。
            log.warn("settle stopped run from ledger failed sessionId={} requestId={}",
                    sessionId, requestId, e);
            return LedgerStopResult.NOT_FOUND;
        }
    }

    private enum LedgerStopResult {
        SETTLED,
        ALREADY_TERMINAL,
        NOT_FOUND
    }

    private void notifyStopped(AgentContext ctx) {
        Printer printer = ctx.getPrinter();
        if (printer == null) {
            return;
        }
        // 停止收口可能已先于 /stop 请求写账本并发出停止提示；
        // 同一 run 只允许一次停止提示，避免前端收到两条“已停止”。
        if (!ctx.markStopNotified()) {
            return;
        }
        try {
            printer.sendWithResultMap(
                    "result",
                    ReactTurnCloseSupport.STOPPED_USER_FACING_ANSWER,
                    Map.of("runStatus", "stopped")
            );
        } catch (Exception e) {
            log.debug("send stop result skipped, requestId={}", ctx.getRequestId());
        }
    }
}
