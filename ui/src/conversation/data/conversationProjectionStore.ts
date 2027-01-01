/**
 * 会话投影前端 store（per-session）。
 *
 * 职责只有两件：
 * 1. 快照整体替换；
 * 2. 序号连续的增量按服务端语义落行。
 *
 * 这里不做“从旧结构反推事实”，也不做跨入口合并。任何入口都读同一份
 * `sessions[sessionId]`，所以主会话、左侧树、右侧面板不会各算一套。
 */

import { create } from "zustand";

import type {
  ConversationDelta,
  ConversationFrame,
} from "../protocol/delta";
import {
  type ConversationRow,
  type ConversationRowStatus,
  type ConversationSessionState,
  type ConversationSnapshot,
  compareConversationRows,
  isTerminalRowStatus,
  normalizeConversationRow,
} from "../protocol/rows";
import {
  publishConversationProgress,
  publishSessionsIndexChanged,
} from "./conversationProjectionSync";
import {
  type OptimisticCommand,
  reconcileOptimisticCommands,
} from "./optimisticCommands";
import { pendingCommandRegistry } from "./pendingCommandRegistry";

export const MAX_INACTIVE_SESSION_PROJECTIONS = 8;
const MAX_OPTIMISTIC_COMMAND_AGE_MS = 24 * 60 * 60 * 1000;

let accessClock = 0;

function nextAccessAt(): number {
  accessClock += 1;
  return accessClock;
}

export type ConversationConnection =
  | "idle"
  | "connecting"
  | "live"
  | "reconnecting"
  | "error";

export type SessionProjectionState = {
  sessionId: string;
  logEpoch: string;
  seq: number;
  watermark: number;
  /** timeline 事件水位（runtime_events.event_seq）；断线重连以 last_event_seq 声明。 */
  eventSeq?: number;
  status: ConversationRowStatus;
  state: ConversationSessionState | null;
  /**
   * 行索引（store 内部可变结构）：增量直接原地更新，不再每帧整表克隆。
   * 消费方不得用它的引用做 memo 依赖——变化信号是 session 对象本身
   * 与 `sortedRows` 的新引用。行对象本身仍不可变，变化的行是新对象。
   */
  rowsById: Record<string, ConversationRow>;
  /**
   * 按 compareConversationRows 排序的行数组，store 增量维护
   * （二分定位替换/插入）。每次行变化提交都是新数组引用，
   * 未变化的行对象引用稳定。消费方只读，不得原地修改。
   */
  sortedRows: ConversationRow[];
  /** 非终态行数（增量维护），streaming 判定不再每帧全表 some。 */
  nonTerminalRowCount: number;
  /**
   * 轮次版本号：只有该轮的行真正变化时才递增。
   * 前端渲染层用它判断能否复用上一帧的 TurnRenderUnit 对象。
   * 与 rowsById 同为 store 内部可变索引，不作 memo 依赖。
   */
  turnRevisions: Record<string, number>;
  /**
   * 实时增量与已入仓行标尺不一致时，按轮记录的平移量（store 内部索引）。
   * 快照换标尺后新轮的实时号可能小于旧轮冷号；首行到达时整轮平移到
   * 现有最大值之后，后续同轮行沿用同一平移量，保持轮内相对顺序。
   */
  turnOrderOffsets: Record<string, number>;
  hasOlder: boolean;
  oldestCursor: string | null;
  latestRequestId: string | null;
  connection: ConversationConnection;
  error: string | null;
  /** 最近一次读取/更新时间，用于淘汰非活跃会话。 */
  lastAccessAt: number;
  /** 是否存在连接租约；大于 0 时永不被淘汰（由 sessionConnection 维护）。 */
  activeConsumers: number;
};

type ConversationProjectionStore = {
  sessions: Record<string, SessionProjectionState>;
  /** 已上行、未对账的命令；按 commandId 去重，不参与快照游标。 */
  optimistic: Record<string, OptimisticCommand>;
  applySnapshot: (
    sessionId: string,
    snapshot: ConversationSnapshot
  ) => void;
  applyDelta: (
    sessionId: string,
    frame: ConversationFrame,
    delta: ConversationDelta
  ) => boolean;
  /**
   * 合并应用一批连续增量，只触发一次 store 提交。
   * 中途失败时保留已应用的前缀并返回 false，由连接层重取快照收敛。
   */
  applyDeltas: (
    sessionId: string,
    items: Array<{ frame: ConversationFrame; delta: ConversationDelta }>
  ) => boolean;
  /** 把更早一页的行按 rowId 合并；不改变实时游标/纪元。 */
  prependOlderRows: (
    sessionId: string,
    snapshot: ConversationSnapshot
  ) => void;
  /**
   * 把按轮补齐的完整轨迹按 rowId 合并进现有投影。
   * 不改变 seq / logEpoch / 会话状态：它只是补行，不是快照。
   */
  mergeRows: (sessionId: string, rows: ConversationRow[]) => void;
  setConnection: (
    sessionId: string,
    connection: ConversationConnection,
    error?: string | null
  ) => void;
  /** 标记/解除一个活跃订阅；同一会话可被主会话、左侧树、右侧面板同时订阅。 */
  setSessionActive: (sessionId: string, active: boolean) => void;
  addOptimisticCommand: (
    command: Omit<OptimisticCommand, "createdAt" | "interrupted"> & {
      createdAt?: number;
    }
  ) => void;
  hydrateOptimisticCommands: (
    sessionId: string,
    commands: Array<{
      commandId: string;
      requestId: string;
      text: string;
      createdAt?: number;
    }>
  ) => void;
  markOptimisticInterrupted: (sessionId: string, requestId: string) => void;
  dropOptimisticCommand: (commandId: string) => void;
  reset: (sessionId: string) => void;
};

