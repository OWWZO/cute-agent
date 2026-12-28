/**
 * 会话投影 SSE 帧与增量 wire v1。
 *
 * 前端只应用服务端已经裁决好的五种增量；任何“这一行从哪来”的判断
 * 都不允许在这里出现。增量帧带覆盖区间 `(fromSeq, toSeq]`，
 * 只有与本地水位衔接时才应用；断档由调用方携水位重新订阅，
 * 服务端补增量或回落快照，客户端不猜缺口。
 *
 * 边界校验用 zod schema（帧信封 + delta op 判别联合），未知键剥离，
 * 兼容服务端先行加字段的版本偏斜；行 payload 与会话状态的深层
 * 归一化仍由 rows.ts 的 normalizer 负责，不在这里重复校验——
 * appendText 是高频帧，信封与 op 层校验足够，深校验只会拖慢流式。
 * 帧类型与 op 枚举来自 generated.ts（Java DTO 单源生成）。
 */

// 具名导入让打包器 tree-shake：命名空间 z 会把 zod 全量带进包
// （实测 min 327KB/gzip 65KB，具名导入 min 74KB/gzip 20KB）。
import {
  boolean as zodBoolean,
  discriminatedUnion as zodDiscriminatedUnion,
  enum as zodEnum,
  literal as zodLiteral,
  looseObject as zodLooseObject,
  number as zodNumber,
  object as zodObject,
  string as zodString,
  unknown as zodUnknown,
} from "zod";

import {
  CONVERSATION_DELTA_OPS,
  CONVERSATION_FRAME_TYPES,
  CONVERSATION_PROTOCOL_VERSION,
  CONVERSATION_ROW_STATUSES,
  type ConversationDeltaOp,
  type ConversationFrameType,
} from "./generated";
import {
  type ConversationRow,
  type ConversationRowStatus,
  type ConversationSnapshot,
  type ConversationSessionState,
  normalizeConversationRow,
  normalizeConversationSessionState,
} from "./rows";
import { normalizeConversationSnapshot } from "./snapshot";

export { CONVERSATION_DELTA_OPS, CONVERSATION_FRAME_TYPES };
export type { ConversationDeltaOp, ConversationFrameType };

export type ConversationDelta = {
  op: ConversationDeltaOp;
  row?: ConversationRow | null;
  rowId?: string | null;
  text?: string | null;
  /** appendText 目标字段：缺省 text，inputText 拼工具行入参；
   *  未知 field 丢弃文本但推进水位，终态 upsert 收口。 */
  field?: string | null;
  inputTruncated?: boolean | null;
  inputLength?: number | null;
  inputBodyLength?: number | null;
  inputLineCount?: number | null;
  status?: ConversationRowStatus | null;
  /** {@code updateState} 使用：字段级整体替换，不做深合并。 */
  state?: ConversationSessionState | null;
};

export type ConversationHelloPayload = {
  connectionId: string;
  heartbeatMillis: number;
};

/**
 * 通知载荷只要求 `kind` 存在；其余字段按 kind 由订阅方解释。
 * 未知 kind 不在这里拒绝，避免服务端新增通知时旧客户端断流。
 * 这是唯一不剥离未知键的载荷：字段集本来就按 kind 开放。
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

/**
 * 信封字段缺省/类型不对时回退到安全值而不是整帧丢弃：
 * 旧服务端不下发 fromSeq、个别帧缺 sentAt 都不该让客户端断流。
 * zod 的 catch 同时覆盖缺失与类型错误，未知键默认剥离。
 */
const envelopeShape = {
  protocolVersion: zodString().catch(CONVERSATION_PROTOCOL_VERSION),
  topic: zodString().catch("conversation"),
  sessionId: zodString().catch(""),
  logEpoch: zodString().catch(""),
  seq: zodNumber().catch(0),
  fromSeq: zodNumber().optional().catch(undefined),
  toSeq: zodNumber().optional().catch(undefined),
  sentAt: zodString().catch(""),
};

