/**
 * 会话展示行 SSE 的连接租约（per-session）。
 *
 * <p>同一会话可能同时被主会话、左侧会话树、右侧 Agent 面板、子 Agent 预览
 * 订阅。连接本身与 React 生命周期解耦：第一个消费者建立唯一一条 rows SSE，
 * 后续消费者只增加引用；最后一个消费者释放后保留一小段 keep-warm，避免
 * StrictMode 双挂载或快速切 tab 把连接闪断。</p>
 *
 * <p>浏览器对同源 HTTP/1.1 连接有 6 条上限，这里的目标是让“同一会话开 N 个
 * 面板”只占 1 条，而不是让每个面板各建一条。</p>
 */

import {
  subscribeSessionRunSubmitted,
  subscribeSessionRunWake,
} from "@/events/sessionEvents";
import {
  buildConversationRowsStreamUrl,
  chooseConversationDelivery,
  type ConversationResumeBase,
  conversationProjectionApi,
} from "@/services/conversationProjection";
import { conversationHistoryApi } from "@/services/agentConversation";
import querySSE from "@/utils/querySSE";

import {
  type ConversationDelta,
  type ConversationFrame,
  normalizeConversationFrame,
} from "../protocol/delta";
import { normalizeConversationSnapshot } from "../protocol/snapshot";
import {
  CONVERSATION_PROTOCOL_VERSION,
  isConversationProtocolCompatible,
} from "../protocol/rows";
import { useConversationProjectionStore } from "./conversationProjectionStore";
import {
  type ConversationProjectionProgress,
  subscribeConversationProjectionProgress,
} from "./conversationProjectionSync";
import {
  createFrameCoalescer,
  type FrameCoalescer,
} from "@/lib/motion";
import { emitSessionNotice } from "./sessionNoticeBus";
import { emitSessionSnapshot } from "./sessionSnapshotBus";
import {
  acquireSessionStreamLeadership,
  type SessionStreamLeadership,
} from "./streamLeader";

const RECONNECT_BASE_MS = 1_000;
const RECONNECT_MAX_MS = 15_000;
const RECONNECT_MAX_ATTEMPTS = 8;
/** 所有消费者释放后保留连接的宽限期，覆盖 StrictMode 与快速切 tab。 */
export const SESSION_CONNECTION_KEEP_WARM_MS = 5_000;
/**
 * 连接静默上限。服务端每 10 秒发一次心跳；连续 3 个心跳周期没有收到
 * 任何帧（包括心跳）时，认为这条连接已经失效（例如开发代理没有把上游
 * 断连传成 error/close），主动重开以重新拿到完整快照。
 */
export const SESSION_CONNECTION_IDLE_TIMEOUT_MS = 30_000;

/**
 * 假活对账：turn 仍 RUNNING、但超过这个时长没有业务帧（delta/snapshot）
 * 时，轮询服务端会话状态。终态帧丢失后心跳还会续命连接层 idle 计时，
 * 界面会一直转圈计时；服务端已终态就 resync 拉快照收尾。
 * heartbeat 不重置这个计时，只有 delta/snapshot 重置。
 */
export const SESSION_RUNNING_IDLE_POLL_MS = 60_000;
const RUNNING_WATCHDOG_TICK_MS = 15_000;

/**
 * 增量帧合并兜底：正常以 rAF 为界（一帧内多个 token 只提交一次 store），
 * 后台标签页 rAF 暂停时靠这个上限兜底，避免队列攒到超限被迫重取快照。
 */
const DELTA_FLUSH_FALLBACK_MS = 100;
/** 后台标签页会被节流；队列必须有界，超限直接重取快照。 */
// 待应用增量上限：超限携已应用水位重订阅（服务端补增量或快照收口），
// 与后端单连接待发双上限超限 resync 对齐，都不无限积压、不全量推倒。
const PENDING_DELTA_MAX = 240;

/** 收到广播后先等本地流追上；追不上才重取快照。 */
const REMOTE_RESYNC_SETTLE_MS = 200;
/** 其它标签页的广播最多 1 秒触发一次重取快照，避免互相追着重建连接。 */
const REMOTE_RESYNC_MIN_INTERVAL_MS = 1_000;

type ConnectionPhase = "opening" | "live" | "retrying" | "error";