export function createEmptySessionProjection(
  sessionId: string
): SessionProjectionState {
  return {
    sessionId,
    logEpoch: "",
    seq: 0,
    watermark: 0,
    eventSeq: 0,
    status: "COMPLETED",
    state: null,
    rowsById: {},
    sortedRows: [],
    nonTerminalRowCount: 0,
    turnRevisions: {},
    turnOrderOffsets: {},
    hasOlder: false,
    oldestCursor: null,
    latestRequestId: null,
    connection: "idle",
    error: null,
    lastAccessAt: 0,
    activeConsumers: 0,
  };
}

let turnRevisionClock = 0;

function nextTurnRevision(): number {
  turnRevisionClock += 1;
  return turnRevisionClock;
}

function turnIdOf(row: ConversationRow): string {
  return row.turnId || row.runId || "turn:unknown";
}

/**
 * 快照重建时复用未变化的行对象。
 *
 * 服务端每次更新都会推进 updatedAt；这三个字段相同即可认为是同一行。
 * 复用对象是前端 memo 和轮次缓存能命中的前提。
 */
function payloadShallowEqual(a: object, b: object): boolean {
  if (a === b) {
    return true;
  }
  const aRecord = a as Record<string, unknown>;
  const bRecord = b as Record<string, unknown>;
  const aKeys = Object.keys(aRecord);
  if (aKeys.length !== Object.keys(bRecord).length) {
    return false;
  }
  for (const key of aKeys) {
    if (aRecord[key] !== bRecord[key]) {
      return false;
    }
  }
  return true;
}

function reuseUnchangedRow(
  existing: ConversationRow | undefined,
  incoming: ConversationRow
): ConversationRow {
  if (
    existing &&
    existing.updatedAt === incoming.updatedAt &&
    existing.status === incoming.status &&
    existing.orderKey === incoming.orderKey &&
    existing.runId === incoming.runId &&
    // 续跑重开时行 status 被终态锁住、updatedAt 也可能同毫秒，
    // 只比上面字段会把 payload 的 RUNNING 重开误判成未变化丢掉。
    // 先浅比（多数未变行 payload 字段是同一批原始值），浅比不过
    // 再全文 stringify 兜底，避免快照重连时每行两次序列化大 payload。
    (payloadShallowEqual(existing.payload, incoming.payload) ||
      JSON.stringify(existing.payload) === JSON.stringify(incoming.payload))
  ) {
    return existing;
  }
  return incoming;
}

export type ConversationDeltaWorkingState = {
  seq: number;
  rowsById: Record<string, ConversationRow>;
  /** 本批提交要发布的新 sortedRows（调用方传入上一帧数组的浅拷贝）。 */
  sortedRows: ConversationRow[];
  nonTerminalRowCount: number;
  status: ConversationRowStatus;
  state: ConversationSessionState | null;
  turnRevisions: Record<string, number>;
  /** 见 SessionProjectionState.turnOrderOffsets；旧调用方不传时内部新建。 */
  turnOrderOffsets?: Record<string, number>;
};

function isNonTerminal(row: ConversationRow): boolean {
  return !isTerminalRowStatus(row.status);
}

export function countNonTerminalRows(
  rows: Iterable<ConversationRow>
): number {
  let count = 0;
  for (const row of rows) {
    if (isNonTerminal(row)) {
      count += 1;
    }
  }
  return count;
}

