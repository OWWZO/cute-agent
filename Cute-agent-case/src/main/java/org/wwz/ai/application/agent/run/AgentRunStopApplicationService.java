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
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.StreamSettlePolicy;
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
        // 对齐 ZCode「账本权威、流可断」（默认）：停止即关流，后台子 Agent 终态只落账本；
        // deferBackgroundSettle=true 时保持旧行为：后台在飞则留着流等 stream_settle。
        boolean backgroundRunning = StreamSettlePolicy.deferBackgroundSettle()
                && SessionBackgroundTaskHub.hasRunning(
                        SessionBackgroundTaskHub.keyFor(run.getSessionId(), requestId));
        // ctx 还没有、账本也还没有可结算的 run 时，绝不能提前关流：
        // 关掉后 run 循环随后写出的停止结果就再也没有通道，活投影会永远停在
        // “工作中”。等 run 循环写账本、发 result 后由它自己 complete。
        boolean canCloseNow = ctx != null || launchStillPending || settledWithoutContext;
        if (stream != null && canCloseNow && !backgroundRunning) {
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