type SessionConnectionEntry = {
  sessionId: string;
  tailRuns: number;
  detail: "summary" | "full";
  consumers: number;
  controller: AbortController | null;
  retryTimer: ReturnType<typeof setTimeout> | undefined;
  releaseTimer: ReturnType<typeof setTimeout> | undefined;
  idleTimer: ReturnType<typeof setTimeout> | undefined;
  attempt: number;
  generation: number;
  phase: ConnectionPhase;
  protocolMismatch: boolean;
  lastFrameAt: string | null;
  listeners: Array<() => void>;
  pendingDeltas: Array<{
    frame: ConversationFrame;
    delta: ConversationDelta;
  }>;
  deltaCoalescer: FrameCoalescer<void>;
  flushFallbackTimer: ReturnType<typeof setTimeout> | undefined;
  /** 同一会话跨标签页选主；null 表示还没建立。 */
  leadership: SessionStreamLeadership | null;
  /** follower 等不到快照时的探测次数。 */
  followerProbeAttempt: number;
  followerProbeTimer: ReturnType<typeof setTimeout> | undefined;
  /**
   * 本租约内是否已建立过投影基线（收到快照，或 follower 接到 leader 快照）。
   * 建立后重连可携 store 水位续传；未建立时 store 里的旧投影可能属于
   * 别的 tail/detail 窗口，必须先拿完整快照。
   */
  baselineEstablished: boolean;
  /** 下一次真实建连强制完整快照（显式刷新、窗口升级、纪元错位）。 */
  forceSnapshotNext: boolean;
  /** 最近一次业务帧（delta/snapshot）时刻；heartbeat 不更新。 */
  lastBusinessFrameAt: number;
  watchdogTimer: ReturnType<typeof setTimeout> | undefined;
  statusPollInFlight: boolean;
  lastStatusPollAt: number;
};

export type SessionConnectionHandle = {
  sessionId: string;
  /** 丢弃当前连接并重新取完整快照；由用户点“刷新”或子会话提交后触发。 */
  requestResync: () => void;
  release: () => void;
};

const entries = new Map<string, SessionConnectionEntry>();

type RemoteResyncEntry = {
  lastResyncAt: number;
  latest: ConversationProjectionProgress | null;
  timer: ReturnType<typeof setTimeout> | undefined;
};

const remoteResync = new Map<string, RemoteResyncEntry>();

function store() {
  return useConversationProjectionStore.getState();
}

/**
 * 其它标签页的水位比本地新时才值得重取快照。
 * 纪元相同比 seq；纪元不同时无法比较先后，交给服务端裁决。
 */
function localProjectionIsStale(
  progress: ConversationProjectionProgress
): boolean {
  const local = store().sessions[progress.sessionId];
  if (!local) {
    // 本标签页没有打开这个会话：没有需要收敛的展示状态。
    return false;
  }
  if (
    local.logEpoch &&
    progress.logEpoch &&
    local.logEpoch !== progress.logEpoch
  ) {
    return true;
  }
  return progress.seq > local.seq;
}

function handleRemoteProgress(progress: ConversationProjectionProgress): void {
  if (!localProjectionIsStale(progress)) {
    return;
  }
  if (!entries.has(progress.sessionId)) {
    // 本标签页已没有这条会话的连接：下次 acquire 本来就会拿新快照。
    return;
  }
  const entry: RemoteResyncEntry = remoteResync.get(progress.sessionId) ?? {
    lastResyncAt: 0,
    latest: null,
    timer: undefined,
  };
  remoteResync.set(progress.sessionId, entry);
  entry.latest = progress;
  if (entry.timer !== undefined) {
    return;
  }
  const sinceLastResync = Date.now() - entry.lastResyncAt;
  const delay =
    sinceLastResync < REMOTE_RESYNC_MIN_INTERVAL_MS
      ? REMOTE_RESYNC_MIN_INTERVAL_MS - sinceLastResync
      : REMOTE_RESYNC_SETTLE_MS;
  entry.timer = setTimeout(() => {
    entry.timer = undefined;
    const latest = entry.latest;
    entry.latest = null;
    if (latest && localProjectionIsStale(latest)) {
      entry.lastResyncAt = Date.now();
      // 其它标签页水位更新：携本地水位重订阅补增量即可；
      // 纪元已换时服务端会回落快照，不必本地先推倒。
      const local = entries.get(progress.sessionId);
      if (local) {
        restart(local);
      }
    }
  }, delay);
}

subscribeConversationProjectionProgress(handleRemoteProgress);

function setConnection(
  entry: SessionConnectionEntry,
  connection: "connecting" | "live" | "reconnecting" | "idle" | "error",
  error: string | null = null
): void {
  store().setConnection(entry.sessionId, connection, error);
}

