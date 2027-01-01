package org.wwz.ai.domain.agent.service.execute.support;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.memory.ltm.LtmTurnSyncSupport;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReActAgent;
import org.wwz.ai.domain.agent.runtime.artifact.TaskSummaryArtifactProtocol;
import org.wwz.ai.domain.agent.runtime.budget.RunBudget;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.TaskSummaryResult;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.common.cuteui.CuteUiCatalogLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * React / PlanSolve 共用收口：发 result、结束 ledger、投影 context chain / LTM / workspace read-state。
 */
@Slf4j
@Component
public class ReactTurnCloseSupport {

    public static final String STOPPED_USER_FACING_ANSWER =
            ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY;

    private static final String USER_STOP_MESSAGE = "用户停止本轮对话";
    private static final String PARENT_STOP_MESSAGE = "父 run 已取消，连带停止";

    @Resource
    private SessionContextChainService sessionContextChainService;

    @Resource
    private WorkspaceReadStateStore workspaceReadStateStore;

    @Resource
    private CuteUiCatalogLoadStateStore cuteUiCatalogLoadStateStore;

    @Resource
    private SkillViewLoadStateStore skillViewLoadStateStore;

    /**
     * 两个 Close 节点的公共收口入口。
     * <p>
     * React 与 PlanSolve 的 Close 节点各有自己的 DynamicContext 泛型（wrench 策略树
     * 要求节点绑定各自的上下文类型），但节点体逐字相同，只有链路名前缀、异常文案与
     * ledger 入口标识三个字符串不同。这里收掉节点体，两个节点只传自己的标识。
     *
     * @param linkName 链路名，用于日志与异常消息定位（"React" / "PlanSolve"）
     * @param entryAgent ledger 入口标识（ENTRY_AGENT_REACT / ENTRY_AGENT_PLAN_SOLVE）
     */
    public void closeFromNode(AgentContext agentContext,
                              ReActAgent executor,
                              String finalAnswer,
                              String linkName,
                              String entryAgent) {
        if (agentContext == null || executor == null) {
            throw new IllegalStateException(linkName + " Close: agentContext/executor is null, Run must run first.");
        }
        if (agentContext.isRunCancelled()) {
            closeStoppedTurn(agentContext);
            return;
        }
        closeSuccessfulTurn(agentContext, executor, finalAnswer, entryAgent);
    }

    public void closeSuccessfulTurn(AgentContext agentContext,
                                    ReActAgent executor,
                                    String rawFinalAnswer,
                                    String entryAgent) {
        if (agentContext == null) {
            throw new IllegalStateException("agentContext is null");
        }
        if (agentContext.isRunCancelled()) {
            // 取消信号已经发生：成功收口必须让位给停止终态，不能用兜底终答
            // 把“用户暂停”伪装成“任务已完成”。
            closeStoppedTurn(agentContext);
            return;
        }
        if (agentContext.isTurnClosed()) {
            // 停止服务或其它终态收口已经先到；迟到成功回调不能重复发终答。
            return;
        }
        persistWorkspaceReadState(agentContext);
        persistCuteUiCatalogState(agentContext);
        persistSkillViewLoadState(agentContext);

        TaskSummaryResult result = TaskSummaryArtifactProtocol.resolveForDelivery(
                StringUtils.defaultString(rawFinalAnswer),
                agentContext.getVisibleArtifactBindings()
        );

        String taskSummary = StringUtils.defaultString(result.getTaskSummary());
        Map<String, Object> taskResult = TaskSummaryArtifactProtocol.toEventPayload(
                result,
                agentContext.getVisibleArtifactBindings()
        );

        agentContext.getPrinter().send("result", taskResult);
        // 预算耗尽是「收尾」不是「失败」：答案照常交付，但必须在账本上留下
        // 可检索的原因，否则成本失控在事后无法归因。
        RunBudget budget = agentContext.getRunBudget();
        String budgetExceeded = budget == null ? null : budget.exceededReason();
        ExecutionLedgerRunSupport.finishRun(
                agentContext,
                ExecutionLedgerConstants.STATUS_SUCCESS,
                taskSummary,
                budgetExceeded == null ? null : "BUDGET_EXHAUSTED",
                budgetExceeded == null ? null : "run 预算已耗尽: " + budgetExceeded
        );
        persistContextChain(agentContext, executor, entryAgent);
        if (sessionContextChainService != null && StringUtils.isNotBlank(taskSummary)) {
            // 终态置位最终回复 is_final/message_kind=final，蒸馏据此取结论；
            // 与 run 结算瘦索引 final_reply 同口径，幂等。
            sessionContextChainService.markFinalReply(agentContext.getSessionId(),
                    agentContext.getRequestId(), taskSummary);
        }
        if (executor != null) {
            LtmTurnSyncSupport.syncSuccessfulTurn(agentContext, executor);
        }
    }

