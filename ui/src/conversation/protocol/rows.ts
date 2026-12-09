/**
 * 会话展示行 wire v1。
 *
 * 前端只消费这里定义的结构：一行必须自包含，不允许再读另一行或原始 SSE 帧
 * 来补事实。未知 kind 一律降级为 systemNotice，未知字段直接忽略。
 */

export const CONVERSATION_PROTOCOL_VERSION = "1.0";

export const CONVERSATION_ROW_KINDS = [
  "turnHeader",
  "userInput",
  "assistantText",
  "reasoning",
  "toolCall",
  "artifact",
  "plan",
  "hitl",
  "subagent",
  "systemNotice",
] as const;

export type ConversationRowKind = (typeof CONVERSATION_ROW_KINDS)[number];

export type ConversationRowStatus =
  | "RUNNING"
  | "WAITING_INPUT"
  | "COMPLETED"
  | "FAILED"
  | "CANCELLED";

export type ConversationRow = {
  protocolVersion: string;
  rowId: string;
  entityId: string;
  sessionId: string;
  runId: string;
  turnId: string;
  assistantResponseId?: string | null;
  kind: ConversationRowKind;
  status: ConversationRowStatus;
  orderKey: number;
  parentRowId?: string | null;
  createdAt: string;
  updatedAt: string;
  payload: Record<string, unknown>;
};

export type ConversationSnapshot = {
  sessionId: string;
  logEpoch: string;
  seq: number;
  watermark: number;
  status: ConversationRowStatus;
  rows: ConversationRow[];
  hasOlder: boolean;
  /** 只有 hasOlder=true 时存在，用于请求更早一页。 */
  oldestCursor?: string | null;
  latestRequestId?: string | null;
};

const ROW_KIND_SET: ReadonlySet<string> = new Set(CONVERSATION_ROW_KINDS);

const ROW_STATUS_SET: ReadonlySet<string> = new Set([
  "RUNNING",
  "WAITING_INPUT",
  "COMPLETED",
  "FAILED",
  "CANCELLED",
]);

export function isConversationRowKind(value: unknown): value is ConversationRowKind {
  return typeof value === "string" && ROW_KIND_SET.has(value);
}

export function isConversationRowStatus(
  value: unknown
): value is ConversationRowStatus {
  return typeof value === "string" && ROW_STATUS_SET.has(value);
}

export function isTerminalRowStatus(status: ConversationRowStatus): boolean {
  return status === "COMPLETED" || status === "FAILED" || status === "CANCELLED";
}

/**
 * 未知 kind 降级为 systemNotice，并保留原始 kind 供排障；
 * 未知状态按 RUNNING 处理（宁可显示进行中，也不伪造成成功）。
 */
export function normalizeConversationRow(raw: unknown): ConversationRow | null {
  if (!raw || typeof raw !== "object") {
    return null;
  }
  const source = raw as Record<string, unknown>;
  const rowId = typeof source.rowId === "string" ? source.rowId : "";
  if (!rowId) {
    return null;
  }
  const unknownKind = !isConversationRowKind(source.kind);
  const payload =
    source.payload && typeof source.payload === "object"
      ? { ...(source.payload as Record<string, unknown>) }
      : {};
  if (unknownKind) {
    payload.unknownKind = typeof source.kind === "string" ? source.kind : null;
  }
  return {
    protocolVersion:
      typeof source.protocolVersion === "string"
        ? source.protocolVersion
        : CONVERSATION_PROTOCOL_VERSION,
    rowId,
    entityId: typeof source.entityId === "string" ? source.entityId : rowId,
    sessionId: typeof source.sessionId === "string" ? source.sessionId : "",
    runId: typeof source.runId === "string" ? source.runId : "",
    turnId: typeof source.turnId === "string" ? source.turnId : "",
    assistantResponseId:
      typeof source.assistantResponseId === "string"
        ? source.assistantResponseId
        : null,
    kind: unknownKind ? "systemNotice" : (source.kind as ConversationRowKind),
    status: isConversationRowStatus(source.status) ? source.status : "RUNNING",
    orderKey: typeof source.orderKey === "number" ? source.orderKey : 0,
    parentRowId: typeof source.parentRowId === "string" ? source.parentRowId : null,
    createdAt: typeof source.createdAt === "string" ? source.createdAt : "",
    updatedAt: typeof source.updatedAt === "string" ? source.updatedAt : "",
    payload,
  };
}

/**
 * 稳定排序：orderKey 为主，rowId 兜底。相同输入必须得到相同顺序，
 * 否则实时与刷新后会出现“行跳位”。
 */
export function compareConversationRows(
  left: ConversationRow,
  right: ConversationRow
): number {
  if (left.orderKey !== right.orderKey) {
    return left.orderKey - right.orderKey;
  }
  return left.rowId < right.rowId ? -1 : left.rowId > right.rowId ? 1 : 0;
}

export function sortConversationRows(rows: ConversationRow[]): ConversationRow[] {
  return [...rows].sort(compareConversationRows);
}