function clearRetryTimer(entry: SessionConnectionEntry): void {
  if (entry.retryTimer !== undefined) {
    clearTimeout(entry.retryTimer);
    entry.retryTimer = undefined;
  }
}

function clearIdleTimer(entry: SessionConnectionEntry): void {
  if (entry.idleTimer !== undefined) {
    clearTimeout(entry.idleTimer);
    entry.idleTimer = undefined;
  }
}

function armIdleTimer(entry: SessionConnectionEntry): void {
  clearIdleTimer(entry);
  if (entry.consumers <= 0) {
    return;
  }
  entry.idleTimer = setTimeout(() => {
    entry.idleTimer = undefined;
    if (entries.get(entry.sessionId) !== entry || entry.consumers <= 0) {
      return;
    }
    // 心跳都收不到说明连接已经死了，但 fetch 可能仍挂在半开状态；
    // 携水位重开连接，服务端补发断线期间的增量或回落快照。
    restart(entry);
  }, SESSION_CONNECTION_IDLE_TIMEOUT_MS);
}

function clearWatchdogTimer(entry: SessionConnectionEntry): void {
  if (entry.watchdogTimer !== undefined) {
    clearTimeout(entry.watchdogTimer);
    entry.watchdogTimer = undefined;
  }
}

function armWatchdog(entry: SessionConnectionEntry): void {
  clearWatchdogTimer(entry);
  if (entry.consumers <= 0) {
    return;
  }
  entry.watchdogTimer = setTimeout(() => {
    entry.watchdogTimer = undefined;
    if (entries.get(entry.sessionId) !== entry || entry.consumers <= 0) {
      return;
    }
    const session = store().sessions[entry.sessionId];
    const running = session?.status === "RUNNING";
    const idleMs = Date.now() - entry.lastBusinessFrameAt;
    if (
      !running ||
      idleMs <= SESSION_RUNNING_IDLE_POLL_MS ||
      entry.statusPollInFlight ||
      Date.now() - entry.lastStatusPollAt < RUNNING_WATCHDOG_TICK_MS
    ) {
      armWatchdog(entry);
      return;
    }
    entry.statusPollInFlight = true;
    entry.lastStatusPollAt = Date.now();
    conversationHistoryApi
      .getSessionStatus(entry.sessionId)
      .then((status) => {
        entry.statusPollInFlight = false;
        if (entries.get(entry.sessionId) !== entry || entry.consumers <= 0) {
          return;
        }
        if (status?.status && status.status !== "RUNNING") {
          // 服务端已终态但终态帧丢了：终态可能根本没进增量日志，
          // 强制完整快照收尾，不再靠心跳把 RUNNING 假活下去。
          restart(entry, true);
          return;
        }
        armWatchdog(entry);
      })
      .catch(() => {
        entry.statusPollInFlight = false;
        if (entries.get(entry.sessionId) === entry) {
          armWatchdog(entry);
        }
      });
  }, RUNNING_WATCHDOG_TICK_MS);
}

function scheduleRetry(
  entry: SessionConnectionEntry,
  error?: Error
): void {
  if (entries.get(entry.sessionId) !== entry || entry.retryTimer !== undefined) {
    return;
  }
  if (entry.protocolMismatch) {
    return;
  }
  if (entry.attempt >= RECONNECT_MAX_ATTEMPTS) {
    entry.phase = "error";
    setConnection(
      entry,
      "error",
      error?.message ?? "会话轨迹连接中断，请点刷新重试"
    );
    return;
  }
  const delay = Math.min(
    RECONNECT_MAX_MS,
    RECONNECT_BASE_MS * 2 ** Math.min(entry.attempt, 4)
  );
  entry.attempt += 1;
  entry.phase = "retrying";
  setConnection(entry, "reconnecting", error?.message ?? null);
  entry.retryTimer = setTimeout(() => {
    entry.retryTimer = undefined;
    open(entry);
  }, delay);
}

function applyRestSnapshot(
  entry: SessionConnectionEntry,
  generation: number
): void {
  // SSE 快照一旦建立纪元，就以它为准；迟到的 REST 快照属于另一个
  // 投影实例，覆盖会把已经收到的实时行截回去。
  if (store().sessions[entry.sessionId]?.logEpoch) {
    return;
  }
  void conversationProjectionApi
    .getSnapshot(
      entry.sessionId,
      entry.tailRuns,
      entry.detail === "summary" ? "summary" : undefined
    )
    .then((snapshot) => {
      if (entry.generation !== generation) {
        return;
      }
      // 请求发出后 SSE 快照可能已经建立纪元：迟到的 REST 冷快照
      // 属于另一个投影实例，覆盖会把实时行截回去并混入另一套
      // orderKey 标尺。返回时必须复查，不能只在请求前查。
      if (store().sessions[entry.sessionId]?.logEpoch) {
        return;
      }
      const normalized = normalizeConversationSnapshot(snapshot);
      if (normalized) {
        store().applySnapshot(entry.sessionId, normalized);
      }
    })
    .catch(() => {
      // 首屏兜底失败不覆盖 SSE 的真实错误；SSE 自己会报连接状态。
    });
}

