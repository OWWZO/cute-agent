/**
 * 行 → 用户可见轮次。
 *
 * 这里只做分组，不补任何事实：轮次边界完全由服务端 `turnId` 决定，
 * 前端不再按时间、按 run 或按“谁的行多”二次切分。
 */

import {
  type ConversationRow,
  type ConversationRowStatus,
  type TurnHeaderPayload,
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
  /** 本轮有工具失败；run 成功被终答吸收时标题仍要带失败提示。 */
  hasToolFailure?: boolean;
};

function headerPayload(
  row: ConversationRow | undefined
): TurnHeaderPayload | undefined {
  return row?.kind === "turnHeader" ? row.payload : undefined;
}

function payloadOutcome(
  header: TurnHeaderPayload | undefined
): TurnRunOutcome | undefined {
  const value = header?.runOutcome;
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
  header: TurnHeaderPayload | undefined
): TurnWorkSegment[] {
  const raw = header?.workSegments;
  if (!raw) {
    return [];
  }
  const segments: TurnWorkSegment[] = [];
  for (const item of raw) {
    if (!isConversationRowStatus(item.state)) {
      continue;
    }
    segments.push({
      runId: item.runId,
      state: item.state,
      startedAt: item.startedAt,
      endedAt: item.endedAt,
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

/**
 * 运行态唯一收口：canonical 快照就绪且最后一轮已终态。
 *
 * <p>不再要求 `control.canStop` 先翻假：终答行落账与 control 快照是两帧，
 * canStop 迟到约 0.8 秒时界面还在说「正在推进」、留着停止按钮（动效审计
 * 问题 2）。账本 run 终态本身就是权威事实，canStop 只决定停止/注入按钮
 * 此刻可不可用，不参与「这一轮在不在跑」的判断。</p>
 */
export function resolveCanonicalRunSettled(options: {
  ready: boolean;
  lastTurn?: Pick<TurnRenderUnit, "status" | "runStatus">;
}): boolean {
  return options.ready && isTurnRunSettled(options.lastTurn);
}

/**
 * 用户可见的「这一轮在不在跑」唯一派生（动效批次 A，问题 2/3）。
 *
 * <p>顶栏状态点、轮次状态行、月相、停止按钮、发送↔停止互换、
 * ContextMeter 翻滚全部只认这一份，不再各自直连 `streamLoading` /
 * `control.canStop` 快照——两套状态源交接的窗口期就是终答已出、
 * 运行态还挂着的根因。判定顺序：</p>
 * <ul>
 *   <li>本地已提交、账本还没对账（pending submit）→ 在跑，这是提交
 *       动作本身的事实，不是前端猜终态；</li>
 *   <li>最后一轮账本终态 → 不在跑，哪怕 canStop / streamLoading
 *       快照还没跟上（同一帧收口）；</li>
 *   <li>最后一轮 RUNNING / WAITING_INPUT → 在跑（等待确认与运行的
 *       区分由调用方另行表达，审批界面不变）；</li>
 *   <li>还没有任何轮次（首发/恢复）→ 有 control 快照时只认 canStop
 *       （canStop=false 时不许被迟到的 streamLoading 拉回 busy）；
 *       连快照都没有时才退回 streamLoading。</li>
 * </ul>
 */
export function resolveRunPresenceActive(options: {
  lastTurn?: Pick<TurnRenderUnit, "status" | "runStatus">;
  canStop: boolean;
  hasControlSnapshot: boolean;
  streamLoading: boolean;
  hasPendingSubmit: boolean;
}): boolean {
  if (options.hasPendingSubmit) {
    return true;
  }
  if (options.lastTurn) {
    if (isTurnRunSettled(options.lastTurn)) {
      return false;
    }
    if (
      options.lastTurn.status === "RUNNING" ||
      options.lastTurn.status === "WAITING_INPUT"
    ) {
      return true;
    }
    return options.canStop;
  }
  return options.hasControlSnapshot
    ? options.canStop
    : options.streamLoading;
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
  /**
   * 调用方保证 rows 已按 compareConversationRows 排序（store 的
   * sortedRows / 乐观行合并后仍有序）。为 true 时跳过内部全量 sort；
   * 默认 false 保持旧行为（内部排序），测试与零散调用不受影响。
   */
  rowsSorted?: boolean;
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
  const ordered = options.rowsSorted ? rows : sortConversationRows(rows);
  const cache = options.cache;
  const revisions = options.revisions;
  const namespace = options.namespace;

  // 增量路径：有缓存 + 轮次版本号时，只收集并重建版本号变化的轮次，
  // 未变化轮次直接复用缓存 unit（连行都不收集）。一趟扫描只做
  // turnId 判定与顺序登记，成本与变化量相关而非与会话长度相关。
  // 语义与全量路径一致：版本号没变的轮次本来就会复用缓存 unit。
  if (cache && revisions) {
    const order: string[] = [];
    const dirtyRows = new Map<string, ConversationRow[]>();
    const seenTurns = new Set<string>();
    // 同轮行在排序后基本连续：记住上一行轮次，免每行 Set/Map 查找。
    // 即使轮次交错出现，bucket 仍在 Map 里，语义不受影响。
    let lastTurnId: string | null = null;
    let lastBucket: ConversationRow[] | undefined;
    for (const row of ordered) {
      const turnId = row.turnId || row.runId || "turn:unknown";
      if (turnId !== lastTurnId) {
        lastTurnId = turnId;
        if (!seenTurns.has(turnId)) {
          seenTurns.add(turnId);
          order.push(turnId);
          const cacheKey = namespace ? `${namespace}\u0000${turnId}` : turnId;
          const cached = cache.get(cacheKey);
          const revision = revisions[turnId];
          const clean =
            cached !== undefined &&
            revision !== undefined &&
            cached.revision === `rev:${revision}`;
          if (!clean) {
            dirtyRows.set(turnId, []);
          }
        }
        lastBucket = dirtyRows.get(turnId);
      }
      if (lastBucket) {
        lastBucket.push(row);
      }
    }
    const result = order.map((turnId) => {
      const cacheKey = namespace ? `${namespace}\u0000${turnId}` : turnId;
      const bucket = dirtyRows.get(turnId);
      if (!bucket) {
        return cache.get(cacheKey)!.unit;
      }
      const unit = buildSingleTurnUnit(turnId, bucket);
      const revision =
        revisions[turnId] !== undefined
          ? `rev:${revisions[turnId]}`
          : fallbackRevision(unit);
      cache.set(cacheKey, { revision, unit });
      return unit;
    });
    // 只有缓存比当前轮次多时才可能有已消失轮次要清理。
    if (cache.size > order.length) {
      const seenKeys = new Set(
        order.map((turnId) =>
          namespace ? `${namespace}\u0000${turnId}` : turnId
        )
      );
      for (const cacheKey of cache.keys()) {
        if (!seenKeys.has(cacheKey)) {
          cache.delete(cacheKey);
        }
      }
    }
    return result;
  }

  const units = new Map<string, TurnRenderUnit>();
  for (const row of ordered) {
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

  const built = [...units.values()].map(finalizeTurnUnit);

  if (!cache) {
    return built;
  }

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

/** 单轮分组 + 定稿（增量路径只对变化轮调用）。 */
function buildSingleTurnUnit(
  turnId: string,
  rows: ConversationRow[]
): TurnRenderUnit {
  const unit: TurnRenderUnit = {
    key: turnId,
    turnId,
    runId: rows[0]?.runId ?? "",
    rows: [],
    runStatus: "RUNNING",
    status: "COMPLETED",
    outcome: "running",
    workSegments: [],
  };
  for (const row of rows) {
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
  return finalizeTurnUnit(unit);
}

function finalizeTurnUnit(unit: TurnRenderUnit): TurnRenderUnit {
  const header = headerPayload(unit.header);
  const startedAt = header?.startedAt ?? unit.header?.createdAt;
  const workSegments = readWorkSegments(header);
  // 轮次状态只认服务端 turnHeader.state；旧数据缺字段时退回 header.status，
  // 不再扫描 body 行猜“是否还在跑”。
  let state = header?.state ?? unit.header?.status ?? "COMPLETED";
  // 终态不被 RUNNING 轮头覆盖：轮头行已终态、末段也已终态时，
  // payload 里迟到的 RUNNING 是旧快照，不能让计时重新假活。
  // 续跑重开时末段是 RUNNING，不受此限。
  const latestSegment = workSegments[workSegments.length - 1];
  if (
    state === "RUNNING" &&
    unit.header &&
    isRunSettledStatus(unit.header.status) &&
    (!latestSegment || latestSegment.state !== "RUNNING")
  ) {
    state = unit.header.status;
  }
  // 工具失败信号以服务端轮头为准（summary 首屏没有工具行）；
  // 旧轮头缺字段时用已加载的工具行兜底。
  const hasToolFailure =
    header?.hasToolFailure ??
    unit.rows.some(
      (row) =>
        row.kind === "toolCall" &&
        (row.status === "FAILED" ||
          row.payload.status === "error" ||
          Boolean(row.payload.error?.message))
    );
  return {
    ...unit,
    status: state,
    runStatus: state,
    outcome: payloadOutcome(header) ?? fallbackOutcome(state),
    startedAt,
    endedAt: header?.endedAt,
    durationMs: header?.activeMs ?? header?.durationMs,
    workSegments,
    title: header?.title,
    hasToolFailure,
  };
}
