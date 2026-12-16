package org.wwz.ai.domain.agent.runtime.agent;

import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContractRegistry;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolInputRules;

/** 暴露契约解析结果给同包测试，避免测试直接构造注册表内部状态。 */
final class ToolInputValidationPipelineTestSupport {

    private ToolInputValidationPipelineTestSupport() {
    }

    static ToolInputRules resolveRules(String toolName, AgentContext context) {
        return ToolContractRegistry.resolveInputRules(toolName, context);
    }
}