function clearPendingDeltas(entry: SessionConnectionEntry): void {
  entry.pendingDeltas = [];
  entry.deltaCoalescer.cancel();
  if (entry.flushFallbackTimer !== undefined) {
    clearTimeout(entry.flushFallbackTimer);
    entry.flushFallbackTimer = undefined;
  }
}

function flushPendingDeltas(entry: SessionConnectionEntry): void {
  if (entry.flushFallbackTimer !== undefined) {
    clearTimeout(entry.flushFallbackTimer);
    entry.flushFallbackTimer = undefined;
  }
  if (entries.get(entry.sessionId) !== entry) {
    return;
  }
  const items = entry.pendingDeltas;
  entry.pendingDeltas = [];
  if (items.length === 0) {
    return;
  }
  if (!store().applyDeltas(entry.sessionId, items)) {
    // 序号衔接却应用失败（行不存在、纪元错位）：补增量也补不回来，
    // 强制完整快照收敛，避免携水位反复重订阅同一批增量。
    restart(entry, true);
  }
}

const TERMINAL_DELTA_STATUSES: ReadonlySet<string> = new Set([
  "COMPLETED",
  "FAILED",
  "CANCELLED",
]);

/**
 * 终态增量不走帧合并：终答/失败/停止落账必须与运行态收口同一帧，
 * 不能被合并窗口多拖一帧（动效批次 A，问题 1/2）。即时反馈不合并，
 * 只有普通流式增量（appendText 等）按帧合并。
 */
function isTerminalDelta(delta: ConversationDelta): boolean {
  if (delta.op === "updateStatus") {
    return TERMINAL_DELTA_STATUSES.has(String(delta.status || ""));
  }
  if (delta.op === "upsertRow" && delta.row?.kind === "turnHeader") {
    return TERMINAL_DELTA_STATUSES.has(String(delta.row.status || ""));
  }
  return false;
}

/**
 * 增量先入队，按帧（rAF）合并成一次 store 提交：同一帧内多次增量
 * 只渲染一次，不引入额外延迟感；后台 rAF 暂停时 100ms 兜底 flush。
 *
 * <p>序号衔接必须在入队时就判定：只有 {@code fromSeq == 本地水位}
 * （旧帧退化为 {@code seq == 本地水位 + 1}）才应用。重复/迟到帧直接
 * 丢弃；断档不猜，携已应用水位重新订阅，由服务端补增量或回落快照；
 * 纪元错位说明本地行集合属于另一投影，强制完整快照。队列超限同样
 * 携水位重订阅，待应用增量会由服务端按水位补回。</p>
 */
function enqueueDelta(
  entry: SessionConnectionEntry,
  frame: ConversationFrame,
  delta: ConversationDelta
): void {
  const session = store().sessions[entry.sessionId];
  if (
    session?.logEpoch &&
    frame.logEpoch &&
    session.logEpoch !== frame.logEpoch
  ) {
    restart(entry, true);
    return;
  }
  const currentSeq = session?.seq;
  const lastSeq =
    entry.pendingDeltas.length > 0
      ? entry.pendingDeltas[entry.pendingDeltas.length - 1].frame.seq
      : currentSeq;
  if (lastSeq !== undefined) {
    const fromSeq =
      frame.fromSeq !== undefined && frame.toSeq === frame.seq
        ? frame.fromSeq
        : frame.seq - 1;
    if (frame.seq <= lastSeq) {
      // 已应用或已入队的重复帧（补发与实时交界、leader 转发重叠）：丢弃。
      return;
    }
    if (fromSeq !== lastSeq) {
      restart(entry);
      return;
    }
  }
  entry.pendingDeltas.push({ frame, delta });
  if (entry.pendingDeltas.length > PENDING_DELTA_MAX) {
    restart(entry);
    return;
  }
  if (isTerminalDelta(delta)) {
    entry.deltaCoalescer.cancel();
    flushPendingDeltas(entry);
    return;
  }
  entry.deltaCoalescer.schedule(undefined);
  if (entry.flushFallbackTimer === undefined) {
    entry.flushFallbackTimer = setTimeout(() => {
      entry.flushFallbackTimer = undefined;
      entry.deltaCoalescer.cancel();
      flushPendingDeltas(entry);
    }, DELTA_FLUSH_FALLBACK_MS);
  }
}

