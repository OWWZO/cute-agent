package org.wwz.ai.trigger.http.agent.vo;

import lombok.Data;

/**
 * 停止本轮 Agent run。
 */
@Data
public class AgentRunStopReqVO {

    private String sessionId;
    /** stop-child：要单独停止的子 Agent 会话（sub_*）。 */
    private String childSessionId;
    /** stop-child：子 run 的 requestId（与 childSessionId 至少给一个）。 */
    private String childRequestId;
    /** stop-child：子 Agent 的 agentId（后台任务行定位用，可选）。 */
    private String agentId;
    /** 本轮流式对话的 requestId */
    private String requestId;
    /** stop：点击停止时看到的前台执行 requestId，服务端核对防迟到误杀新一轮。 */
    private String expectedForegroundRequestId;
    /** stop-child：点击停止时看到的子 run requestId，解析结果不符回 stale。 */
    private String expectedChildRequestId;
}
