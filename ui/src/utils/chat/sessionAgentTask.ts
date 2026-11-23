import type { ConversationSessionItem } from "@/services/agentConversation";

const TERMINAL_STATUSES = new Set([
  "SUCCESS",
  "COMPLETED",
  "CANCELLED",
  "STOPPED",
  "TIMEOUT",
]);

/**
 * 会话树节点 → 子智能体详情面板可消费的 Agent 卡。
 *
 * 详情面板只依赖 `resultMap.childSessionId` 去订阅真实子会话时间线，
 * 所以没有工具卡的历史节点也能通过它打开预览。
 */
export function buildSessionAgentTask(
  session: ConversationSessionItem
): CHAT.Task {
  const value = (session.status || "").toUpperCase();
  const failed = value === "FAILED" || value === "ERROR";
  const terminal = failed || TERMINAL_STATUSES.has(value);
  const description = session.title || session.sessionId;
  const subagentType = session.subAgentType || "agent";
  const taskKey = `session-node:${session.sessionId}`;
  const terminalSummary = failed
    ? "失败"
    : value === "STOPPED" || value === "CANCELLED"
      ? "已停止"
      : "已完成";

  return {
    messageType: "tool_call",
    messageId: taskKey,
    toolCallId: taskKey,
    id: taskKey,
    resultMap: {
      toolName: "Agent",
      childSessionId: session.sessionId,
      subAgentType: subagentType,
      subAgentDescription: description,
      subAgentSummary: description,
      status: failed ? "failed" : terminal ? "success" : "running",
      isFinal: terminal,
      summary: terminal ? terminalSummary : undefined,
      input: {
        description,
        subagent_type: subagentType,
      },
    },
  } as unknown as CHAT.Task;
}
