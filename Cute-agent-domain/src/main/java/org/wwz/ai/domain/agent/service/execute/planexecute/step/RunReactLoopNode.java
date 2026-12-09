package org.wwz.ai.domain.agent.service.execute.planexecute.step;

import cn.bugstack.wrench.design.framework.tree.StrategyHandler;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReActAgent;
import org.wwz.ai.domain.agent.runtime.agent.ReactFinalAnswerResolver;
import org.wwz.ai.domain.agent.runtime.agent.ReactImplAgent;
import org.wwz.ai.domain.agent.runtime.askuser.UserInputRequiredException;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionYieldService;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlRequiredException;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlYieldService;
import org.wwz.ai.domain.agent.runtime.llm.LLM;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRequiredException;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalYieldService;
import org.wwz.ai.domain.agent.service.execute.support.ReactTurnCloseSupport;
import org.wwz.ai.domain.agent.service.execute.planexecute.step.factory.DefaultPlanSolveAgentExecuteStrategyFactory;

/**
 * PlanSolve 逻辑树 - Run：单主代理 React 循环（叠加 planner 约定 / 模型 / 步数）。
 */
@Slf4j
@Service("planSolveRunReactLoopNode")
public class RunReactLoopNode extends AbstractExecuteSupport {

    @Resource
    private CuteConfig cuteConfig;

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
                             DefaultPlanSolveAgentExecuteStrategyFactory.DynamicContext dynamicContext) throws Exception {
        log.info("PlanSolve Run: loop for requestId: {}", requestParameter.getRequestId());

        AgentContext agentContext = dynamicContext.getAgentContext();
        if (agentContext == null) {
            throw new IllegalStateException("PlanSolve Run: agentContext is null, Prepare must run first.");
        }

        ReactImplAgent planner = createPlanSolvePlanner(agentContext);
        dynamicContext.setExecutor(planner);
        try {
            String runResult = planner.run(agentContext.getQuery());
            if (isLlmThinkFailed(agentContext, planner, runResult)) {
                closeLlmThinkFailure(planner, agentContext);
                return applyFailureTerminal(requestParameter, dynamicContext);
            }
            if (agentContext.isRunCancelled()) {
                // 取消不是“没生成终答”。直接进入停止收口，避免 resolver
                // 返回“任务已执行完成”的成功兜底文案。
                dynamicContext.setFinalAnswer("");
                return router(requestParameter, dynamicContext);
            }
            String finalAnswer = ReactFinalAnswerResolver.resolve(planner, runResult);
            dynamicContext.setFinalAnswer(finalAnswer);
            return router(requestParameter, dynamicContext);
        } catch (UserInputRequiredException yield) {
            userQuestionYieldService.yieldAndNotify(
                    agentContext,
                    planner,
                    requestParameter,
                    yield,
                    ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE
            );
            dynamicContext.setWaitingUserInput(Boolean.TRUE);
            return router(requestParameter, dynamicContext);
        } catch (DesktopControlRequiredException yield) {
            desktopControlYieldService.yieldAndNotify(
                    agentContext,
                    planner,
                    requestParameter,
                    yield,
                    ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE
            );
            dynamicContext.setWaitingUserInput(Boolean.TRUE);
            return router(requestParameter, dynamicContext);
        } catch (PlanApprovalRequiredException yield) {
            planApprovalYieldService.yieldAndNotify(
                    agentContext,
                    planner,
                    requestParameter,
                    yield,
                    ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE
            );
            dynamicContext.setWaitingUserInput(Boolean.TRUE);
            return router(requestParameter, dynamicContext);
        }
    }

    private String applyFailureTerminal(AgentExecutionCommand requestParameter,
                                        DefaultPlanSolveAgentExecuteStrategyFactory.DynamicContext dynamicContext)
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

    private ReactImplAgent createPlanSolvePlanner(AgentContext agentContext) {
        ReactImplAgent planner = new ReactImplAgent(agentContext);
        planner.setName("plan-solve");
        planner.setDescription("plan-execute main agent: plan mode, dispatch Agent subagents, final user reply");
        if (cuteConfig != null) {
            Integer maxSteps = cuteConfig.getPlannerMaxSteps();
            if (maxSteps != null && maxSteps > 0) {
                planner.setMaxSteps(maxSteps);
            }
            String plannerModel = cuteConfig.getPlannerModelName();
            if (StringUtils.isNotBlank(plannerModel) && agentContext.getRuntimeDependencies() != null) {
                planner.setLlm(new LLM(plannerModel, "", agentContext.getRuntimeDependencies()));
            }
        }
        return planner;
    }

    @Override
    public StrategyHandler<AgentExecutionCommand, DefaultPlanSolveAgentExecuteStrategyFactory.DynamicContext, String> get(
            AgentExecutionCommand requestParameter,
            DefaultPlanSolveAgentExecuteStrategyFactory.DynamicContext dynamicContext) throws Exception {
        if (dynamicContext != null && Boolean.TRUE.equals(dynamicContext.getWaitingUserInput())) {
            return null;
        }
        return closeTurnNode;
    }
}
