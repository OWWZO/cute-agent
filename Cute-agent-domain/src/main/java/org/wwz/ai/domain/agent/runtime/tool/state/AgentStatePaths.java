package org.wwz.ai.domain.agent.runtime.tool.state;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths;

import java.nio.file.Path;

/**
 * 每个 Agent 自己的跨轮状态目录：{@code {workspaceRoot}/.cute/agent-state/{safeSessionId}/}。
 *
 * <p>身份用 sessionId：子 Agent 的 {@code sub_<agentId>} 是确定性的，父 Agent 派发和用户
 * 从会话树直聊子会话看到的是同一个 id，因此不需要额外映射表。</p>
 */
public final class AgentStatePaths {

    private static final String RELATIVE_ROOT = ".cute/agent-state";

    private AgentStatePaths() {
    }

    /**
     * @return 状态目录；workspaceRoot 或 sessionId 为空时返回 {@code null}（调用方应退化为只留内存）
     */
    public static Path agentStateDir(String workspaceRoot, String sessionId) {
        if (StringUtils.isBlank(workspaceRoot) || StringUtils.isBlank(sessionId)) {
            return null;
        }
        return Path.of(workspaceRoot).toAbsolutePath().normalize()
                .resolve(RELATIVE_ROOT)
                .resolve(safeSessionId(sessionId));
    }

    public static String safeSessionId(String sessionId) {
        String safe = WorkspacePaths.sanitizePathSegment(sessionId);
        if (".".equals(safe) || "..".equals(safe)) {
            return safe.replace('.', '_');
        }
        return safe;
    }
}
