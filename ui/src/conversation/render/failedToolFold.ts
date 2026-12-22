import type { ConversationRow } from "../protocol/rows";

/**
 * 同工具连续失败折叠（失败行降噪）。
 *
 * 环境类故障（沙箱/网络）会让同一工具连失败一串，逐行铺开只剩红字
 * 刷屏，真正的第一条报错反而找不到。连续 ≥2 条同名工具失败行
 * 折成一行「X 连续失败 N 次」，可展开看每条原文。
 *
 * 只折「连续 + 同名 + 已失败」：中间夹了成功/其他工具就断开，
 * 运行中的行不折（还没失败），单条失败不折（它本身就是信息）。
 * 这是纯展示折叠，不改行数据、不碰重试/快速失败逻辑。
 */
export type FoldedToolRow =
  | { type: "row"; row: ConversationRow }
  | { type: "failedFold"; toolName: string; rows: ConversationRow[] };

export function isFailedToolRow(row: ConversationRow): boolean {
  return (
    row.kind === "toolCall" &&
    (row.status === "FAILED" || row.payload.status === "error")
  );
}

function toolNameOf(row: ConversationRow): string {
  return row.kind === "toolCall" ? row.payload.toolName?.trim() || "工具" : "";
}

export function foldConsecutiveFailures(
  rows: ConversationRow[]
): FoldedToolRow[] {
  const folded: FoldedToolRow[] = [];
  let run: ConversationRow[] = [];
  const flush = () => {
    if (run.length >= 2) {
      folded.push({
        type: "failedFold",
        toolName: toolNameOf(run[0]),
        rows: run,
      });
    } else {
      for (const row of run) folded.push({ type: "row", row });
    }
    run = [];
  };
  for (const row of rows) {
    if (
      isFailedToolRow(row) &&
      (run.length === 0 || toolNameOf(row) === toolNameOf(run[0]))
    ) {
      run.push(row);
      continue;
    }
    flush();
    if (isFailedToolRow(row)) {
      run = [row];
    } else {
      folded.push({ type: "row", row });
    }
  }
  flush();
  return folded;
}
