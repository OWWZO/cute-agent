package org.wwz.ai.domain.agent.runtime.subagent;

import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 子 Agent 内部任务/UI 载荷。模型可见契约由 {@code AgentOutputFormatter} 单独负责。
 */
public final class SubAgentObservationBuilder {

    private SubAgentObservationBuilder() {
    }

    public static Map<String, Object> buildInternal(SubAgentResult result) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (result == null) {
            return body;
        }
        if (StringUtils.isNotBlank(result.getStatus())) {
            body.put("status", result.getStatus());
        }
        if (StringUtils.isNotBlank(result.getAgentId())) {
            body.put("agentId", result.getAgentId());
        }
        if (StringUtils.isNotBlank(result.getAgentType())) {
            body.put("agentType", result.getAgentType());
        }
        if (StringUtils.isNotBlank(result.getChildSessionId())) {
            body.put("childSessionId", result.getChildSessionId());
        }
        if (StringUtils.isNotBlank(result.getChildRequestId())) {
            body.put("childRequestId", result.getChildRequestId());
        }
        if (StringUtils.isNotBlank(result.getDescription())) {
            body.put("description", result.getDescription());
        }
        body.put("content", StringUtils.defaultString(result.getContent()));
        body.put("totalToolUseCount", result.getTotalToolUseCount());
        body.put("totalDurationMs", result.getTotalDurationMs());
        if (result.getTotalTokens() != null && result.getTotalTokens() >= 0) {
            body.put("totalTokens", result.getTotalTokens());
        }
        if (StringUtils.isNotBlank(result.getErrorMsg())) {
            body.put("errorMsg", result.getErrorMsg());
        }
        return body;
    }
}
