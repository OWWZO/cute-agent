package org.wwz.ai.domain.agent.service.execute.react.step;

import cn.bugstack.wrench.design.framework.tree.StrategyHandler;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.service.execute.react.step.factory.DefaultReactAgentExecuteStrategyFactory;

/**
 * React 逻辑树 - Failed：LLM 失败已由 Run 节点完成失败收口，此处只终止逻辑树。
 */
@Service("reactFailedTurnNode")
public class FailedTurnNode extends AbstractExecuteSupport {

    @Override
    protected String doApply(AgentExecutionCommand requestParameter,
                             DefaultReactAgentExecuteStrategyFactory.DynamicContext dynamicContext) {
        return "failed";
    }

    @Override
    public StrategyHandler<AgentExecutionCommand, DefaultReactAgentExecuteStrategyFactory.DynamicContext, String> get(
            AgentExecutionCommand requestParameter,
            DefaultReactAgentExecuteStrategyFactory.DynamicContext dynamicContext) {
        return null;
    }
}