    /**
     * 用户停止 / 父 run 取消的唯一收口：写 STOPPED、发一次停止提示、释放 claim。
     * 不投影 context chain / LTM，也不写 workspace read-state；这些只属于成功轮。
     */
    public void closeStoppedTurn(AgentContext agentContext) {
        if (agentContext == null) {
            throw new IllegalStateException("agentContext is null");
        }
        if (agentContext.isTurnClosed()) {
            return;
        }
        String reason = StringUtils.defaultIfBlank(
                agentContext.getRunCancelReason(), RunCancellation.REASON_USER_STOP);
        String errorMsg = RunCancellation.REASON_TASK_STOP.equals(reason)
                ? PARENT_STOP_MESSAGE
                : USER_STOP_MESSAGE;
        ExecutionLedgerRunSupport.finishRun(
                agentContext,
                ExecutionLedgerConstants.STATUS_STOPPED,
                STOPPED_USER_FACING_ANSWER,
                "USER_STOP",
                errorMsg
        );
        releaseAllClaimsForStop(agentContext);
        if (!agentContext.markStopNotified()) {
            return;
        }
        Printer printer = agentContext.getPrinter();
        if (printer == null) {
            return;
        }
        try {
            printer.sendWithResultMap(
                    "result",
                    STOPPED_USER_FACING_ANSWER,
                    Map.of("runStatus", "stopped")
            );
        } catch (RuntimeException e) {
            log.debug("send stopped result skipped, requestId={}", agentContext.getRequestId(), e);
        }
    }

    /**
     * LLM 失败等执行失败的收口：写账本终态、发送 live 失败终态帧、不投影记忆。
     * <p>正常返回 "failed" 的调用方不会进入外层异常推送，因此这里必须自己发终态帧，
     * 否则已挂载的 UI 流会一直停在运行中，直到重连回放。</p>
     */
    public void closeFailedTurn(AgentContext agentContext,
                                String userFacingMessage,
                                String errorCode,
                                String errorDetail) {
        if (agentContext == null) {
            throw new IllegalStateException("agentContext is null");
        }
        ExecutionLedgerRunSupport.finishRun(
                agentContext,
                ExecutionLedgerConstants.STATUS_FAILED,
                StringUtils.defaultString(userFacingMessage),
                StringUtils.defaultIfBlank(errorCode, "LLM_THINK_FAILED"),
                StringUtils.defaultString(errorDetail)
        );
        if (agentContext.getPrinter() != null) {
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("status", "failed");
            failure.put("taskSummary", StringUtils.defaultString(userFacingMessage));
            failure.put("errorCode", StringUtils.defaultIfBlank(errorCode, "LLM_THINK_FAILED"));
            failure.put("errorMsg", StringUtils.defaultString(errorDetail));
            agentContext.getPrinter().send("result", failure);
        }
        releaseAllClaimsForRetry(
                agentContext,
                StringUtils.defaultIfBlank(errorCode, "LLM_THINK_FAILED"),
                StringUtils.defaultString(errorDetail));
    }

