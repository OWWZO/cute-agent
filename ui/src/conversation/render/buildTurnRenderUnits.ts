/**
 * 行 → 用户可见轮次。
 *
 * 这里只做分组，不补任何事实：轮次边界完全由服务端 `turnId` 决定，
 * 前端不再按时间、按 run 或按“谁的行多”二次切分。
 */

import {
  type ConversationRow,
  type ConversationRowStatus,
  isConversationRowStatus,
  sortConversationRows,
} from "../protocol/rows";

export type TurnWorkSegment = {
  runId?: string;
  state: ConversationRowStatus;
  startedAt?: string;
  endedAt?: string;
};

export type TurnRunOutcome =
  | "running"
  | "waiting_input"
  | "success"
  | "incomplete"
  | "stopped"
  | "failed";

const RUN_OUTCOMES: ReadonlySet<string> = new Set([
  "running",
  "waiting_input",
  "success",
  "incomplete",
  "stopped",
  "failed",
]);

export type TurnRenderUnit = {
  key: string;
  turnId: string;
  runId: string;
  header?: ConversationRow;
  userInput?: ConversationRow;
  rows: ConversationRow[];
  /**
   * 服务端 turnHeader 下发的轮次状态。
   *
   * 前端不再从行状态反推“这一轮是否结束”；`status` 与 `runStatus`
   * 都来自同一个 `turnHeader.state`，避免实时/刷新两套判断。
   */
  runStatus: ConversationRowStatus;
  status: ConversationRowStatus;
  /** 服务端轮次结论；停止/失败/缺终答不能由前端文案反推。 */
  outcome: TurnRunOutcome;
  startedAt?: string;
  endedAt?: string;
  durationMs?: number;
  workSegments?: TurnWorkSegment[];
  title?: string;
};

function payloadText(
  row: ConversationRow | undefined,
  field: string
): string | undefined {
  const value = row?.payload?.[field];
  return typeof value === "string" && value.trim() ? value : undefined;
}

function payloadNumber(
  row: ConversationRow | undefined,
  field: string
): number | undefined {
  const value = row?.payload?.[field];
  return typeof value === "number" && Number.isFinite(value)
    ? value
    : undefined;
}

function payloadStatus(
  row: ConversationRow | undefined,
  field: string
): ConversationRowStatus | undefined {
  const value = row?.payload?.[field];
  return isConversationRowStatus(value) ? value : undefined;
}

function payloadOutcome(
  row: ConversationRow | undefined
): TurnRunOutcome | undefined {
  const value = row?.payload?.runOutcome;
  return typeof value === "string" && RUN_OUTCOMES.has(value)
    ? (value as TurnRunOutcome)
    : undefined;
}

function fallbackOutcome(status: ConversationRowStatus): TurnRunOutcome {
  switch (status) {
    case "RUNNING":
      return "running";
    case "WAITING_INPUT":
      return "waiting_input";
    case "CANCELLED":
      return "stopped";
    case "FAILED":
      return "failed";
    default:
      return "success";
  }
}

function readWorkSegments(
  row: ConversationRow | undefined
): TurnWorkSegment[] {
  const raw = row?.payload?.workSegments;
  if (!Array.isArray(raw)) {
    return [];
  }
  const segments: TurnWorkSegment[] = [];
  for (const item of raw) {
    if (!item || typeof item !== "object" || Array.isArray(item)) {
      continue;
    }
    const record = item as Record<string, unknown>;
    if (!isConversationRowStatus(record.state)) {
      continue;
    }
    segments.push({
      runId: typeof record.runId === "string" ? record.runId : undefined,
      state: record.state,
      startedAt:
        typeof record.startedAt === "string" ? record.startedAt : undefined,
      endedAt: typeof record.endedAt === "string" ? record.endedAt : undefined,
    });
  }
  return segments;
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

export type CachedTurnRenderUnit = {
  revision: string;
  unit: TurnRenderUnit;
};

export type BuildTurnRenderUnitsOptions = {
  /**
   * 轮次级身份缓存。未变化的轮次直接返回上一次的 unit 对象，
   * 让 `ConversationTurnView` 的 memo 在流式期间继续生效。
   */
  cache?: Map<string, CachedTurnRenderUnit>;
  /**
   * 服务端行变化驱动的轮次版本号。只有该轮的行真正变化时才递增。
   */
  revisions?: Record<string, number>;
  /**
   * 缓存命名空间。同一份缓存跨会话复用时，turnId 可能相同，
   * 必须靠 session 作用域隔离，避免把上一个会话的轮次对象串过来。
   */
  namespace?: string;
};

function fallbackRevision(unit: TurnRenderUnit): string {
  const lastRow = unit.rows[unit.rows.length - 1];
  return [
    unit.rows.length,
    unit.header?.updatedAt ?? "",
    unit.header?.status ?? "",
    unit.userInput?.updatedAt ?? "",
    lastRow?.rowId ?? "",
    lastRow?.updatedAt ?? "",
    unit.status,
    unit.outcome,
  ].join("|");
}

export function buildTurnRenderUnits(
  rows: ConversationRow[],
  options: BuildTurnRenderUnitsOptions = {}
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
        outcome: "running",
        workSegments: [],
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

  const built = [...units.values()].map((unit) => {
    const startedAt =
      payloadText(unit.header, "startedAt") ?? unit.header?.createdAt;
    // 轮次状态只认服务端 turnHeader.state；旧数据缺字段时退回 header.status，
    // 不再扫描 body 行猜“是否还在跑”。
    const state =
      payloadStatus(unit.header, "state") ??
      unit.header?.status ??
      "COMPLETED";
    return {
      ...unit,
      status: state,
      runStatus: state,
      outcome: payloadOutcome(unit.header) ?? fallbackOutcome(state),
      startedAt,
      endedAt: payloadText(unit.header, "endedAt"),
      durationMs:
        payloadNumber(unit.header, "activeMs") ??
        payloadNumber(unit.header, "durationMs"),
      workSegments: readWorkSegments(unit.header),
      title: payloadText(unit.header, "title"),
    };
  });

  const cache = options.cache;
  if (!cache) {
    return built;
  }

  const revisions = options.revisions;
  const namespace = options.namespace;
  const seen = new Set<string>();
  const stabilized = built.map((unit) => {
    const revision =
      revisions && revisions[unit.turnId] !== undefined
        ? `rev:${revisions[unit.turnId]}`
        : fallbackRevision(unit);
    const cacheKey = namespace ? `${namespace}\u0000${unit.turnId}` : unit.turnId;
    const cached = cache.get(cacheKey);
    seen.add(cacheKey);
    if (cached && cached.revision === revision) {
      return cached.unit;
    }
    cache.set(cacheKey, { revision, unit });
    return unit;
  });
  for (const cacheKey of cache.keys()) {
    if (!seen.has(cacheKey)) {
      cache.delete(cacheKey);
    }
  }
  return stabilized;
}
