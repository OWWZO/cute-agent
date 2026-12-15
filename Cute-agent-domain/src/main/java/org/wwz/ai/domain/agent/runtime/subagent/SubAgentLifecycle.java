package org.wwz.ai.domain.agent.runtime.subagent;

import org.apache.commons.lang3.StringUtils;

/**
 * 子 Agent 运行生命周期身份。只保存内存中的身份与时间，不映射任何临时文件。
 */
public record SubAgentLifecycle(
        String agentId,
        String childSessionId,
        String agentType,
        String description,
        String prompt,
        long startedAtMs,
        String backgroundTaskId) {

    public static SubAgentLifecycle create(String agentId,
                                           String childSessionId,
                                           String agentType,
                                           String description,
                                           String prompt,
                                           long startedAtMs,
                                           String backgroundTaskId) {
        String resolvedAgentId = StringUtils.trimToEmpty(agentId);
        return new SubAgentLifecycle(
                resolvedAgentId,
                StringUtils.defaultIfBlank(
                        childSessionId, SubAgentContextFactory.newChildSessionId(resolvedAgentId)),
                StringUtils.defaultIfBlank(agentType, SubAgentRegistry.TYPE_GENERAL_PURPOSE),
                StringUtils.defaultString(description),
                StringUtils.defaultString(prompt),
                startedAtMs,
                StringUtils.trimToNull(backgroundTaskId));
    }
}
