package org.wwz.ai.domain.agent.service.execute.react.step;

import cn.bugstack.wrench.design.framework.tree.StrategyHandler;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReActAgent;
import org.wwz.ai.domain.agent.runtime.agent.ReactFinalAnswerResolver;
import org.wwz.ai.domain.agent.runtime.agent.ReactImplAgent;
import org.wwz.ai.domain.agent.runtime.askuser.UserInputRequiredException;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionYieldService;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlRequiredException;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlYieldService;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRequiredException;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalYieldService;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.service.execute.support.ReactTurnCloseSupport;
import org.wwz.ai.domain.agent.service.execute.react.step.factory.DefaultReactAgentExecuteStrategyFactory;

/**
 * React 逻辑树 - Run：执行 ReAct 循环。
 */
@Slf4j
@Service("reactRunReactLoopNode")
public class RunReactLoopNode extends AbstractExecuteSupport {

    @Resource
    private CloseTurnNode closeTurnNode;

    @Resource
    private FailedTurnNode failedTurnNode;

    @Resource
    private UserQuestionYieldService userQuestionYieldService;

    @Resource
    private DesktopControlYieldService desktopControlYieldService;

    @Resource
    private PlanApprovalYieldService planApprovalYieldService;

    @Resource
    private ReactTurnCloseSupport reactTurnCloseSupport;

    @Override
    protected String doApply(AgentExecutionCommand requestParameter,
                             DefaultReactAgentExecuteStrategyFactory.DynamicContext dynamicContext) throws Exception {
        log.info("React Run: loop for requestId: {}", requestParameter.getRequestId());

        AgentContext agentContext = dynamicContext.getAgentContext();
        if (agentContext == null) {
            throw new IllegalStateException("React Run: agentContext is null, Prepare must run first.");
        }

        ReactImplAgent executor = new ReactImplAgent(agentContext);
        dynamicContext.setExecutor(executor);
        applySelectedMaxSteps(agentContext, requestParameter, executor);
        try {
            String runResult = executor.run(requestParameter.getQuery());
            if (isLlmThinkFailed(agentContext, executor, runResult)) {
                closeLlmThinkFailure(executor, agentContext);
                return applyFailureTerminal(requestParameter, dynamicContext);
            }
            if (agentContext.isRunCancelled()) {
                // 取消不是“没生成终答”。直接进入停止收口，避免 resolver
                // 返回“任务已执行完成”的成功兜底文案。
                dynamicContext.setFinalAnswer("");
                return router(requestParameter, dynamicContext);
            }
            String finalAnswer = ReactFinalAnswerResolver.resolve(executor, runResult);
            dynamicContext.setFinalAnswer(finalAnswer);
            return router(requestParameter, dynamicContext);
        } catch (UserInputRequiredException yield) {
            userQuestionYieldService.yieldAndNotify(
                    agentContext,
                    executor,
                    requestParameter,
                    yield,
                    ExecutionLedgerConstants.ENTRY_AGENT_REACT
            );
            dynamicContext.setWaitingUserInput(Boolean.TRUE);
            return router(requestParameter, dynamicContext);
        } catch (DesktopControlRequiredException yield) {
            desktopControlYieldService.yieldAndNotify(
                    agentContext,
                    executor,
                    requestParameter,
                    yield,
                    ExecutionLedgerConstants.ENTRY_AGENT_REACT
            );
            dynamicContext.setWaitingUserInput(Boolean.TRUE);
            return router(requestParameter, dynamicContext);
        } catch (PlanApprovalRequiredException yield) {
            planApprovalYieldService.yieldAndNotify(
                    agentContext,
                    executor,
                    requestParameter,
                    yield,
                    ExecutionLedgerConstants.ENTRY_AGENT_REACT
            );
            dynamicContext.setWaitingUserInput(Boolean.TRUE);
            return router(requestParameter, dynamicContext);
        }
    }

    private String applyFailureTerminal(AgentExecutionCommand requestParameter,
                                        DefaultReactAgentExecuteStrategyFactory.DynamicContext dynamicContext)
            throws Exception {
        return failedTurnNode.apply(requestParameter, dynamicContext);
    }

    private void closeLlmThinkFailure(ReActAgent executor, AgentContext agentContext) {
        String userMessage = StringUtils.defaultIfBlank(
                executor.getThinkFailureReason(), "大模型请求失败，请稍后重试");
        reactTurnCloseSupport.closeFailedTurn(
                agentContext,
                userMessage,
                "LLM_THINK_FAILED",
                StringUtils.defaultIfBlank(executor.getThinkFailureDetail(), userMessage));
    }

    private static boolean isLlmThinkFailed(AgentContext agentContext, ReActAgent executor, String runResult) {
        return agentContext != null && agentContext.isRunCancelled()
                ? false
                : StringUtils.isNotBlank(executor.getThinkFailureReason())
                || StringUtils.startsWith(runResult, "Terminated: LLM think failed");
    }

    /** 所选 Agent 的步数上限是执行配置，不参与 system 提示词装配。 */
    private static void applySelectedMaxSteps(AgentContext context,
                                               AgentExecutionCommand request,
                                               ReactImplAgent executor) {
        if (context == null || context.getRuntimeDependencies() == null) {
            return;
        }
        SubAgentRegistry registry = context.getRuntimeDependencies().getOptionalSubAgentRegistry();
        if (registry == null) {
            return;
        }
        String agentKey = context.isSubAgent()
                ? context.getSubAgentType()
                : request.getMainAgentKey();
        SubAgentDefinition definition = registry.find(StringUtils.defaultIfBlank(
                agentKey, SubAgentRegistry.TYPE_GENERAL_PURPOSE)).orElse(null);
        if (definition != null && definition.getMaxSteps() != null && definition.getMaxSteps() > 0) {
            executor.setMaxSteps(definition.getMaxSteps());
        }
    }

    @Override
    public StrategyHandler<AgentExecutionCommand, DefaultReactAgentExecuteStrategyFactory.DynamicContext, String> get(
            AgentExecutionCommand requestParameter,
            DefaultReactAgentExecuteStrategyFactory.DynamicContext dynamicContext) throws Exception {
        if (dynamicContext != null && Boolean.TRUE.equals(dynamicContext.getWaitingUserInput())) {
            return null;
        }
        return closeTurnNode;
    }
}
