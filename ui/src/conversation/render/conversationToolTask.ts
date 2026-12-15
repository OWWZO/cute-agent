import type {
  ConversationRow,
  SubagentPayload,
  ToolCallPayload,
} from "../protocol/rows";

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
type ToolRow = Extract<
  ConversationRow,
  { kind: "toolCall" | "subagent" | "systemNotice" }
>;

type HitlRow = Extract<ConversationRow, { kind: "hitl" }>;

export function toConversationToolTask(row: ToolRow): CHAT.Task {
  const subagent = row.kind === "subagent";
  const agent: SubagentPayload | undefined = subagent ? row.payload : undefined;
  const payload: ToolCallPayload =
    row.kind === "toolCall"
      ? row.payload
      : row.kind === "systemNotice"
        ? { messageType: row.payload.messageType, stage: row.payload.stage }
        : {
            toolCallId: agent?.toolCallId,
            childSessionId: agent?.childSessionId,
            childRequestId: agent?.childRequestId,
            input: agent?.input,
          };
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
          description: text(agent?.description),
          subagent_type: text(agent?.agentName),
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
  const payloadSubAgentPhase =
    subagent && text(agent?.subAgentPhase)
      ? text(agent?.subAgentPhase)
      : subagent
        ? subAgentPhase(row)
        : undefined;
  return {
    ...stage,
    ...(isRecord(payload.stage) ? { stage: payload.stage } : {}),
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
    toolParam: input ?? stage.toolParam,
    toolResult: payload.output ?? stage.toolResult,
    errorMsg: text(payload.error) || text(agent?.errorMsg),
    childSessionId: text(payload.childSessionId),
    childRequestId: text(payload.childRequestId),
    agentId: text(agent?.agentId),
    subAgentType: text(agent?.agentName),
    subAgentDescription: text(agent?.description),
    subAgentSummary: text(agent?.summary),
    subAgentPhase: payloadSubAgentPhase,
    backgroundTaskId: text(agent?.backgroundTaskId),
    totalTokens:
      typeof agent?.totalTokens === "number" ? agent.totalTokens : undefined,
  } as unknown as CHAT.Task;
}

/** HITL 行 → 旧卡片需要的 `CHAT.Task` 视图；载荷本身已是扁平字段。 */
export function toConversationHitlTask(row: HitlRow): CHAT.Task {
  const payload = row.payload;
  const interactionType =
    text(payload.interactionType) || "ask_user_question";
  const status =
    text(payload.hitlStatus) ||
    (payload.resolved === true ? "answered" : "pending");
  return {
    id: row.rowId,
    taskId: row.rowId,
    messageId: row.rowId,
    status,
    ...payload,
    messageType: interactionType,
  } as unknown as CHAT.Task;
}