/**
 * 把一帧原始 SSE 数据落到会话投影。
 *
 * <p>leader 的真实连接和 follower 的 BroadcastChannel 转发共用这里，
 * 保证两种角色对快照、增量、通知的解释完全一致。</p>
 */
function applyFrame(
  entry: SessionConnectionEntry,
  generation: number,
  raw: unknown
): void {
  if (entry.generation !== generation) {
    return;
  }
  // 心跳也算“连接还活着”，先续期再看业务帧。
  armIdleTimer(entry);
  entry.lastFrameAt = new Date().toISOString();
  const frame = normalizeConversationFrame(raw);
  if (!frame) {
    return;
  }
  if (frame.frameType === "delta" || frame.frameType === "snapshot") {
    entry.lastBusinessFrameAt = Date.now();
  }
  if (
    frame.frameType !== "heartbeat" &&
    !isConversationProtocolCompatible(frame.protocolVersion)
  ) {
    entry.protocolMismatch = true;
    clearIdleTimer(entry);
    entry.phase = "error";
    setConnection(
      entry,
      "error",
      "页面协议版本不兼容，请刷新或升级客户端"
    );
    entry.controller?.abort();
    return;
  }
  if (frame.frameType === "hello") {
    // hello 的纪元与本地一致且水位不落后，说明服务端接受了水位续传
    // （或 follower 与 leader 同步）：连接已建立，退避计数清零。
    // 纪元不一致时快照随即到达，这里不提前宣布 live。
    const session = store().sessions[entry.sessionId];
    if (
      entry.baselineEstablished &&
      session?.logEpoch &&
      frame.logEpoch === session.logEpoch &&
      frame.seq >= session.seq
    ) {
      entry.attempt = 0;
      entry.followerProbeAttempt = 0;
      clearFollowerProbeTimer(entry);
      if (entry.phase !== "live") {
        entry.phase = "live";
        setConnection(entry, "live");
      }
    }
    return;
  }
  if (frame.frameType === "snapshot") {
    entry.attempt = 0;
    entry.baselineEstablished = true;
    entry.forceSnapshotNext = false;
    entry.followerProbeAttempt = 0;
    clearFollowerProbeTimer(entry);
    // follower 没有真实连接，快照到达才算真正 live。
    if (entry.phase !== "live") {
      entry.phase = "live";
      setConnection(entry, "live");
    }
    // 快照覆盖当前游标，队列里的旧增量不能再补应用。
    clearPendingDeltas(entry);
    store().applySnapshot(entry.sessionId, {
      ...frame.payload,
      sessionId: frame.payload.sessionId || frame.sessionId || entry.sessionId,
      logEpoch: frame.payload.logEpoch || frame.logEpoch,
      seq: frame.payload.seq || frame.seq,
    });
    // 快照是重连后的唯一收敛点：watcher 通知不会补发，通知监听方
    // 重新对齐目录监听并刷新当前可见目录。
    emitSessionSnapshot(entry.sessionId);
    return;
  }
  if (frame.frameType === "notice") {
    // 通知不占增量序号，也不改变本地 seq；它只触发副作用（如重读文件树）。
    emitSessionNotice(entry.sessionId, {
      kind: frame.payload.kind,
      payload: frame.payload,
    });
    return;
  }
  if (frame.frameType !== "delta") {
    return;
  }
  enqueueDelta(entry, frame, frame.payload);
}

function clearFollowerProbeTimer(entry: SessionConnectionEntry): void {
  if (entry.followerProbeTimer !== undefined) {
    clearTimeout(entry.followerProbeTimer);
    entry.followerProbeTimer = undefined;
  }
}

/**
 * follower 没有真实连接：等不到快照时主动向 leader 再要一次。
 * 连续失败不自己建连，否则又回到“两个标签页两条 SSE”。
 */
function armFollowerProbe(entry: SessionConnectionEntry, generation: number): void {
  clearFollowerProbeTimer(entry);
  if (entry.phase === "live") {
    return;
  }
  const delay = Math.min(8_000, 1_000 * 2 ** Math.min(entry.followerProbeAttempt, 3));
  entry.followerProbeTimer = setTimeout(() => {
    entry.followerProbeTimer = undefined;
    if (entries.get(entry.sessionId) !== entry || entry.phase === "live") {
      return;
    }
    entry.followerProbeAttempt += 1;
    entry.leadership?.requestSnapshot();
    armFollowerProbe(entry, generation);
  }, delay);
}

