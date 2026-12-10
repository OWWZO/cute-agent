/**
 * 会话投影快照 wire v1。
 *
 * 快照是唯一允许“整体替换本地行集合”的输入；增量永远只能在其之上
 * 按序号追加。缺行、缺字段时保留空壳而不是抛错，避免一条脏帧打空面板。
 */

import {
  type ConversationRow,
  type ConversationRowStatus,
  type ConversationSnapshot,
  isConversationRowStatus,
  normalizeConversationRow,
  normalizeConversationSessionState,
  sortConversationRows,
} from "./rows";

export function normalizeConversationSnapshot(
  raw: unknown
): ConversationSnapshot | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return null;
  }
  const source = raw as Record<string, unknown>;
  const rows: ConversationRow[] = [];
  if (Array.isArray(source.rows)) {
    for (const item of source.rows) {
      const row = normalizeConversationRow(item);
      if (row) {
        rows.push(row);
      }
    }
  }
  return {
    sessionId: typeof source.sessionId === "string" ? source.sessionId : "",
    logEpoch: typeof source.logEpoch === "string" ? source.logEpoch : "",
    seq: typeof source.seq === "number" ? source.seq : 0,
    watermark: typeof source.watermark === "number" ? source.watermark : 0,
    status: isConversationRowStatus(source.status)
      ? (source.status as ConversationRowStatus)
      : "COMPLETED",
    state: normalizeConversationSessionState(source.state),
    rows: sortConversationRows(rows),
    hasOlder: source.hasOlder === true,
    oldestCursor:
      typeof source.oldestCursor === "string" && source.oldestCursor
        ? source.oldestCursor
        : null,
    latestRequestId:
      typeof source.latestRequestId === "string"
        ? source.latestRequestId
        : null,
  };
}
