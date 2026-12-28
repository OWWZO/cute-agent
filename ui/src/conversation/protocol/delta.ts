/**
 * 会话投影 SSE 帧与增量 wire v1。
 *
 * 前端只应用服务端已经裁决好的五种增量；任何“这一行从哪来”的判断
 * 都不允许在这里出现。增量帧带覆盖区间 `(fromSeq, toSeq]`，
 * 只有与本地水位衔接时才应用；断档由调用方携水位重新订阅，
 * 服务端补增量或回落快照，客户端不猜缺口。
 */

import {
  CONVERSATION_PROTOCOL_VERSION,
  type ConversationRow,
  type ConversationRowStatus,
  type ConversationSnapshot,
  type ConversationSessionState,
  isConversationRowStatus,
  normalizeConversationRow,
  normalizeConversationSessionState,
} from "./rows";
import { normalizeConversationSnapshot } from "./snapshot";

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

export type ConversationHelloPayload = {
  connectionId: string;
  heartbeatMillis: number;
};

/**
 * 通知载荷只要求 `kind` 存在；其余字段按 kind 由订阅方解释。
 * 未知 kind 不在这里拒绝，避免服务端新增通知时旧客户端断流。
 */
export type ConversationNoticePayload = {
  kind: string;
} & Record<string, unknown>;

export type ConversationErrorPayload = {
  message?: string;
  code?: string;
};

type ConversationFrameBase = {
  protocolVersion: string;
  topic: string;
  sessionId: string;
  logEpoch: string;
  seq: number;
  /** 增量帧覆盖区间 `(fromSeq, toSeq]`；旧服务端不下发时缺省。 */
  fromSeq?: number;
  toSeq?: number;
  sentAt: string;
};

/**
 * 实时帧是按 `frameType` 判别的联合：payload 在边界解析一次，
 * 消费方不再拿 `unknown` 二次猜测。
 */
export type ConversationFrame =
  | (ConversationFrameBase & {
      frameType: "hello";
      payload: ConversationHelloPayload | null;
    })
  | (ConversationFrameBase & {
      frameType: "snapshot";
      payload: ConversationSnapshot;
    })
  | (ConversationFrameBase & {
      frameType: "delta";
      payload: ConversationDelta;
    })
  | (ConversationFrameBase & {
      frameType: "notice";
      payload: ConversationNoticePayload;
    })
  | (ConversationFrameBase & {
      frameType: "heartbeat";
      payload: null;
    })
  | (ConversationFrameBase & {
      frameType: "error";
      payload: ConversationErrorPayload | null;
    });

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
  const base = {
    protocolVersion:
      typeof source.protocolVersion === "string"
        ? source.protocolVersion
        : CONVERSATION_PROTOCOL_VERSION,
    topic: typeof source.topic === "string" ? source.topic : "conversation",
    sessionId: typeof source.sessionId === "string" ? source.sessionId : "",
    logEpoch: typeof source.logEpoch === "string" ? source.logEpoch : "",
    seq: typeof source.seq === "number" ? source.seq : 0,
    ...(typeof source.fromSeq === "number" ? { fromSeq: source.fromSeq } : {}),
    ...(typeof source.toSeq === "number" ? { toSeq: source.toSeq } : {}),
    sentAt: typeof source.sentAt === "string" ? source.sentAt : "",
  };
  switch (source.frameType) {
    case "hello": {
      const payload = asRecord(source.payload);
      return {
        ...base,
        frameType: "hello",
        payload: payload
          ? {
              connectionId:
                typeof payload.connectionId === "string"
                  ? payload.connectionId
                  : "",
              heartbeatMillis:
                typeof payload.heartbeatMillis === "number"
                  ? payload.heartbeatMillis
                  : 0,
            }
          : null,
      };
    }
    case "snapshot": {
      const payload = normalizeConversationSnapshot(source.payload);
      return payload ? { ...base, frameType: "snapshot", payload } : null;
    }
    case "delta": {
      const payload = normalizeConversationDelta(source.payload);
      return payload ? { ...base, frameType: "delta", payload } : null;
    }
    case "notice": {
      const payload = asRecord(source.payload);
      if (!payload || typeof payload.kind !== "string" || !payload.kind.trim()) {
        return null;
      }
      return {
        ...base,
        frameType: "notice",
        payload: payload as ConversationNoticePayload,
      };
    }
    case "heartbeat":
      return { ...base, frameType: "heartbeat", payload: null };
    case "error": {
      const payload = asRecord(source.payload);
      return {
        ...base,
        frameType: "error",
        payload: payload
          ? {
              message:
                typeof payload.message === "string"
                  ? payload.message
                  : undefined,
              code: typeof payload.code === "string" ? payload.code : undefined,
            }
          : null,
      };
    }
    default:
      return null;
  }
}
