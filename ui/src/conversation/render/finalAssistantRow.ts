import type { ConversationRow } from "../protocol/rows";
import type { TurnRenderUnit } from "./buildTurnRenderUnits";

export type FinalAssistantRow = Extract<
  ConversationRow,
  { kind: "assistantText" }
>;

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

export function isMissingAnswerText(value: unknown): boolean {
  return text(value).includes("未能生成面向用户的最终说明");
}

/**
 * 终答由服务端轮次头给出：`closed` + `conclusionRowId`。
 *
 * <p>前端不再判断“最后一条是不是终答”。没有收口事实时一律没有结论区，
 * 所有正文按行顺序原位渲染。旧数据没有 `closed` 字段时才回退到
 * “已收口 + 明确 final + 最后一行”的历史规则。</p>
 */
export function finalAssistantRow(
  unit: TurnRenderUnit
): FinalAssistantRow | undefined {
  const header = unit.header?.kind === "turnHeader" ? unit.header.payload : undefined;
  if (typeof header?.closed === "boolean") {
    if (!header.closed) {
      return undefined;
    }
    const conclusionRowId = header.conclusionRowId;
    if (typeof conclusionRowId !== "string" || !conclusionRowId) {
      return undefined;
    }
    const row = unit.rows.find((item) => item.rowId === conclusionRowId);
    if (!row || row.kind !== "assistantText") {
      return undefined;
    }
    return text(row.payload.text).trim() ? row : undefined;
  }
  if (unit.status === "RUNNING" || unit.status === "WAITING_INPUT") {
    return undefined;
  }
  // 旧数据兼容：新链路在上面的 closed 分支已经返回。
  const last = unit.rows[unit.rows.length - 1];
  if (!last || last.kind !== "assistantText") {
    return undefined;
  }
  if (!text(last.payload.text).trim()) {
    return undefined;
  }
  const explicitFinal =
    last.payload.phase === "final" ||
    (last.rowId.startsWith("run:") && last.rowId.endsWith(":final"));
  return explicitFinal ? last : undefined;
}
