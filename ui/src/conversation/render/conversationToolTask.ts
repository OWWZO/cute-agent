import type { ConversationRow } from "../protocol/rows";

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function toolStatus(row: ConversationRow): string {
  switch (row.status) {
    case "RUNNING":
      return "running";
    case "FAILED":
      return "failed";
    case "CANCELLED":
      return "cancelled";
    default:
      return "success";
  }
}

function subAgentPhase(row: ConversationRow): string {
  switch (row.status) {
    case "RUNNING":
      return "running";
    case "FAILED":
      return "failed";
    case "CANCELLED":
      return "cancelled";
    default:
      return "completed";
  }
}

/**
 * 行 payload → 旧工具卡需要的 `CHAT.Task` 最小适配。
 *
 * 只做形状转换：工具名、卡片类型、入参、结果都来自同一行自包含 payload。
 */
export function toConversationToolTask(row: ConversationRow): CHAT.Task {
  const payload = row.payload ?? {};
  const subagent = row.kind === "subagent";
  const toolCallId = text(payload.toolCallId);
  const hasDispatchIdentity = Boolean(
    toolCallId || text(payload.childSessionId)
  );
  const toolName =
    text(payload.toolName) ||
    text(payload.displayName) ||
    (subagent
      ? "Agent"
      : toolCallId
        ? `工具身份缺失（toolCallId=${toolCallId}）`
        : "工具调用");
  const input = isRecord(payload.input)
    ? payload.input
    : subagent && hasDispatchIdentity
      ? {
          description: text(payload.description),
          subagent_type: text(payload.agentName),
          prompt: text(payload.prompt),
        }
      : undefined;
  const status = toolStatus(row);
  const argumentsText =
    text(payload.argumentsText) || text(payload.argumentsRaw);
  const argumentsRaw =
    text(payload.argumentsRaw) || text(payload.argumentsText);
  const argsStreaming = payload.argsStreaming === true;
  const truncated = payload.truncated === true;
  // 专用卡的阶段事实由服务端摊平成 payload.stage（searchResult / steps / tasks）。
  // 这里只做 wire → 旧组件的视图映射，不再下钻 resultMap 信封。
  const stage = isRecord(payload.stage) ? payload.stage : {};
  const messageType = text(payload.messageType) || "tool_call";
  const resultMap: Record<string, unknown> = {
    ...stage,
    toolName,
    toolCallId,
    toolParam: input ?? stage.toolParam,
    toolResult: payload.output ?? stage.toolResult,
    artifactRefs: payload.artifacts ?? stage.artifactRefs,
    fileInfo: stage.fileInfo,
    argumentsText,
    argumentsRaw,
    argsStreaming,
    truncated,
    status,
    isFinal: row.status !== "RUNNING",
    errorMsg: text(payload.error),
    childSessionId: text(payload.childSessionId),
    childRequestId: text(payload.childRequestId),
    subAgentType: text(payload.agentName),
    subAgentDescription: text(payload.description),
    subAgentSummary: text(payload.summary),
    subAgentPhase: subagent ? subAgentPhase(row) : undefined,
  };
  return {
    ...stage,
    id: row.rowId,
    taskId: row.rowId,
    messageId: row.rowId,
    messageType,
    toolName,
    artifactRefs: payload.artifacts ?? stage.artifactRefs,
    fileInfo: stage.fileInfo,
    argumentsText,
    argumentsRaw,
    argsStreaming,
    truncated,
    status,
    isFinal: row.status !== "RUNNING",
    finish: row.status !== "RUNNING",
    resultMap,
  } as unknown as CHAT.Task;
}

/** HITL 行 → 旧卡片需要的 `CHAT.Task` 视图；载荷本身已是扁平字段。 */
export function toConversationHitlTask(row: ConversationRow): CHAT.Task {
  const payload = row.payload ?? {};
  const interactionType =
    text(payload.interactionType) || "ask_user_question";
  const status =
    text(payload.hitlStatus) ||
    (payload.resolved === true ? "answered" : "pending");
  return {
    id: row.rowId,
    taskId: row.rowId,
    messageId: row.rowId,
    messageType: interactionType,
    status,
    resultMap: {
      ...payload,
      messageType: interactionType,
      status,
    },
  } as unknown as CHAT.Task;
}
