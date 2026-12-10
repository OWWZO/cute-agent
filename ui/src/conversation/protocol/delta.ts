/**
 * 会话投影 SSE 帧与增量 wire v1。
 *
 * 前端只应用服务端已经裁决好的四种增量；任何“这一行从哪来”的判断
 * 都不允许在这里出现。序号不连续或纪元变化时由调用方重新取快照。
 */

import {
  type ConversationRow,
  type ConversationRowStatus,
  type ConversationSessionState,
  isConversationRowStatus,
  normalizeConversationRow,
  normalizeConversationSessionState,
} from "./rows";

export const CONVERSATION_DELTA_OPS = [
  "upsertRow",
  "appendText",
  "updateStatus",
  "removeRow",
  "updateState",
] as const;

export type ConversationDeltaOp = (typeof CONVERSATION_DELTA_OPS)[number];

export type ConversationDelta = {
  op: ConversationDeltaOp;
  row?: ConversationRow | null;
  rowId?: string | null;
  text?: string | null;
  status?: ConversationRowStatus | null;
  /** {@code updateState} 使用：字段级整体替换，不做深合并。 */
  state?: ConversationSessionState | null;
};

export const CONVERSATION_FRAME_TYPES = [
  "hello",
  "snapshot",
  "delta",
  "notice",
  "heartbeat",
  "error",
] as const;

export type ConversationFrameType = (typeof CONVERSATION_FRAME_TYPES)[number];

export type ConversationFrame = {
  protocolVersion: string;
  frameType: ConversationFrameType;
  topic: string;
  sessionId: string;
  logEpoch: string;
  seq: number;
  sentAt: string;
  payload: unknown;
};

const DELTA_OP_SET: ReadonlySet<string> = new Set(CONVERSATION_DELTA_OPS);
const FRAME_TYPE_SET: ReadonlySet<string> = new Set(CONVERSATION_FRAME_TYPES);

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

/**
 * 未知操作直接丢弃：服务端新增操作时，旧客户端宁可少应用一条增量，
 * 也不能把它误当成 upsert 把整行画错。
 */
export function normalizeConversationDelta(
  raw: unknown
): ConversationDelta | null {
  const source = asRecord(raw);
  if (!source || typeof source.op !== "string" || !DELTA_OP_SET.has(source.op)) {
    return null;
  }
  const op = source.op as ConversationDeltaOp;
  if (op === "upsertRow") {
    const row = normalizeConversationRow(source.row);
    return row ? { op, row } : null;
  }
  if (op === "updateState") {
    const state = normalizeConversationSessionState(source.state);
    return state ? { op, state } : null;
  }
  if (typeof source.rowId !== "string" || !source.rowId) {
    return null;
  }
  if (op === "appendText") {
    if (typeof source.text !== "string") {
      return null;
    }
    return { op, rowId: source.rowId, text: source.text };
  }
  if (op === "updateStatus") {
    if (!isConversationRowStatus(source.status)) {
      return null;
    }
    return { op, rowId: source.rowId, status: source.status };
  }
  return { op, rowId: source.rowId };
}

export function normalizeConversationFrame(
  raw: unknown
): ConversationFrame | null {
  const source = asRecord(raw);
  if (
    !source ||
    typeof source.frameType !== "string" ||
    !FRAME_TYPE_SET.has(source.frameType)
  ) {
    return null;
  }
  return {
    protocolVersion:
      typeof source.protocolVersion === "string"
        ? source.protocolVersion
        : "1.0",
    frameType: source.frameType as ConversationFrameType,
    topic: typeof source.topic === "string" ? source.topic : "conversation",
    sessionId: typeof source.sessionId === "string" ? source.sessionId : "",
    logEpoch: typeof source.logEpoch === "string" ? source.logEpoch : "",
    seq: typeof source.seq === "number" ? source.seq : 0,
    sentAt: typeof source.sentAt === "string" ? source.sentAt : "",
    payload: source.payload,
  };
}