    private void persistContextChain(AgentContext agentContext, ReActAgent executor, String entryAgent) {
        if (sessionContextChainService == null || agentContext == null || executor == null) {
            return;
        }
        Long runId = agentContext.getAgentRunState() == null ? null : agentContext.getAgentRunState().getRunId();
        List<Message> delta = executor.exportContextDelta();
        boolean persisted = sessionContextChainService.appendTurnMessages(
                agentContext.getSessionId(),
                agentContext.getRequestId(),
                runId,
                entryAgent,
                delta
        );
        if (!persisted) {
            log.warn("context chain persist failed, background notifications stay unnotified requestId={}",
                    agentContext.getRequestId());
            releaseAllClaimsForRetry(
                    agentContext,
                    "CONTEXT_CHAIN_PERSIST_FAILED",
                    "上下文链落库失败，Inbox 消息未投递");
            return;
        }
        // 推进已落库前缀：正常结束时通常 delta 为空（最后一步已在 step 边界写入）。
        if (executor.getMemory() != null) {
            agentContext.setContextMessages(new ArrayList<>(executor.getMemory().getMessages()));
        }
        Set<Long> consumedInboxIds = agentContext.control().drainConsumedInboxItemIds();
        SessionInboxPort inbox = agentContext.sessionInboxPort();
        if (inbox != null && !consumedInboxIds.isEmpty()) {
            try {
                int acked = inbox.ackDelivered(
                        agentContext.getSessionId(),
                        consumedInboxIds,
                        agentContext.getRequestId());
                if (acked < consumedInboxIds.size()) {
                    log.warn("session inbox ack incomplete requestId={} expected={} acked={}",
                            agentContext.getRequestId(), consumedInboxIds.size(), acked);
                    releaseClaimedIds(inbox, agentContext, consumedInboxIds);
                }
            } catch (Exception e) {
                log.warn("session inbox ack failed requestId={} expected={}",
                        agentContext.getRequestId(), consumedInboxIds.size(), e);
                releaseClaimedIds(inbox, agentContext, consumedInboxIds);
            }
        }
        // 通知只有随上下文链落库后才算「已投递」；失败时保持 0，下一轮补投。
        Set<String> consumedTaskIds = agentContext.control().drainConsumedBackgroundNotifications();
        if (!consumedTaskIds.isEmpty()) {
            agentContext.requireBackgroundTasks().markNotified(consumedTaskIds);
        }
    }

    private void releaseClaimedIds(SessionInboxPort inbox,
                                   AgentContext agentContext,
                                   Set<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return;
        }
        try {
            inbox.releaseClaimsForRetry(
                    agentContext.getSessionId(),
                    agentContext.getRequestId(),
                    itemIds,
                    "INBOX_ACK_INCOMPLETE",
                    "Inbox 消息 ACK 不完整，等待重试");
        } catch (Exception e) {
            log.warn("session inbox targeted claim release failed requestId={}",
                    agentContext.getRequestId(), e);
        }
    }

    private void releaseAllClaimsForRetry(AgentContext agentContext,
                                          String errorCode,
                                          String errorMsg) {
        SessionInboxPort inbox = agentContext.sessionInboxPort();
        if (inbox == null) {
            return;
        }
        try {
            Set<Long> claimedIds = agentContext.control().drainClaimedInboxItemIds();
            if (!claimedIds.isEmpty()) {
                inbox.releaseClaimsForRetry(
                        agentContext.getSessionId(),
                        agentContext.getRequestId(),
                        claimedIds,
                        errorCode,
                        errorMsg);
            }
        } catch (Exception e) {
            log.warn("session inbox claim release for retry failed requestId={}",
                    agentContext.getRequestId(), e);
        }
    }

    private void releaseAllClaimsForStop(AgentContext agentContext) {
        SessionInboxPort inbox = agentContext.sessionInboxPort();
        if (inbox == null) {
            return;
        }
        try {
            Set<Long> claimedIds = agentContext.control().drainClaimedInboxItemIds();
            if (!claimedIds.isEmpty()) {
                inbox.releaseClaimsForStop(
                        agentContext.getSessionId(),
                        agentContext.getRequestId(),
                        claimedIds);
            }
        } catch (Exception e) {
            log.warn("session inbox claim release for stop failed requestId={}",
                    agentContext.getRequestId(), e);
        }
    }

    private void persistWorkspaceReadState(AgentContext agentContext) {
        if (workspaceReadStateStore == null || agentContext == null) {
            return;
        }
        try {
            workspaceReadStateStore.persist(agentContext);
        } catch (Exception e) {
            log.warn("persist workspace read-state failed, requestId={}", agentContext.getRequestId(), e);
        }
    }

    private void persistCuteUiCatalogState(AgentContext agentContext) {
        if (cuteUiCatalogLoadStateStore == null || agentContext == null
                || StringUtils.isBlank(agentContext.getLoadedCuteUiCatalogVersion())) {
            return;
        }
        try {
            cuteUiCatalogLoadStateStore.persist(
                    agentContext, agentContext.getLoadedCuteUiCatalogVersion());
        } catch (Exception e) {
            log.warn("persist OpenUI catalog load-state failed, requestId={}",
                    agentContext.getRequestId(), e);
        }
    }

    private void persistSkillViewLoadState(AgentContext agentContext) {
        if (skillViewLoadStateStore == null || agentContext == null) {
            return;
        }
        try {
            skillViewLoadStateStore.persist(agentContext);
        } catch (Exception e) {
            log.warn("persist skill-view load-state failed, requestId={}",
                    agentContext.getRequestId(), e);
        }
    }
}
