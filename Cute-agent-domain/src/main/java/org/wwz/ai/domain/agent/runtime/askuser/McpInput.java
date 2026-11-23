package org.wwz.ai.domain.agent.runtime.askuser;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * MCP InputRequired 的隐藏续跑凭据。
 *
 * <p>{@code requestState} 只能写入 HITL resume context，不能进入 SSE、问题正文或公开 API。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class McpInput {

    private String mcpId;
    private String toolName;
    private String toolCallId;
    /** 首次触发 InputRequired 时的规范化参数快照；只允许隐藏续跑链路读取。 */
    private String argumentsJson;
    private String requestState;
    private String requestFingerprint;
}
