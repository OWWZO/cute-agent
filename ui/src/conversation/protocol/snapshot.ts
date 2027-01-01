/**
 * 会话投影快照 wire v1。
 *
 * 快照是唯一允许“整体替换本地行集合”的输入；增量永远只能在其之上
 * 按序号追加。缺行、缺字段时保留空壳而不是抛错，避免一条脏帧打空面板。
 *
 * 快照标量字段用 zod schema 在边界校验（未知键剥离、类型不对回退
 * 安全值）；行集合逐行走 rows.ts 的 normalizer 深归一化，不重复校验。
 */

// 具名导入让打包器 tree-shake：命名空间 z 会把 zod 全量带进包
// （实测 min 327KB/gzip 65KB，具名导入 min 74KB/gzip 20KB）。
import {
  array as zodArray,
  boolean as zodBoolean,
  enum as zodEnum,
  number as zodNumber,
  object as zodObject,
  string as zodString,
  unknown as zodUnknown,
} from "zod";

import { CONVERSATION_ROW_STATUSES } from "./generated";
import {
  type ConversationRow,
  type ConversationSnapshot,
  normalizeConversationRow,
  normalizeConversationSessionState,
  sortConversationRows,
} from "./rows";

const snapshotSchema = zodObject({
  sessionId: zodString().catch(""),
  logEpoch: zodString().catch(""),
  seq: zodNumber().catch(0),
  watermark: zodNumber().catch(0),
  status: zodEnum(CONVERSATION_ROW_STATUSES).catch("COMPLETED"),
  state: zodUnknown()
    .optional()
    .transform((value) => normalizeConversationSessionState(value)),
  rows: zodArray(zodUnknown())
    .catch([])
    .transform((items) => {
      const rows: ConversationRow[] = [];
      for (const item of items) {
        const row = normalizeConversationRow(item);
        if (row) {
          rows.push(row);
        }
      }
      return sortConversationRows(rows);
    }),
  hasOlder: zodBoolean().catch(false),
  oldestCursor: zodString()
    .transform((value) => (value ? value : null))
    .nullable()
    .catch(null),
  latestRequestId: zodString().nullable().catch(null),
  // timeline 事件水位；旧服务端缺失时回退 0，store 侧取 max 不回退。
  eventSeq: zodNumber().catch(0),
});

export function normalizeConversationSnapshot(
  raw: unknown
): ConversationSnapshot | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return null;
  }
  const parsed = snapshotSchema.safeParse(raw);
  return parsed.success ? parsed.data : null;
}
