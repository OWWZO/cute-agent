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
 * 终答只认服务端明确标记、且确实位于本轮最后的内容行。
 *
 * <p>不能用“最后一条 assistantText”兜底：那会把中途状态回复临时提升成终答，
 * 下一条正文到达后再把旧回复塞回过程区，表现为中间回复在页面底部互相替换。
 * 本轮还没结束、最后一行不是正文、或没有 final 标记时，所有正文都按行顺序
 * 原位渲染。</p>
 */
export function finalAssistantRow(
  unit: TurnRenderUnit
): FinalAssistantRow | undefined {
  if (unit.status === "RUNNING" || unit.status === "WAITING_INPUT") {
    return undefined;
  }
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
