package org.wwz.ai.domain.agent.service.execute.planexecute.step;

import cn.bugstack.wrench.design.framework.tree.StrategyHandler;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.service.execute.planexecute.step.factory.DefaultPlanSolveAgentExecuteStrategyFactory;

/**
 * PlanSolve 逻辑树 - Failed：LLM 失败已由 Run 节点完成失败收口，此处只终止逻辑树。
 */
@Service("planSolveFailedTurnNode")
public class FailedTurnNode extends AbstractExecuteSupport {

    @Override
    protected String doApply(AgentExecutionCommand requestParameter,
                             DefaultPlanSolveAgentExecuteStrategyFactory.DynamicContext dynamicContext) {
        return "failed";
    }

    @Override
    public StrategyHandler<AgentExecutionCommand, DefaultPlanSolveAgentExecuteStrategyFactory.DynamicContext, String> get(
            AgentExecutionCommand requestParameter,
            DefaultPlanSolveAgentExecuteStrategyFactory.DynamicContext dynamicContext) {
        return null;
    }
}
