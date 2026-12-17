import {
  asSessionTaskSnapshot,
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
 * <p>当前快照只读行 payload；上一份从同一批 canonical 行里按顺序取，
 * 用于算“完成/开始”增量。没有上一份时不做伪差异。</p>
 */
export function toSessionTaskCardModel(
  row: Extract<ConversationRow, { kind: "systemNotice" }>,
  sessionTaskRows?: ConversationRow[]
): SessionTaskCardModel | null {
  const current = asSessionTaskSnapshot(row.payload.stage);
  if (!current) {
    return null;
  }
  let previous: SessionTaskSnapshot | null = null;
  if (sessionTaskRows?.length) {
    const index = sessionTaskRows.indexOf(row);
    for (let cursor = index - 1; cursor >= 0; cursor -= 1) {
      const candidate = sessionTaskRows[cursor];
      if (candidate?.kind !== "systemNotice") {
        continue;
      }
      const snapshot = asSessionTaskSnapshot(candidate.payload.stage);
      if (snapshot) {
        previous = snapshot;
        break;
      }
    }
  }
  return {
    rowId: row.rowId,
    current,
    previous,
  };
}
