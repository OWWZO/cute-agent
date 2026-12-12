import {
  asSessionTaskSnapshot,
  findPreviousSessionTaskSnapshot,
  type SessionTaskSnapshot,
} from "@/components/Dialogue/sessionTaskModel";
import type { ConversationRow } from "../protocol/rows";

export type SessionTaskCardModel = {
  rowId: string;
  current: SessionTaskSnapshot;
  previous: SessionTaskSnapshot | null;
};

/**
 * `session_tasks` 行 → 当前/上一份 Todo 快照。
 *
 * <p>当前快照只读行 payload；上一份从同一会话的旧任务列表取，用于算
 * “完成/开始”增量。没有上一份时不做伪差异。</p>
 */
export function toSessionTaskCardModel(
  row: Extract<ConversationRow, { kind: "systemNotice" }>,
  chat?: CHAT.SessionTurnSummary
): SessionTaskCardModel | null {
  const current = asSessionTaskSnapshot(row.payload.stage);
  if (!current) {
    return null;
  }
  return {
    rowId: row.rowId,
    current,
    previous: findPreviousSessionTaskSnapshot(chat, current),
  };
}
