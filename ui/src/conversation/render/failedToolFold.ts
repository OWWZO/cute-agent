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

/**
 * 失败重试跨行折叠（过程区降噪）。
 *
 * 重试循环的真实形态是「失败 → 思考 → 同工具再失败 → 思考…」，
 * 思考行把工具组切成一个个单行块，组内折叠够不着，过程区就摊开
 * 一串红。把这类跨度收成一段：≥2 条同工具（exec_command /
 * write_stdin 同属 shell 一类）失败、中间只夹思考/系统提示行时，
 * 整段折成一行，展开才看每条失败与中间思考。
 *
 * 纯连续工具失败不走这里（工具组内已有折叠，组标题/计数保留）；
 * 成功、其他工具、过程回复、运行中行都会断开跨度；单条失败不折。
 * 纯展示折叠，不改行数据。
 */
export type ProcessSegment =
  | { type: "rows"; rows: ConversationRow[] }
  | {
      type: "failedSpan";
      toolName: string;
      count: number;
      rows: ConversationRow[];
    };

function failureFamily(row: ConversationRow): string {
  const name = toolNameOf(row);
  return name === "exec_command" || name === "write_stdin" ? "shell" : name;
}

function isRetryGapRow(row: ConversationRow): boolean {
  return row.kind === "reasoning" || row.kind === "systemNotice";
}

export function buildProcessSegments(
  rows: ConversationRow[]
): ProcessSegment[] {
  const segments: ProcessSegment[] = [];
  let plain: ConversationRow[] = [];
  const flushPlain = () => {
    if (plain.length) {
      segments.push({ type: "rows", rows: plain });
      plain = [];
    }
  };
  let i = 0;
  while (i < rows.length) {
    const row = rows[i];
    if (!isFailedToolRow(row)) {
      plain.push(row);
      i += 1;
      continue;
    }
    // 从这条失败向后扫同类失败重试跨度。
    const family = failureFamily(row);
    let failures = 0;
    let gaps = 0;
    let gapsBetweenFailures = 0;
    let end = i;
    let lastFailure = i;
    while (end < rows.length) {
      const current = rows[end];
      if (isFailedToolRow(current) && failureFamily(current) === family) {
        if (failures >= 1 && gaps > 0) {
          gapsBetweenFailures += gaps;
        }
        gaps = 0;
        failures += 1;
        lastFailure = end;
        end += 1;
        continue;
      }
      if (isRetryGapRow(current) && failures >= 1) {
        gaps += 1;
        end += 1;
        continue;
      }
      break;
    }
    if (failures >= 2 && gapsBetweenFailures >= 1) {
      flushPlain();
      segments.push({
        type: "failedSpan",
        toolName: toolNameOf(row),
        count: failures,
        rows: rows.slice(i, lastFailure + 1),
      });
      i = lastFailure + 1;
    } else {
      plain.push(row);
      i += 1;
    }
  }
  flushPlain();
  return segments;
}