/**
 * 未知操作直接丢弃：服务端新增操作时，旧客户端宁可少应用一条增量，
 * 也不能把它误当成 upsert 把整行画错。判别联合校验失败即整条丢弃。
 * upsertRow / updateState 只在 op 层校验，行与状态交给既有 normalizer
 * 深归一化（未知 kind 降级 systemNotice 等语义都在那里）。
 */
const deltaSchema = zodDiscriminatedUnion("op", [
  zodObject({
    op: zodLiteral("upsertRow"),
    row: zodUnknown().optional().transform((value) => normalizeConversationRow(value)),
  }),
  zodObject({
    op: zodLiteral("appendText"),
    rowId: zodString().min(1),
    text: zodString(),
    // field/计数类型不对时降级为缺省，不整帧丢弃断水位。
    field: zodString().optional().catch(undefined),
    inputTruncated: zodBoolean().optional().catch(undefined),
    inputLength: zodNumber().optional().catch(undefined),
    inputBodyLength: zodNumber().optional().catch(undefined),
    inputLineCount: zodNumber().optional().catch(undefined),
  }),
  zodObject({
    op: zodLiteral("updateStatus"),
    rowId: zodString().min(1),
    status: zodEnum(CONVERSATION_ROW_STATUSES),
  }),
  zodObject({
    op: zodLiteral("removeRow"),
    rowId: zodString().min(1),
  }),
  zodObject({
    op: zodLiteral("updateState"),
    state: zodUnknown()
      .optional()
      .transform((value) => normalizeConversationSessionState(value)),
  }),
]);

export function normalizeConversationDelta(
  raw: unknown
): ConversationDelta | null {
  const parsed = deltaSchema.safeParse(raw);
  if (!parsed.success) {
    return null;
  }
  const delta = parsed.data;
  if (delta.op === "upsertRow") {
    return delta.row ? { op: delta.op, row: delta.row } : null;
  }
  if (delta.op === "updateState") {
    return delta.state ? { op: delta.op, state: delta.state } : null;
  }
  return delta;
}

const helloPayloadSchema = zodObject({
    connectionId: zodString().catch(""),
    heartbeatMillis: zodNumber().catch(0),
  })
  .nullable()
  .catch(null);

const errorPayloadSchema = zodObject({
    message: zodString().optional().catch(undefined),
    code: zodString().optional().catch(undefined),
  })
  .nullable()
  .catch(null);

const noticePayloadSchema = zodLooseObject({
  kind: zodString()
    .refine((value) => value.trim().length > 0, "notice kind 不能为空"),
});

const frameSchema = zodDiscriminatedUnion("frameType", [
  zodObject({
    ...envelopeShape,
    frameType: zodLiteral("hello"),
    payload: helloPayloadSchema,
  }),
  zodObject({
    ...envelopeShape,
    frameType: zodLiteral("snapshot"),
    payload: zodUnknown()
      .optional()
      .transform((value) => normalizeConversationSnapshot(value)),
  }),
  zodObject({
    ...envelopeShape,
    frameType: zodLiteral("delta"),
    payload: zodUnknown()
      .optional()
      .transform((value) => normalizeConversationDelta(value)),
  }),
  zodObject({
    ...envelopeShape,
    frameType: zodLiteral("notice"),
    payload: noticePayloadSchema,
  }),
  zodObject({
    ...envelopeShape,
    frameType: zodLiteral("heartbeat"),
    payload: zodUnknown().optional().transform(() => null),
  }),
  zodObject({
    ...envelopeShape,
    frameType: zodLiteral("error"),
    payload: errorPayloadSchema,
  }),
]);

export function normalizeConversationFrame(
  raw: unknown
): ConversationFrame | null {
  const parsed = frameSchema.safeParse(raw);
  if (!parsed.success) {
    return null;
  }
  const frame = parsed.data;
  if (
    (frame.frameType === "snapshot" || frame.frameType === "delta") &&
    frame.payload === null
  ) {
    return null;
  }
  return frame as ConversationFrame;
}