/**
 * 本次真实建连要声明的水位。基线未建立或被要求强制快照时不带水位；
 * 其余情况用 store 已连续应用的水位（待应用队列不算，服务端会补回）。
 * follower 接任 leader 时同样走这里，它的水位已由 leader 转发同步。
 */
/** bootstrap contextResume 水位下限（per-session），重连声明不低于它。 */
const contextResumeFloor = new Map<string, number>();

export function noteContextResume(
  sessionId: string,
  lastEventSeq: number | null | undefined
): void {
  if (!sessionId || !lastEventSeq || lastEventSeq <= 0) {
    return;
  }
  const prev = contextResumeFloor.get(sessionId) ?? 0;
  if (lastEventSeq > prev) {
    contextResumeFloor.set(sessionId, lastEventSeq);
  }
}

function resumeBaseFor(
  entry: SessionConnectionEntry
): ConversationResumeBase | null {
  if (!entry.baselineEstablished || entry.forceSnapshotNext) {
    return null;
  }
  const session = store().sessions[entry.sessionId];
  if (!session?.logEpoch) {
    return null;
  }
  return {
    logEpoch: session.logEpoch,
    seq: session.seq,
    // contextResume 只作声明下限，baseSeq 仍是已连续应用水位，不跳增量。
    eventSeq: Math.max(
      session.eventSeq ?? 0,
      contextResumeFloor.get(entry.sessionId) ?? 0
    ),
  };
}

function startDirectTransport(
  entry: SessionConnectionEntry,
  generation: number
): void {
  if (entry.generation !== generation) {
    return;
  }
  clearPendingDeltas(entry);
  clearIdleTimer(entry);
  entry.controller?.abort();
  entry.controller = new AbortController();
  // 强制快照标记只在快照真正到达时清除（见 applyFrame）：
  // 建连失败重试仍须走完整快照，不能退化成携水位续传。
  const resumeBase = resumeBaseFor(entry);
  querySSE(
    {
      method: "GET",
      body: null,
      signal: entry.controller.signal,
      retryOnError: false,
      handleOpen: () => {
        if (entry.generation !== generation) {
          return;
        }
        entry.phase = "live";
        setConnection(entry, "live");
        armIdleTimer(entry);
      },
      handleMessage: (raw) => {
        // leader 把原始帧原样转给 follower；follower 不重复广播。
        entry.leadership?.broadcastFrame(raw);
        applyFrame(entry, generation, raw);
      },
      handleError: (error) => {
        if (entry.generation !== generation) {
          return;
        }
        clearPendingDeltas(entry);
        clearIdleTimer(entry);
        scheduleRetry(entry, error);
      },
      handleClose: () => {
        if (entry.generation !== generation) {
          return;
        }
        clearPendingDeltas(entry);
        clearIdleTimer(entry);
        scheduleRetry(entry);
      },
      streamMeta: { kind: "rows", sessionId: entry.sessionId },
    },
    buildConversationRowsStreamUrl(
      entry.sessionId,
      entry.tailRuns,
      entry.detail === "summary" ? "summary" : undefined,
      resumeBase,
      chooseConversationDelivery()
    )
  );
}

function open(entry: SessionConnectionEntry): void {
  if (entries.get(entry.sessionId) !== entry) {
    return;
  }
  // 重开连接时待应用增量必须丢弃：水位只认已应用序号，
  // 队列里那几条会由服务端按水位补发（或被完整快照覆盖）。
  clearPendingDeltas(entry);
  clearIdleTimer(entry);
  clearFollowerProbeTimer(entry);
  const generation = ++entry.generation;
  entry.lastBusinessFrameAt = Date.now();
  armWatchdog(entry);
  entry.controller?.abort();
  entry.controller = null;
  entry.phase = "opening";
  setConnection(entry, entry.attempt > 0 ? "reconnecting" : "connecting");

  if (!entry.leadership) {
    entry.leadership = acquireSessionStreamLeadership({
      sessionId: entry.sessionId,
      getSnapshotFrame: () => buildStoreSnapshotFrame(entry.sessionId),
      onRoleChange: (role) => {
        if (entries.get(entry.sessionId) !== entry) {
          return;
        }
        if (role === "leader") {
          startDirectTransport(entry, entry.generation);
        } else {
          entry.leadership?.requestSnapshot();
          armFollowerProbe(entry, entry.generation);
        }
      },
      onFrame: (raw) => {
        if (entries.get(entry.sessionId) !== entry) {
          return;
        }
        applyFrame(entry, entry.generation, raw);
      },
    });
  }

  if (entry.leadership.role() === "leader") {
    startDirectTransport(entry, generation);
  } else if (entry.leadership.role() === "follower") {
    entry.leadership.requestSnapshot();
    armFollowerProbe(entry, generation);
  }
  applyRestSnapshot(entry, generation);
}

