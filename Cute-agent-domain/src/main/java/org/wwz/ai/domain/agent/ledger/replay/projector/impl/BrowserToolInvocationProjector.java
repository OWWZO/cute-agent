package org.wwz.ai.domain.agent.ledger.replay.projector.impl;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;

import java.util.List;
import java.util.Set;

/**
 * {@code browser} 历史回放投影器。
 * <p>失败时账本 errorMsg 通常只是通用错误码（如 {@code opencli_execution_failed}），
 * 真正的 CLI stderr 在结构化 tool_result 的 {@code detail} 里；这里保留结构化结果，
 * 让展示层能提取具体失败原因，而不是只显示错误码。</p>
 */
public class BrowserToolInvocationProjector extends AbstractToolInvocationProjector {

    private static final Set<String> TOOL_NAMES = Set.of(
            "browser",
            "agent_browser",
            "code_mode.browser"
    );

    @Override
    public boolean supports(String toolName) {
        return toolName != null && TOOL_NAMES.contains(toolName.trim().toLowerCase());
    }

    @Override
    public List<ProjectedReplayEvent> project(ToolInvocationView invocation,
                                              List<ArtifactView> artifacts,
                                              AgentStreamAccumulator state) {
        return projectAsToolResult(invocation, artifacts, state);
    }

    @Override
    protected String resolveReplayResultText(ToolInvocationView invocation) {
        if (isFailedInvocation(invocation)) {
            String resultText = invocation.resolveResultText();
            if (StringUtils.trimToEmpty(resultText).startsWith("{")) {
                return resultText;
            }
        }
        return super.resolveReplayResultText(invocation);
    }
}