/** 二分找 row 在 sortedRows 中的下标；不存在返回 -1。 */
function findSortedRowIndex(
  sortedRows: ConversationRow[],
  row: ConversationRow
): number {
  let low = 0;
  let high = sortedRows.length - 1;
  while (low <= high) {
    const mid = (low + high) >> 1;
    const cmp = compareConversationRows(sortedRows[mid], row);
    if (cmp === 0) {
      return sortedRows[mid].rowId === row.rowId ? mid : -1;
    }
    if (cmp < 0) {
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }
  return -1;
}

/** 二分找插入点（保持 compareConversationRows 顺序）。 */
function sortedInsertIndex(
  sortedRows: ConversationRow[],
  row: ConversationRow
): number {
  let low = 0;
  let high = sortedRows.length;
  while (low < high) {
    const mid = (low + high) >> 1;
    if (compareConversationRows(sortedRows[mid], row) < 0) {
      low = mid + 1;
    } else {
      high = mid;
    }
  }
  return low;
}

/**
 * 把一行变化落到 sortedRows + 非终态计数上。
 * existing 为 undefined 表示新增；next 为 undefined 表示删除。
 */
function applySortedRowChange(
  working: Pick<
    ConversationDeltaWorkingState,
    "sortedRows" | "nonTerminalRowCount"
  >,
  existing: ConversationRow | undefined,
  next: ConversationRow | undefined
): void {
  if (existing && isNonTerminal(existing)) {
    working.nonTerminalRowCount -= 1;
  }
  if (next && isNonTerminal(next)) {
    working.nonTerminalRowCount += 1;
  }
  if (existing && next && existing.orderKey === next.orderKey) {
    const index = findSortedRowIndex(working.sortedRows, existing);
    if (index >= 0) {
      working.sortedRows[index] = next;
      return;
    }
  }
  if (existing) {
    const index = findSortedRowIndex(working.sortedRows, existing);
    if (index >= 0) {
      working.sortedRows.splice(index, 1);
    }
  }
  if (next) {
    working.sortedRows.splice(
      sortedInsertIndex(working.sortedRows, next),
      0,
      next
    );
  }
}

/**
 * 把一条增量落到可变工作副本上。
 *
 * 只有真正改动了行才推进该轮 revision；`updateState` 与终态拒绝追加
 * 只推进 seq，不触发轮次重渲染。
 */
/**
 * 入参增量拼接有界化：超限保留头（path 等前置字段）+ 尾（正文尾部），
 * 中间省略；计数认后端未截断值，终态 upsert 回窗口口径。
 * 防止超长 write 让前端 inputText 无界增长、预览每帧全量扫描。
 */
const TOOL_INPUT_TEXT_CAP = 32768;
const TOOL_INPUT_HEAD = 1024;
const TOOL_INPUT_TRUNCATED = "...[truncated]";

function capToolInputText(text: string): string {
  if (text.length <= TOOL_INPUT_TEXT_CAP) {
    return text;
  }
  const tailLength =
    TOOL_INPUT_TEXT_CAP - TOOL_INPUT_HEAD - TOOL_INPUT_TRUNCATED.length;
  return (
    text.slice(0, TOOL_INPUT_HEAD) +
    TOOL_INPUT_TRUNCATED +
    text.slice(text.length - tailLength)
  );
}

export function applyConversationDeltaWork(
  working: ConversationDeltaWorkingState,
  frame: ConversationFrame,
  delta: ConversationDelta
): boolean {
  // 区间语义：fromSeq 与本地水位衔接即可应用，区间内可含被
  // replayable 档位过滤掉的序号；旧服务端无 fromSeq 时退化为 seq+1。
  const fromSeq =
    frame.fromSeq !== undefined && frame.toSeq === frame.seq
      ? frame.fromSeq
      : frame.seq - 1;
  if (fromSeq !== working.seq || frame.seq <= working.seq) {
    return false;
  }

  if (delta.op === "upsertRow") {
    const incomingRow = delta.row;
    if (!incomingRow) {
      return false;
    }
    const existing = working.rowsById[incomingRow.rowId];
    let row = incomingRow;
    if (!existing) {
      // 标尺切换防护：快照已把旧轮换成冷号（runId×10⁶ 量级）后，
      // 新轮首行的实时号若仍小于现有最大值，直接入仓会让新轮排到
      // 旧轮上面。首行到达时整轮平移到最大值之后并记住平移量，
      // 同轮后续新行沿用；已有行更新走 mergeRow 保留首见号，不受影响。
      const offsets = (working.turnOrderOffsets ??= {});
      const turnId = turnIdOf(row);
      const knownOffset = offsets[turnId];
      if (knownOffset) {
        row = { ...row, orderKey: row.orderKey + knownOffset };
      } else if (
        working.turnRevisions[turnId] === undefined &&
        working.sortedRows.length > 0
      ) {
        const maxOrderKey =
          working.sortedRows[working.sortedRows.length - 1].orderKey;
        if (row.orderKey <= maxOrderKey) {
          const offset = maxOrderKey + 1 - row.orderKey;
          offsets[turnId] = offset;
          row = { ...row, orderKey: row.orderKey + offset };
        }
      }
    }
    const merged = existing ? mergeRow(existing, row, "live") : row;
    if (merged !== existing) {
      working.rowsById[row.rowId] = merged;
      applySortedRowChange(working, existing, merged);
      working.turnRevisions[turnIdOf(merged)] = nextTurnRevision();
    }
    working.seq = frame.seq;
    return true;
  }

  if (delta.op === "appendText") {
    const existing = delta.rowId ? working.rowsById[delta.rowId] : undefined;
    if (!existing) {
      return false;
    }
    if (existing.status && isTerminalRowStatus(existing.status)) {
      // 终态行拒绝追加；序号仍前进，避免把一条无害迟到帧当成断流。
    } else if (
      (delta.field ?? "text") === "text" &&
      delta.text &&
      (existing.kind === "assistantText" || existing.kind === "reasoning")
    ) {
      const next = {
        ...existing,
        updatedAt: frame.sentAt || existing.updatedAt,
        payload: {
          ...existing.payload,
          text: String(existing.payload.text ?? "") + delta.text,
        },
      } as ConversationRow;
      working.rowsById[existing.rowId] = next;
      applySortedRowChange(working, existing, next);
      working.turnRevisions[turnIdOf(existing)] = nextTurnRevision();
    } else if (delta.field === "inputText" && existing.kind === "toolCall") {
      // 入参增量接在当前 inputText（首帧/快照窗口）尾部续拼；
      // 片段可为空（敏感值被脱敏扣住），计数仍随帧更新跳动。
      const payload = existing.payload as Record<string, unknown>;
      const next = {
        ...existing,
        updatedAt: frame.sentAt || existing.updatedAt,
        payload: {
          ...payload,
          inputText: capToolInputText(
            String(payload.inputText ?? "") + (delta.text ?? "")
          ),
          ...(delta.inputTruncated != null
            ? { inputTruncated: delta.inputTruncated }
            : {}),
          ...(delta.inputLength != null
            ? { inputLength: delta.inputLength }
            : {}),
          ...(delta.inputBodyLength != null
            ? { inputBodyLength: delta.inputBodyLength }
            : {}),
          ...(delta.inputLineCount != null
            ? { inputLineCount: delta.inputLineCount }
            : {}),
        },
      } as ConversationRow;
      working.rowsById[existing.rowId] = next;
      applySortedRowChange(working, existing, next);
      working.turnRevisions[turnIdOf(existing)] = nextTurnRevision();
    }
    // 未知 field / kind 不匹配：丢弃文本只推进水位，终态 upsert 收口。
    working.seq = frame.seq;
    return true;
  }

  if (delta.op === "updateStatus") {
    const existing = delta.rowId ? working.rowsById[delta.rowId] : undefined;
    if (!existing) {
      return false;
    }
    const incoming = delta.status;
    if (
      incoming &&
      !(
        existing.status &&
        isTerminalRowStatus(existing.status) &&
        !isTerminalRowStatus(incoming)
      )
    ) {
      const next = {
        ...existing,
        status: incoming,
        updatedAt: frame.sentAt || existing.updatedAt,
      };
      working.rowsById[existing.rowId] = next;
      applySortedRowChange(working, existing, next);
      working.turnRevisions[turnIdOf(existing)] = nextTurnRevision();
      if (
        existing.rowId.startsWith("turn:") &&
        existing.rowId.endsWith(":header")
      ) {
        working.status = incoming;
      }
    }
    working.seq = frame.seq;
    return true;
  }

  if (delta.op === "updateState") {
    // 字段级整体替换；不深合并，避免旧字段在服务端删除后仍残留。
    working.state = delta.state ?? null;
    working.seq = frame.seq;
    return true;
  }

  if (delta.rowId) {
    const existing = working.rowsById[delta.rowId];
    delete working.rowsById[delta.rowId];
    if (existing) {
      applySortedRowChange(working, existing, undefined);
      working.turnRevisions[turnIdOf(existing)] = nextTurnRevision();
    }
  }
  working.seq = frame.seq;
  return true;
}

function hasPayloadContent(payload: object): boolean {
  return Object.values(payload as Record<string, unknown>).some(
    (value) => value != null && String(value).trim().length > 0
  );
}

const TERMINAL_HEADER_KEYS = [
  "state",
  "status",
  "runOutcome",
  "closed",
  "endedAt",
  "activeMs",
  "durationMs",
  "conclusionRowId",
  "workSegments",
] as const;

/**
 * 已终态轮头收到 RUNNING 载荷时区分续跑重开与迟到覆盖：
 * 续跑的 workSegments 末段是新 runId（不在已有 runIds 里），放行；
 * 末段仍是已有 run（或没有新段）的是迟到快照/重放，不能覆盖终态，
 * 否则 payload.state 回到 RUNNING、计时假活（行 status 的终态锁挡不住 payload）。
 */
function isStaleRunningHeader(
  existing: ConversationRow,
  incoming: ConversationRow
): boolean {
  if (
    existing.kind !== "turnHeader" ||
    incoming.kind !== "turnHeader" ||
    !existing.status ||
    !isTerminalRowStatus(existing.status)
  ) {
    return false;
  }
  const incomingPayload = incoming.payload;
  if (
    incomingPayload.state !== "RUNNING" &&
    incomingPayload.status !== "RUNNING"
  ) {
    return false;
  }
  const segments = incomingPayload.workSegments ?? [];
  const latestSegmentRunId = segments[segments.length - 1]?.runId;
  if (!latestSegmentRunId) {
    return true;
  }
  if (latestSegmentRunId === existing.runId) {
    return true;
  }
  return (existing.payload.runIds ?? []).includes(latestSegmentRunId);
}

/**
 * 同一行的二次到达：终态是单向锁，空正文不能覆盖已有正文。
 * 其余字段以服务端最新一次 upsert 为准。
 *
 * orderKey 分两种合并：实时增量（live）保留首见号，避免流式期间行
 * 搬家；快照/按轮补载（authoritative）是账本权威顺序，必须让新号
 * 纠正旧号——否则实时小号终答与冷号思考混排时，思考会被排到终答
 * 下面，且会话内永远纠不回来（只能刷新）。
 */
function mergeRow(
  existing: ConversationRow,
  incoming: ConversationRow,
  orderKeySource: "live" | "authoritative"
): ConversationRow {
  const status =
    existing.status && isTerminalRowStatus(existing.status)
      ? existing.status
      : incoming.status;
  let payload =
    existing.kind === incoming.kind && !hasPayloadContent(incoming.payload)
      ? existing.payload
      : incoming.payload;
  if (isStaleRunningHeader(existing, incoming)) {
    const restored: Record<string, unknown> = {
      ...(payload as Record<string, unknown>),
    };
    const existingPayload = existing.payload as Record<string, unknown>;
    for (const key of TERMINAL_HEADER_KEYS) {
      if (key in existingPayload) {
        restored[key] = existingPayload[key];
      } else {
        delete restored[key];
      }
    }
    if (existingPayload.hasToolFailure === true) {
      restored.hasToolFailure = true;
    }
    payload = restored as typeof payload;
  }
  return {
    ...existing,
    ...incoming,
    status,
    orderKey:
      orderKeySource === "authoritative" ||
      // 实时增量跨 run 号段（10⁶ 区间）变化是服务端把临时号段
      // 纠正到账本号段的 rekey，必须接受；同号段内仍保留首见号。
      Math.floor(existing.orderKey / 1_000_000) !==
        Math.floor(incoming.orderKey / 1_000_000)
        ? incoming.orderKey || existing.orderKey
        : existing.orderKey || incoming.orderKey,
    createdAt: existing.createdAt || incoming.createdAt,
    payload,
  } as ConversationRow;
}

function sortedRows(rowsById: Record<string, ConversationRow>): ConversationRow[] {
  return Object.values(rowsById).sort(compareConversationRows);
}

function evictInactiveSessions(
  sessions: Record<string, SessionProjectionState>
): {
  sessions: Record<string, SessionProjectionState>;
  evicted: string[];
} {
  // 每帧提交都会走到这里：先计数，未超限直接返回，不做 filter+sort。
  let inactiveCount = 0;
  for (const session of Object.values(sessions)) {
    if (session.activeConsumers <= 0) {
      inactiveCount += 1;
    }
  }
  if (inactiveCount <= MAX_INACTIVE_SESSION_PROJECTIONS) {
    return { sessions, evicted: [] };
  }
  const inactive = Object.values(sessions)
    .filter((session) => session.activeConsumers <= 0)
    .sort((left, right) => left.lastAccessAt - right.lastAccessAt);
  const next = { ...sessions };
  const removeCount = inactive.length - MAX_INACTIVE_SESSION_PROJECTIONS;
  const evicted: string[] = [];
  for (let index = 0; index < removeCount; index += 1) {
    delete next[inactive[index].sessionId];
    evicted.push(inactive[index].sessionId);
  }
  return { sessions: next, evicted };
}

function pruneOptimisticCommands(
  optimistic: Record<string, OptimisticCommand>,
  evictedSessionIds: string[]
): Record<string, OptimisticCommand> {
  if (evictedSessionIds.length === 0) {
    let hasAny = false;
    for (const commandId in optimistic) {
      void commandId;
      hasAny = true;
      break;
    }
    if (!hasAny) {
      return optimistic;
    }
  }
  const now = Date.now();
  const evicted = new Set(evictedSessionIds);
  const localPendingBySession = new Map<string, Set<string>>();
  let changed = false;
  const next: Record<string, OptimisticCommand> = {};
  for (const [commandId, command] of Object.entries(optimistic)) {
    if (evicted.has(command.sessionId)) {
      changed = true;
      continue;
    }
    if (now - command.createdAt > MAX_OPTIMISTIC_COMMAND_AGE_MS) {
      let pendingIds = localPendingBySession.get(command.sessionId);
      if (!pendingIds) {
        pendingIds = new Set(
          pendingCommandRegistry
            .list(command.sessionId)
            .map((item) => item.commandId)
        );
        localPendingBySession.set(command.sessionId, pendingIds);
      }
      if (!pendingIds.has(command.commandId)) {
        changed = true;
        continue;
      }
    }
    next[commandId] = command;
  }
  return changed ? next : optimistic;
}

export const useConversationProjectionStore =
  create<ConversationProjectionStore>((set, get) => ({
    sessions: {},
    optimistic: {},

    applySnapshot: (sessionId, snapshot) => {
      if (!sessionId) {
        return;
      }
      const before = get().sessions[sessionId];
      set((state) => {
        const current = state.sessions[sessionId];
        // 同一纪元里迟到的短快照不能把已经收到的更长正文截短。
        if (
          current &&
          current.logEpoch &&
          snapshot.logEpoch &&
          current.logEpoch === snapshot.logEpoch &&
          snapshot.seq < current.seq
        ) {
          return state;
        }
        const rowsById: Record<string, ConversationRow> = {};
        // turnRevisions 是 store 内部可变索引，原地递增即可，不整表克隆。
        const turnRevisions = current?.turnRevisions ?? {};
        let minOrderKey = Number.POSITIVE_INFINITY;
        for (const raw of snapshot.rows) {
          const incoming = normalizeConversationRow(raw);
          if (incoming) {
            const existing = current?.rowsById[incoming.rowId];
            // 快照同样不能用迟到的 RUNNING 轮头覆盖已终态轮头；
            // 先走 mergeRow 的终态锁，再做未变化行复用。
            const merged = existing
              ? mergeRow(existing, incoming, "authoritative")
              : incoming;
            const row = reuseUnchangedRow(existing, merged);
            rowsById[row.rowId] = row;
            if (
              row !== existing ||
              turnRevisions[turnIdOf(row)] === undefined
            ) {
              turnRevisions[turnIdOf(row)] = nextTurnRevision();
            }
            minOrderKey = Math.min(minOrderKey, row.orderKey);
          }
        }
        /**
         * 快照只覆盖 tail 时，本地已经加载的更早页仍然有效。
         * 丢弃它们会让用户在断线重连/新 run 唤醒后突然失去刚翻出来的历史；
         * 只有服务端明确说“没有更早内容”时才整体替换。
         */
        let oldestCursor = snapshot.oldestCursor ?? null;
        if (snapshot.hasOlder && current) {
          let preserved = false;
          for (const existing of Object.values(current.rowsById)) {
            if (!rowsById[existing.rowId] && existing.orderKey < minOrderKey) {
              rowsById[existing.rowId] = existing;
              preserved = true;
            }
          }
          if (preserved && current.oldestCursor) {
            oldestCursor = current.oldestCursor;
          }
        }
        const snapshotSortedRows = sortedRows(rowsById);
        const eviction = evictInactiveSessions({
          ...state.sessions,
          [sessionId]: {
            ...(current ?? createEmptySessionProjection(sessionId)),
            sessionId,
            logEpoch: snapshot.logEpoch,
            seq: snapshot.seq,
            watermark: snapshot.watermark,
            // 事件水位只进不退：旧服务端快照缺 eventSeq 时保留本地水位。
            eventSeq: Math.max(current?.eventSeq ?? 0, snapshot.eventSeq ?? 0),
            status: snapshot.status,
            state: snapshot.state ?? null,
            rowsById,
            sortedRows: snapshotSortedRows,
            nonTerminalRowCount: countNonTerminalRows(snapshotSortedRows),
            turnRevisions,
            // 快照即换标尺：旧的实时平移量作废，新轮由增量防护重新判定。
            turnOrderOffsets: {},
            hasOlder: snapshot.hasOlder,
            oldestCursor,
            latestRequestId: snapshot.latestRequestId ?? null,
            lastAccessAt: nextAccessAt(),
            error: null,
          },
        });
        return {
          optimistic: pruneOptimisticCommands(
            reconcileOptimisticCommands(
              state.optimistic,
              sessionId,
              snapshotSortedRows,
              snapshot.state ?? null
            ),
            eviction.evicted
          ),
          sessions: eviction.sessions,
        };
      });
      const applied = get().sessions[sessionId];
      // set 里被拒绝（同纪元更短快照）时返回原对象，不广播旧水位。
      if (applied && applied !== before) {
        publishConversationProgress(sessionId, applied.logEpoch, applied.seq);
        if (!before || before.status !== applied.status) {
          // 侧栏的运行态/终态跟着快照走；广播只触发其它标签页重取权威列表。
          publishSessionsIndexChanged();
        }
      }
    },

    applyDelta: (sessionId, frame, delta) => {
      const current = get().sessions[sessionId];
      if (!current) {
        return false;
      }
      if (
        current.logEpoch &&
        frame.logEpoch &&
        current.logEpoch !== frame.logEpoch
      ) {
        return false;
      }
      // rowsById / turnRevisions 原地更新（内部索引），sortedRows 浅拷贝
      // 一份新数组发布变化；不再每帧整表克隆两个 Record。
      const working: ConversationDeltaWorkingState = {
        seq: current.seq,
        rowsById: current.rowsById,
        sortedRows: current.sortedRows.slice(),
        nonTerminalRowCount: current.nonTerminalRowCount,
        status: current.status,
        state: current.state,
        turnRevisions: current.turnRevisions,
        turnOrderOffsets: current.turnOrderOffsets ?? {},
      };
      if (!applyConversationDeltaWork(working, frame, delta)) {
        return false;
      }

      set((state) => {
        const eviction = evictInactiveSessions({
          ...state.sessions,
          [sessionId]: {
            ...current,
            seq: working.seq,
            watermark: Math.max(current.watermark, working.seq),
            rowsById: working.rowsById,
            sortedRows: working.sortedRows,
            nonTerminalRowCount: working.nonTerminalRowCount,
            status: working.status,
            state: working.state,
            turnRevisions: working.turnRevisions,
            turnOrderOffsets: working.turnOrderOffsets ?? {},
            lastAccessAt: nextAccessAt(),
          },
        });
        return {
          optimistic: pruneOptimisticCommands(
            reconcileOptimisticCommands(
              state.optimistic,
              sessionId,
              working.sortedRows,
              working.state
            ),
            eviction.evicted
          ),
          sessions: eviction.sessions,
        };
      });
      if (get().sessions[sessionId]?.status !== current.status) {
        publishSessionsIndexChanged();
      }
      publishConversationProgress(
        sessionId,
        frame.logEpoch || current.logEpoch,
        frame.seq
      );
      return true;
    },

    applyDeltas: (sessionId, items) => {
      const current = get().sessions[sessionId];
      if (!current || items.length === 0) {
        return false;
      }
      const working: ConversationDeltaWorkingState = {
        seq: current.seq,
        rowsById: current.rowsById,
        sortedRows: current.sortedRows.slice(),
        nonTerminalRowCount: current.nonTerminalRowCount,
        status: current.status,
        state: current.state,
        turnRevisions: current.turnRevisions,
        turnOrderOffsets: current.turnOrderOffsets ?? {},
      };
      // 同一批次内连续 appendText 到同一行先合并文本再落行：
      // 原实现每条都拼一次全文（k 条 = k 次 O(正文) 拷贝 + k 个行对象），
      // 中间状态本就不会被渲染。序号按条数推进，失败语义不变：
      // 行不存在时整组失败、已应用前缀保留。
      type MergedItem = {
        frame: ConversationFrame;
        delta: ConversationDelta;
        itemCount: number;
      };
      const mergedItems: MergedItem[] = [];
      for (const item of items) {
        const previous = mergedItems[mergedItems.length - 1];
        const itemFromSeq =
          item.frame.fromSeq !== undefined && item.frame.toSeq === item.frame.seq
            ? item.frame.fromSeq
            : item.frame.seq - 1;
        if (
          previous &&
          previous.delta.op === "appendText" &&
          item.delta.op === "appendText" &&
          previous.delta.rowId &&
          previous.delta.rowId === item.delta.rowId &&
          (previous.delta.field ?? "text") === (item.delta.field ?? "text") &&
          itemFromSeq === previous.frame.seq &&
          item.frame.logEpoch === previous.frame.logEpoch
        ) {
          previous.delta = {
            ...previous.delta,
            text: (previous.delta.text ?? "") + (item.delta.text ?? ""),
            ...(item.delta.inputTruncated !== undefined
              ? { inputTruncated: item.delta.inputTruncated }
              : {}),
            ...(item.delta.inputLength !== undefined
              ? { inputLength: item.delta.inputLength }
              : {}),
            ...(item.delta.inputBodyLength !== undefined
              ? { inputBodyLength: item.delta.inputBodyLength }
              : {}),
            ...(item.delta.inputLineCount !== undefined
              ? { inputLineCount: item.delta.inputLineCount }
              : {}),
          };
          // 合并帧区间覆盖两帧：fromSeq 取首帧，seq/toSeq 取末帧。
          previous.frame = {
            ...item.frame,
            toSeq: item.frame.seq,
            fromSeq:
              previous.frame.fromSeq !== undefined &&
              previous.frame.toSeq === previous.frame.seq
                ? previous.frame.fromSeq
                : previous.frame.seq - 1,
          };
          previous.itemCount += 1;
          continue;
        }
        mergedItems.push({ frame: item.frame, delta: item.delta, itemCount: 1 });
      }
      let applied = 0;
      for (const item of mergedItems) {
        if (
          current.logEpoch &&
          item.frame.logEpoch &&
          current.logEpoch !== item.frame.logEpoch
        ) {
          break;
        }
        if (!applyConversationDeltaWork(working, item.frame, item.delta)) {
          break;
        }
        applied += item.itemCount;
      }
      if (applied === 0) {
        return false;
      }

      set((state) => {
        const eviction = evictInactiveSessions({
          ...state.sessions,
          [sessionId]: {
            ...current,
            seq: working.seq,
            watermark: Math.max(current.watermark, working.seq),
            rowsById: working.rowsById,
            sortedRows: working.sortedRows,
            nonTerminalRowCount: working.nonTerminalRowCount,
            status: working.status,
            state: working.state,
            turnRevisions: working.turnRevisions,
            turnOrderOffsets: working.turnOrderOffsets ?? {},
            lastAccessAt: nextAccessAt(),
          },
        });
        return {
          optimistic: pruneOptimisticCommands(
            reconcileOptimisticCommands(
              state.optimistic,
              sessionId,
              working.sortedRows,
              working.state
            ),
            eviction.evicted
          ),
          sessions: eviction.sessions,
        };
      });
      if (get().sessions[sessionId]?.status !== current.status) {
        publishSessionsIndexChanged();
      }
      const lastApplied = items[applied - 1];
      publishConversationProgress(
        sessionId,
        lastApplied.frame.logEpoch || current.logEpoch,
        working.seq
      );
      return applied === items.length;
    },

    prependOlderRows: (sessionId, snapshot) => {
      if (!sessionId) {
        return;
      }
      if (snapshot.sessionId && snapshot.sessionId !== sessionId) {
        return;
      }
      set((state) => {
        const current = state.sessions[sessionId];
        if (!current) {
          return state;
        }
        const rowsById = current.rowsById;
        const turnRevisions = current.turnRevisions;
        const added: ConversationRow[] = [];
        for (const raw of snapshot.rows) {
          const row = normalizeConversationRow(raw);
          // 同 rowId 以现有行为准：实时状态永远比历史页新。
          if (row && !rowsById[row.rowId]) {
            rowsById[row.rowId] = row;
            added.push(row);
            turnRevisions[turnIdOf(row)] = nextTurnRevision();
          }
        }
        // 更早页与现有行不同标尺时（冷号页 vs 实时小号尾部），
        // 整页平移到现有最小号之前，保持页内相对顺序，不让旧轮
        // 跳到新轮后面。
        if (added.length > 0 && current.sortedRows.length > 0) {
          const currentMin = current.sortedRows[0].orderKey;
          const addedMin = Math.min(...added.map((row) => row.orderKey));
          if (addedMin >= currentMin) {
            const addedMax = Math.max(...added.map((row) => row.orderKey));
            const offset = currentMin - 1 - addedMax;
            for (let index = 0; index < added.length; index += 1) {
              const shifted = {
                ...added[index],
                orderKey: added[index].orderKey + offset,
              };
              added[index] = shifted;
              rowsById[shifted.rowId] = shifted;
            }
          }
        }
        // 更早页与现有行归并排序，不整表重排。
        added.sort(compareConversationRows);
        const mergedSorted: ConversationRow[] = [];
        let existingIndex = 0;
        let addedIndex = 0;
        while (
          existingIndex < current.sortedRows.length ||
          addedIndex < added.length
        ) {
          if (
            addedIndex >= added.length ||
            (existingIndex < current.sortedRows.length &&
              compareConversationRows(
                current.sortedRows[existingIndex],
                added[addedIndex]
              ) <= 0)
          ) {
            mergedSorted.push(current.sortedRows[existingIndex]);
            existingIndex += 1;
          } else {
            mergedSorted.push(added[addedIndex]);
            addedIndex += 1;
          }
        }
        const eviction = evictInactiveSessions({
          ...state.sessions,
          [sessionId]: {
            ...current,
            rowsById,
            sortedRows: mergedSorted,
            nonTerminalRowCount:
              current.nonTerminalRowCount + countNonTerminalRows(added),
            turnRevisions,
            hasOlder: snapshot.hasOlder,
            oldestCursor: snapshot.hasOlder
              ? snapshot.oldestCursor ?? current.oldestCursor
              : null,
            lastAccessAt: nextAccessAt(),
          },
        });
        return {
          optimistic: pruneOptimisticCommands(state.optimistic, eviction.evicted),
          sessions: eviction.sessions,
        };
      });
    },

    mergeRows: (sessionId, incomingRows) => {
      if (!sessionId || incomingRows.length === 0) {
        return;
      }
      const current = get().sessions[sessionId];
      if (!current) {
        return;
      }
      const rowsById = current.rowsById;
      const turnRevisions = current.turnRevisions;
      const working = {
        sortedRows: current.sortedRows.slice(),
        nonTerminalRowCount: current.nonTerminalRowCount,
      };
      // 按轮补载是权威顺序，但整轮号段可能与已入仓行不同标尺
      // （实时小号 vs 冷号 runId×10⁶）。直接采用冷号会让这一轮
      // 跳到后面所有轮次之后；用任一同行锚点把整批平移到现有
      // 轮次位置，轮内相对顺序与间隔原样保留，思考仍落在终答前。
      const normalizedRows: ConversationRow[] = [];
      for (const raw of incomingRows) {
        const incoming = normalizeConversationRow(raw);
        if (incoming) {
          normalizedRows.push(incoming);
        }
      }
      let orderOffset = 0;
      for (const incoming of normalizedRows) {
        const existing = rowsById[incoming.rowId];
        if (existing?.orderKey && incoming.orderKey) {
          orderOffset = existing.orderKey - incoming.orderKey;
          break;
        }
      }
      let changed = false;
      for (const normalized of normalizedRows) {
        const incoming =
          orderOffset === 0
            ? normalized
            : { ...normalized, orderKey: normalized.orderKey + orderOffset };
        const existing = rowsById[incoming.rowId];
        // 按轮补齐的旧行也不能覆盖终态轮头（mergeRow 内含终态锁）。
        const merged = existing
          ? mergeRow(existing, incoming, "authoritative")
          : incoming;
        const row = reuseUnchangedRow(existing, merged);
        if (row === existing) {
          continue;
        }
        rowsById[row.rowId] = row;
        applySortedRowChange(working, existing, row);
        turnRevisions[turnIdOf(row)] = nextTurnRevision();
        changed = true;
      }
      if (!changed) {
        return;
      }
      set((state) => ({
        sessions: {
          ...state.sessions,
          [sessionId]: {
            ...current,
            rowsById,
            sortedRows: working.sortedRows,
            nonTerminalRowCount: working.nonTerminalRowCount,
            turnRevisions,
            lastAccessAt: nextAccessAt(),
          },
        },
      }));
    },

    setConnection: (sessionId, connection, error = null) => {
      if (!sessionId) {
        return;
      }
      set((state) => {
        const current = state.sessions[sessionId];
        if (!current) {
          return state;
        }
        const eviction = evictInactiveSessions({
          ...state.sessions,
          [sessionId]: {
            ...current,
            connection,
            error,
            lastAccessAt: nextAccessAt(),
          },
        });
        return {
          optimistic: pruneOptimisticCommands(state.optimistic, eviction.evicted),
          sessions: eviction.sessions,
        };
      });
    },

    setSessionActive: (sessionId, active) => {
      if (!sessionId) {
        return;
      }
      set((state) => {
        const current = state.sessions[sessionId];
        if (!current && !active) {
          return state;
        }
        const base = current ?? createEmptySessionProjection(sessionId);
        const activeConsumers = Math.max(
          0,
          base.activeConsumers + (active ? 1 : -1)
        );
        const eviction = evictInactiveSessions({
          ...state.sessions,
          [sessionId]: {
            ...base,
            activeConsumers,
            lastAccessAt: nextAccessAt(),
          },
        });
        return {
          optimistic: pruneOptimisticCommands(state.optimistic, eviction.evicted),
          sessions: eviction.sessions,
        };
      });
    },

    addOptimisticCommand: (command) => {
      if (!command?.commandId || !command.sessionId) {
        return;
      }
      set((state) => ({
        optimistic: {
          ...state.optimistic,
          [command.commandId]: {
            ...command,
            createdAt: command.createdAt ?? Date.now(),
            interrupted: false,
          },
        },
      }));
    },

    hydrateOptimisticCommands: (sessionId, commands) => {
      if (!sessionId || !commands.length) {
        return;
      }
      set((state) => {
        let changed = false;
        const next = { ...state.optimistic };
        for (const command of commands) {
          if (!command.commandId || next[command.commandId]) {
            continue;
          }
          next[command.commandId] = {
            commandId: command.commandId,
            requestId: command.requestId,
            sessionId,
            text: command.text,
            createdAt: command.createdAt ?? Date.now(),
            interrupted: false,
          };
          changed = true;
        }
        return changed ? { optimistic: next } : state;
      });
    },

    markOptimisticInterrupted: (sessionId, requestId) => {
      set((state) => {
        let changed = false;
        const next = { ...state.optimistic };
        for (const [commandId, command] of Object.entries(next)) {
          if (
            command.sessionId === sessionId &&
            command.requestId === requestId &&
            !command.interrupted
          ) {
            next[commandId] = { ...command, interrupted: true };
            changed = true;
          }
        }
        return changed ? { optimistic: next } : state;
      });
    },

    dropOptimisticCommand: (commandId) => {
      if (!commandId) {
        return;
      }
      set((state) => {
        if (!state.optimistic[commandId]) {
          return state;
        }
        const optimistic = { ...state.optimistic };
        delete optimistic[commandId];
        return { optimistic };
      });
    },

    reset: (sessionId) => {
      set((state) => {
        const optimistic = Object.fromEntries(
          Object.entries(state.optimistic).filter(
            ([, command]) => command.sessionId !== sessionId
          )
        );
        const optimisticChanged =
          Object.keys(optimistic).length !== Object.keys(state.optimistic).length;
        if (!state.sessions[sessionId]) {
          return optimisticChanged ? { optimistic } : state;
        }
        const sessions = { ...state.sessions };
        delete sessions[sessionId];
        return { sessions, optimistic };
      });
    },
  }));

export function selectSessionProjection(
  sessionId: string
): (state: ConversationProjectionStore) => SessionProjectionState | undefined {
  return (state) => state.sessions[sessionId];
}

export function selectSessionRows(sessionId: string): ConversationRow[] {
  const state = useConversationProjectionStore.getState().sessions[sessionId];
  return state ? state.sortedRows : [];
}