/**
 * leader 用本地投影拼一份最新快照给刚加入的 follower。
 * 直接复用行模型，不重新发明一套“跨标签页快照”结构。
 */
function buildStoreSnapshotFrame(sessionId: string): unknown | null {
  const session = store().sessions[sessionId];
  if (!session?.logEpoch) {
    return null;
  }
  // store 已增量维护排序，直接用（顺序与原 sort 一致）。
  // 行集合为空但纪元已建立时也要给快照：follower 需要这份水位基线，
  // 之后接任 leader 才能携水位续传，而不是等不到快照反复探测。
  const rows = session.sortedRows;
  return {
    protocolVersion: CONVERSATION_PROTOCOL_VERSION,
    frameType: "snapshot",
    topic: "conversation",
    sessionId,
    logEpoch: session.logEpoch,
    seq: session.seq,
    sentAt: new Date().toISOString(),
    payload: {
      sessionId,
      logEpoch: session.logEpoch,
      seq: session.seq,
      watermark: session.watermark,
      status: session.status,
      state: session.state,
      rows,
      hasOlder: session.hasOlder,
      oldestCursor: session.oldestCursor,
      latestRequestId: session.latestRequestId,
    },
  };
}

/**
 * 重开连接。默认携水位续传（服务端补增量或回落快照）；
 * {@code forceSnapshot} 用于显式刷新、窗口升级与纪元错位，
 * 这些场景补增量无法表达，必须整体替换。
 */
function restart(
  entry: SessionConnectionEntry,
  forceSnapshot = false
): void {
  if (entries.get(entry.sessionId) !== entry) {
    return;
  }
  if (forceSnapshot) {
    entry.forceSnapshotNext = true;
  }
  entry.attempt = 0;
  clearRetryTimer(entry);
  open(entry);
}

function teardown(entry: SessionConnectionEntry): void {
  if (entries.get(entry.sessionId) !== entry) {
    return;
  }
  entries.delete(entry.sessionId);
  entry.generation += 1;
  entry.controller?.abort();
  entry.controller = null;
  entry.leadership?.release();
  entry.leadership = null;
  clearRetryTimer(entry);
  clearIdleTimer(entry);
  clearWatchdogTimer(entry);
  clearFollowerProbeTimer(entry);
  clearPendingDeltas(entry);
  if (entry.releaseTimer !== undefined) {
    clearTimeout(entry.releaseTimer);
    entry.releaseTimer = undefined;
  }
  for (const unsubscribe of entry.listeners) {
    unsubscribe();
  }
  entry.listeners = [];
  setConnection(entry, "idle");
  // 连接租约是 activeConsumers 的唯一来源：租约期间（含 keep-warm）
  // 该会话不会被 LRU 淘汰，避免连接还活着但 store 已被清掉。
  store().setSessionActive(entry.sessionId, false);
}

function scheduleTeardown(entry: SessionConnectionEntry): void {
  if (entry.releaseTimer !== undefined) {
    return;
  }
  if (entry.phase !== "live" && entry.phase !== "opening") {
    teardown(entry);
    return;
  }
  entry.releaseTimer = setTimeout(() => {
    entry.releaseTimer = undefined;
    teardown(entry);
  }, SESSION_CONNECTION_KEEP_WARM_MS);
}

/**
 * 获取一个会话连接租约。调用方必须在卸载时 release；重复 acquire 共享
 * 同一条 SSE。`tailRuns` 取所有消费者中的最大值，增大时重启连接以拿到
 * 更长快照。
 */
