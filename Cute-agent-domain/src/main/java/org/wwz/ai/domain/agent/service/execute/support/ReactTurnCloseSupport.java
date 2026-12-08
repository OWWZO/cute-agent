package org.wwz.ai.domain.agent.service.execute.support;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.memory.SessionWorkingMemoryService;
import org.wwz.ai.domain.agent.memory.ltm.LtmTurnSyncSupport;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReActAgent;
import org.wwz.ai.domain.agent.runtime.artifact.TaskSummaryArtifactProtocol;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.TaskSummaryResult;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.tool.common.openui.OpenUiCatalogLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * React / PlanSolve 共用收口：发 result、结束 ledger、投影 working memory / LTM / workspace read-state。
 */
@Slf4j
@Component
public class ReactTurnCloseSupport {

    @Resource
    private SessionWorkingMemoryService sessionWorkingMemoryService;

    @Resource
    private WorkspaceReadStateStore workspaceReadStateStore;

    @Resource
    private OpenUiCatalogLoadStateStore openUiCatalogLoadStateStore;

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
        closeSuccessfulTurn(agentContext, executor, finalAnswer, entryAgent);
    }

    public void closeSuccessfulTurn(AgentContext agentContext,
                                    ReActAgent executor,
                                    String rawFinalAnswer,
                                    String entryAgent) {
        if (agentContext == null) {
            throw new IllegalStateException("agentContext is null");
        }
        persistWorkspaceReadState(agentContext);
        persistOpenUiCatalogState(agentContext);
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
        ExecutionLedgerRunSupport.finishRun(
                agentContext,
                ExecutionLedgerConstants.STATUS_SUCCESS,
                taskSummary,
                null,
                null
        );
        persistWorkingMemory(agentContext, executor, entryAgent);
        if (executor != null) {
            LtmTurnSyncSupport.syncSuccessfulTurn(agentContext, executor);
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
        releaseAllClaims(agentContext);
    }

    private void persistWorkingMemory(AgentContext agentContext, ReActAgent executor, String entryAgent) {
        if (sessionWorkingMemoryService == null || agentContext == null || executor == null) {
            return;
        }
        Long runId = agentContext.getAgentRunState() == null ? null : agentContext.getAgentRunState().getRunId();
        List<Message> delta = executor.exportWorkingMemoryDelta();
        boolean persisted = sessionWorkingMemoryService.appendTurnMessages(
                agentContext.getSessionId(),
                agentContext.resolveMemoryScope(),
                agentContext.getRequestId(),
                runId,
                entryAgent,
                delta
        );
        if (!persisted) {
            log.warn("working memory persist failed, background notifications stay unnotified requestId={}",
                    agentContext.getRequestId());
            releaseAllClaims(agentContext);
            return;
        }
        // 推进已落库前缀：正常结束时通常 delta 为空（最后一步已在 step 边界写入）。
        if (executor.getMemory() != null) {
            agentContext.setWorkingMemoryMessages(new ArrayList<>(executor.getMemory().getMessages()));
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
        // 通知只有随工作记忆落库后才算「已投递」；失败时保持 0，下一轮补投。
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
            inbox.releaseClaims(agentContext.getSessionId(), agentContext.getRequestId(), itemIds);
        } catch (Exception e) {
            log.warn("session inbox targeted claim release failed requestId={}",
                    agentContext.getRequestId(), e);
        }
    }

    private void releaseAllClaims(AgentContext agentContext) {
        SessionInboxPort inbox = agentContext.sessionInboxPort();
        if (inbox == null) {
            return;
        }
        try {
            Set<Long> claimedIds = agentContext.control().drainClaimedInboxItemIds();
            if (!claimedIds.isEmpty()) {
                inbox.releaseClaims(agentContext.getSessionId(), agentContext.getRequestId(), claimedIds);
            }
        } catch (Exception e) {
            log.warn("session inbox claim release after memory persist failure failed requestId={}",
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

    private void persistOpenUiCatalogState(AgentContext agentContext) {
        if (openUiCatalogLoadStateStore == null || agentContext == null
                || StringUtils.isBlank(agentContext.getLoadedOpenUiCatalogVersion())) {
            return;
        }
        try {
            openUiCatalogLoadStateStore.persist(
                    agentContext, agentContext.getLoadedOpenUiCatalogVersion());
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
