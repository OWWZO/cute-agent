/**
 * 行 → 用户可见轮次。
 *
 * 这里只做分组，不补任何事实：轮次边界完全由服务端 `turnId` 决定，
 * 前端不再按时间、按 run 或按“谁的行多”二次切分。
 */

import {
  type ConversationRow,
  type ConversationRowStatus,
  isTerminalRowStatus,
  sortConversationRows,
} from "../protocol/rows";

export type TurnRenderUnit = {
  key: string;
  turnId: string;
  runId: string;
  header?: ConversationRow;
  userInput?: ConversationRow;
  rows: ConversationRow[];
  /**
   * 轮次头携带的账本 run 状态。
   *
   * `status` 是展示状态：工具轮之间所有行都完成了，它会短暂变成 COMPLETED，
   * 但 run 还在继续。判断“这一轮是否真的结束”必须读 runStatus，不能读 status。
   */
  runStatus: ConversationRowStatus;
  status: ConversationRowStatus;
  startedAt?: string;
  durationMs?: number;
  title?: string;
};

function payloadText(
  row: ConversationRow | undefined,
  field: string
): string | undefined {
  const value = row?.payload?.[field];
  return typeof value === "string" && value.trim() ? value : undefined;
}

function resolveDurationMs(
  unit: TurnRenderUnit,
  startedAt: string | undefined
): number | undefined {
  const explicit = unit.header?.payload?.durationMs;
  const explicitMs =
    typeof explicit === "number" && Number.isFinite(explicit)
      ? explicit
      : undefined;
  if (!startedAt) {
    return explicitMs;
  }
  const start = Date.parse(startedAt);
  if (!Number.isFinite(start)) {
    return explicitMs;
  }
  let end = start;
  for (const row of [unit.userInput, ...unit.rows]) {
    const time = row ? Date.parse(row.createdAt) : Number.NaN;
    if (Number.isFinite(time) && time > end) {
      end = time;
    }
  }
  const span = end > start ? end - start : undefined;
  if (explicitMs === undefined) {
    return span;
  }
  if (span === undefined) {
    return explicitMs;
  }
  // 续跑轮共享 turnId：轮次头只带第一段 run 的时长，跨度更长时以跨度为整轮时长。
  return Math.max(explicitMs, span);
}

function resolveStatus(unit: TurnRenderUnit): ConversationRowStatus {
  // 轮次头只是标题行；实时链路可能还没把它的状态收敛到终态。
  // 只要本轮已经有真实正文/工具行，就以正文行的事实为准，
  // 避免“所有工具都完成了，计时器还在走”。
  const bodyStatuses = unit.rows.map((row) => row.status);
  const statuses = (bodyStatuses.length
    ? bodyStatuses
    : [unit.header?.status]
  )
    .filter((status): status is ConversationRowStatus => Boolean(status));
  if (statuses.includes("WAITING_INPUT")) {
    return "WAITING_INPUT";
  }
  if (statuses.some((status) => !isTerminalRowStatus(status))) {
    return "RUNNING";
  }
  if (statuses.includes("FAILED")) {
    return "FAILED";
  }
  if (statuses.includes("CANCELLED")) {
    return "CANCELLED";
  }
  return "COMPLETED";
}

/** run 级终态：COMPLETED / FAILED / CANCELLED；WAITING_INPUT 是停驻，不算收口。 */
export function isRunSettledStatus(
  status?: ConversationRowStatus
): boolean {
  return (
    status === "COMPLETED" || status === "FAILED" || status === "CANCELLED"
  );
}

/**
 * 这一轮是否真的收口了。
 *
 * 两个条件缺一不可：
 * - 轮次头的账本状态是终态（run 真的结束）；
 * - 展示状态不是 RUNNING（续跑 run 可能让头部状态停留在上一段终态）。
 */
export function isTurnRunSettled(
  turn?: Pick<TurnRenderUnit, "status" | "runStatus">
): boolean {
  if (!turn) {
    return false;
  }
  return turn.status !== "RUNNING" && isRunSettledStatus(turn.runStatus);
}

export function buildTurnRenderUnits(
  rows: ConversationRow[]
): TurnRenderUnit[] {
  const units = new Map<string, TurnRenderUnit>();
  for (const row of sortConversationRows(rows)) {
    const turnId = row.turnId || row.runId || "turn:unknown";
    let unit = units.get(turnId);
    if (!unit) {
      unit = {
        key: turnId,
        turnId,
        runId: row.runId,
        rows: [],
        runStatus: "RUNNING",
        status: "COMPLETED",
      };
      units.set(turnId, unit);
    }
    if (row.kind === "turnHeader") {
      unit.header = row;
      unit.runId = row.runId || unit.runId;
      continue;
    }
    if (row.kind === "userInput") {
      unit.userInput = row;
      continue;
    }
    unit.rows.push(row);
  }

  return [...units.values()].map((unit) => {
    const startedAt =
      payloadText(unit.header, "startedAt") ?? unit.header?.createdAt;
    const status = resolveStatus(unit);
    return {
      ...unit,
      status,
      runStatus: unit.header?.status ?? status,
      startedAt,
      durationMs: resolveDurationMs(unit, startedAt),
      title: payloadText(unit.header, "title"),
    };
  });
}