export function acquireSessionConnection(
  sessionId: string,
  tailRuns = 8,
  detail: "summary" | "full" = "full"
): SessionConnectionHandle {
  if (!sessionId) {
    return {
      sessionId,
      requestResync: () => undefined,
      release: () => undefined,
    };
  }

  let entry = entries.get(sessionId);
  if (!entry) {
    const created: SessionConnectionEntry = {
      sessionId,
      tailRuns,
      detail,
      consumers: 0,
      controller: null,
      retryTimer: undefined,
      releaseTimer: undefined,
      idleTimer: undefined,
      attempt: 0,
      generation: 0,
      phase: "opening",
      protocolMismatch: false,
      lastFrameAt: null,
      listeners: [],
      pendingDeltas: [],
      // 占位后立刻绑定真实 entry：coalescer 回调需要 entry 本身。
      deltaCoalescer: createFrameCoalescer<void>(() => undefined),
      flushFallbackTimer: undefined,
      leadership: null,
      baselineEstablished: false,
      forceSnapshotNext: false,
      followerProbeAttempt: 0,
      followerProbeTimer: undefined,
      lastBusinessFrameAt: Date.now(),
      watchdogTimer: undefined,
      statusPollInFlight: false,
      lastStatusPollAt: 0,
    };
    created.deltaCoalescer = createFrameCoalescer<void>(() =>
      flushPendingDeltas(created)
    );
    entries.set(sessionId, created);
    store().setSessionActive(sessionId, true);
    if (typeof window !== "undefined") {
      created.listeners.push(
        subscribeSessionRunSubmitted((detail) => {
          if (detail.sessionId === sessionId) {
            // 新 run 的首行可能早于订阅恢复，完整快照保证不漏开头。
            restart(created, true);
          }
        })
      );
      created.listeners.push(
        subscribeSessionRunWake((detail) => {
          if (detail.sessionId === sessionId) {
            restart(created, true);
          }
        })
      );
    }
    open(created);
    entry = created;
  } else {
    if (entry.releaseTimer !== undefined) {
      clearTimeout(entry.releaseTimer);
      entry.releaseTimer = undefined;
    }
    if (tailRuns > entry.tailRuns) {
      entry.tailRuns = tailRuns;
      // 窗口变大要更早的历史，补增量给不了：强制完整快照。
      restart(entry, true);
    } else if (detail === "full" && entry.detail === "summary") {
      // 某个消费者需要完整轨迹（例如运行中的子会话面板）时升级，
      // 重新取一份 full 快照；反向降级不触发，避免来回抖动。
      entry.detail = "full";
      restart(entry, true);
    } else if (entry.phase === "error") {
      restart(entry);
    }
  }

  entry.consumers += 1;
  armWatchdog(entry);
  if (entry.phase === "live") {
    armIdleTimer(entry);
  }
  let released = false;
  const current = entry;
  return {
    sessionId,
    requestResync: () => {
      if (!released) {
        // 显式刷新语义是重新取完整快照，不走增量续传。
        restart(current, true);
      }
    },
    release: () => {
      if (released) {
        return;
      }
      released = true;
      current.consumers = Math.max(0, current.consumers - 1);
      if (current.consumers === 0) {
        clearIdleTimer(current);
        clearWatchdogTimer(current);
        scheduleTeardown(current);
      }
    },
  };
}

/**
 * 请求重新取完整快照。调用方多在命令（停止/批准/提交）后用它收敛
 * 可能不经增量表达的状态，因此强制快照、不走增量续传。
 * 没有活跃连接时是空操作：下一个消费者 acquire 时本来就会拿到新快照。
 */
export function resyncSessionConnection(sessionId: string): void {
  const entry = entries.get(sessionId);
  if (entry) {
    restart(entry, true);
  }
}

/** 仅供测试：清空所有连接与定时器。 */
export function resetSessionConnectionsForTest(): void {
  for (const entry of [...entries.values()]) {
    teardown(entry);
  }
  for (const entry of remoteResync.values()) {
    if (entry.timer !== undefined) {
      clearTimeout(entry.timer);
    }
  }
  remoteResync.clear();
}

/**
 * 只读连接诊断，供开发态/管理员面板使用；不暴露消息正文。
 */
export function getSessionConnectionDiagnostics(): Array<{
  sessionId: string;
  consumers: number;
  phase: ConnectionPhase;
  attempt: number;
  tailRuns: number;
  detail: "summary" | "full";
  lastFrameAt: string | null;
  protocolMismatch: boolean;
  role: "pending" | "leader" | "follower";
}> {
  return [...entries.values()].map((entry) => ({
    sessionId: entry.sessionId,
    consumers: entry.consumers,
    phase: entry.phase,
    attempt: entry.attempt,
    tailRuns: entry.tailRuns,
    detail: entry.detail,
    lastFrameAt: entry.lastFrameAt,
    protocolMismatch: entry.protocolMismatch,
    role: entry.leadership?.role() ?? "leader",
  }));
}
