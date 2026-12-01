import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { conversationHistoryApi } from "@/services/agentConversation";
import type {
  ConversationHistoryPage,
  ConversationReplayFrame,
  ConversationRunReplay,
  ConversationRunSummary,
} from "@/services/agentConversation";
import type { AgentTimelineItem } from "@/types/timeline";
import { isRunTimelineTerminal } from "@/utils/timeline/timelineStore";
import { mergeTimelineItems } from "@/utils/timeline/mergeTimelineItems";
import { SESSION_HISTORY_PAGE_SIZE } from "@/utils/sessionPaging";
import { API_CODE_RUN_PENDING } from "@/utils/request";
import { useRunTimeline } from "./useRunTimeline";
import {
  readSessionTimelineCache,
  writeSessionTimelineCache,
} from "./sessionTimelineCache";

export type SessionRunTimelineSource = {
  items: AgentTimelineItem[];
  /** 仅旧 run 没有 canonical timelineItems 时使用的只读兼容帧。 */
  replayFrames?: ConversationReplayFrame[];
  status: string;
  loaded: boolean;
};

export type SessionTimelineState = {
  ready: boolean;
  loading: boolean;
  error: string;
  history: ConversationHistoryPage | null;
  runs: Record<string, SessionRunTimelineSource>;
  activeRequestId: string;
  source: "idle" | "history" | "live";
  reconnectAttempts: number;
  reconnectExhausted: boolean;
};

export type SessionTimelineController = SessionTimelineState & {
  reload: (pendingRequestId?: string | null) => void;
  loadRun: (requestId: string, options?: { force?: boolean }) => Promise<void>;
  loadMore?: () => Promise<void>;
  loadingMore?: boolean;
  observeRun: (requestId: string) => void;
};

export type SessionTimelineOptions = {
  /**
   * 是否加载整页历史 run。
   *
   * 主对话只渲染当前 run，传 false 可避免重复拉取整页回放；
   * 会话预览需要整页轮次，保持默认 true。
   */
  loadHistory?: boolean;
  /**
   * 本端控制流里的当前 run 状态。
   *
   * 主对话的乐观 chat 会先有 requestId，服务端 run 行可能还没创建；
   * 此时不能抢跑 replay，等终态再补。
   */
  liveRunStatus?: string;
  /** 当前 run 是否由本端控制流发起（乐观 chat 的 replayLoaded=true）。 */
  liveRunOwned?: boolean;
};

const IDLE_STATE: SessionTimelineState = {
  ready: false,
  loading: false,
  error: "",
  history: null,
  runs: {},
  activeRequestId: "",
  source: "idle",
  reconnectAttempts: 0,
  reconnectExhausted: false,
};

const CACHE_WRITE_INTERVAL_MS = 400;
/** 历史回放是后台增量加载，限制并发避免一次打开会话打爆后端。 */
const REPLAY_CONCURRENCY = 3;
/** replay 抢跑时服务端 run 行可能尚未落库，按短退避重试，不弹全局错误。 */
const REPLAY_PENDING_RETRY_DELAYS_MS = [400, 1200, 2400];

function errorCode(error: unknown): string {
  return String((error as { code?: unknown } | null)?.code || "");
}

export function isRunPendingError(error: unknown): boolean {
  return errorCode(error) === API_CODE_RUN_PENDING;
}

export function shouldDeferLiveRunReplay(
  owned: boolean,
  status: string
): boolean {
  return owned && Boolean(status) && !isRunTimelineTerminal(status);
}

export type TerminalReplayPlan = "skip" | "defer" | "force";

/**
 * 终态补回放的调度规则。
 * <p>同一次终态只补一次；该 run 还在加载时必须延后，否则会被 loading 守卫挡掉；
 * 其余情况立即强制补一次完整回放。</p>
 */
export function planTerminalReplay(
  lastHandledKey: string,
  nextKey: string,
  loading: boolean
): TerminalReplayPlan {
  if (lastHandledKey === nextKey) {
    return "skip";
  }
  return loading ? "defer" : "force";
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => {
    setTimeout(resolve, ms);
  });
}

/** 以固定并发跑完一组异步任务；单个任务抛错由调用方自行处理。 */
export async function runWithConcurrency<T>(
  items: T[],
  limit: number,
  task: (item: T) => Promise<void>
): Promise<void> {
  const size = Math.min(Math.max(1, limit), items.length);
  let cursor = 0;
  const worker = async () => {
    while (cursor < items.length) {
      const item = items[cursor];
      cursor += 1;
      await task(item);
    }
  };
  await Promise.all(Array.from({ length: size }, worker));
}

/**
 * 选出真正需要拉取历史回放的 run。
 * <p>`hasReplay=false`、已经加载过、正在加载或已经尝试过的 run 都不能再发请求。</p>
 */
export function selectReplayRequestIds(
  runs: ConversationRunSummary[],
  attempted: Set<string>,
  loading: Set<string>,
  isLoaded: (requestId: string) => boolean
): string[] {
  const ids: string[] = [];
  for (const run of runs || []) {
    const requestId = String(run?.requestId || "").trim();
    if (
      requestId
      && run.hasReplay !== false
      && !attempted.has(requestId)
      && !loading.has(requestId)
      && !isLoaded(requestId)
    ) {
      ids.push(requestId);
    }
  }
  return ids;
}

function initialState(sessionId: string): SessionTimelineState {
  const cached = readSessionTimelineCache(sessionId);
  return cached
    ? {
        ...cached,
        loading: true,
      }
    : IDLE_STATE;
}

function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

function toRunTimelineSource(
  replay: ConversationRunReplay
): SessionRunTimelineSource {
  return {
    items: replay.timelineItems || [],
    replayFrames: replay.timelineItems?.length
      ? undefined
      : replay.replayFrames || [],
    status: replay.status || "",
    loaded: true,
  };
}

function pickRunStatus(
  historyStatus: string | undefined,
  liveStatus: string | undefined
): string {
  if (isRunTimelineTerminal(liveStatus)) {
    return liveStatus || "";
  }
  if (isRunTimelineTerminal(historyStatus)) {
    return historyStatus || "";
  }
  return liveStatus || historyStatus || "";
}

/**
 * 同一 run 的多个数据源合并规则：历史优先建立底稿，实时项随后追加/升级。
 * 状态取“更终态”的一方，避免历史响应晚到把 SUCCESS 改回 RUNNING。
 */
export function mergeRunTimelineSource(
  history: SessionRunTimelineSource | undefined,
  live: SessionRunTimelineSource | undefined
): SessionRunTimelineSource | undefined {
  if (!history && !live) {
    return undefined;
  }
  const items = mergeTimelineItems(history?.items, live?.items);
  const replayFrames = items.length
    ? undefined
    : live?.replayFrames || history?.replayFrames;
  return {
    items,
    replayFrames,
    status: pickRunStatus(history?.status, live?.status),
    loaded: Boolean(history?.loaded || live?.loaded || items.length),
  };
}

/** 把后一页历史按 requestId 追加到已有页面，保留已有页的对象引用。 */
export function mergeSessionHistoryPages(
  existing: ConversationHistoryPage,
  page: ConversationHistoryPage
): ConversationHistoryPage {
  const seen = new Set<string>();
  const runs: ConversationRunSummary[] = [];
  for (const run of [...(existing.runs || []), ...(page.runs || [])]) {
    if (!run?.requestId || seen.has(run.requestId)) {
      continue;
    }
    seen.add(run.requestId);
    runs.push(run);
  }
  return {
    ...existing,
    ...page,
    runs,
    nextCursor: page.nextCursor ?? null,
    hasMore: page.hasMore ?? Boolean(page.nextCursor),
  };
}

/**
 * 会话级 canonical timeline 入口。
 *
 * 主 Agent 与子 Agent 都按同一个规则消费：
 * - 当前 run：run timeline stream；
 * - 历史 run：按需读取同一份 canonical timelineItems；
 * - 只有旧 run 没有 canonical items 时，才保留 replayFrames 只读兼容。
 */
export function useSessionTimeline(
  sessionId: string,
  enabled = true,
  requestIdOverride = "",
  options: SessionTimelineOptions = {}
): SessionTimelineController {
  const loadHistory = options.loadHistory !== false;
  const [state, setState] = useState<SessionTimelineState>(() =>
    initialState(sessionId)
  );
  const [reloadSeq, setReloadSeq] = useState(0);
  const [loadingMore, setLoadingMore] = useState(false);
  const [activeRequestId, setActiveRequestId] = useState(
    () => requestIdOverride || readSessionTimelineCache(sessionId)?.activeRequestId || ""
  );
  const activeRequestIdRef = useRef(activeRequestId);
  const attemptedRunsRef = useRef(new Set<string>());
  const loadingRunsRef = useRef(new Set<string>());
  const loadingMoreRef = useRef(false);
  const refreshedTerminalRef = useRef("");
  const terminalReplayRef = useRef("");
  const pendingForceReplayRef = useRef(new Set<string>());
  const sessionIdRef = useRef(sessionId);
  const latestStateRef = useRef(state);
  const cacheSessionIdRef = useRef(sessionId);
  const cacheEnabledRef = useRef(enabled);
  const cacheFlushTimerRef = useRef<number | undefined>(undefined);

  const flushTimelineCache = useCallback(() => {
    if (cacheFlushTimerRef.current !== undefined) {
      window.clearTimeout(cacheFlushTimerRef.current);
      cacheFlushTimerRef.current = undefined;
    }
    if (!cacheEnabledRef.current) {
      return;
    }
    writeSessionTimelineCache(cacheSessionIdRef.current, latestStateRef.current);
  }, []);

  sessionIdRef.current = sessionId;
  activeRequestIdRef.current = requestIdOverride || activeRequestId;
  const liveRequestId = activeRequestIdRef.current;
  const live = useRunTimeline(
    liveRequestId,
    enabled && Boolean(liveRequestId),
    reloadSeq
  );

  useEffect(() => {
    if (requestIdOverride) {
      setActiveRequestId(requestIdOverride);
    }
  }, [requestIdOverride]);

  const loadRun = useCallback(async (
    requestId: string,
    loadOptions: { force?: boolean } = {}
  ) => {
    const id = String(requestId || "").trim();
    if (!enabled
        || !sessionId
        || !id
        || loadingRunsRef.current.has(id)
        || (!loadOptions.force && attemptedRunsRef.current.has(id))) {
      return;
    }
    loadingRunsRef.current.add(id);
    setState((prev) => ({ ...prev, loading: true, error: "" }));
    try {
      for (let attempt = 0; ; attempt += 1) {
        try {
          const replay = await conversationHistoryApi.getRunReplay(id);
          if (sessionIdRef.current !== sessionId) {
            return;
          }
          attemptedRunsRef.current.add(id);
          setState((prev) => ({
            ...prev,
            loading: false,
            runs: {
              ...prev.runs,
              [id]: mergeRunTimelineSource(
                toRunTimelineSource(replay),
                prev.runs[id]
              )!,
            },
          }));
          return;
        } catch (error) {
          if (sessionIdRef.current !== sessionId) {
            return;
          }
          if (
            isRunPendingError(error)
            && attempt < REPLAY_PENDING_RETRY_DELAYS_MS.length
          ) {
            await sleep(REPLAY_PENDING_RETRY_DELAYS_MS[attempt]);
            if (sessionIdRef.current !== sessionId) {
              return;
            }
            continue;
          }
          throw error;
        }
      }
    } catch (error) {
      if (sessionIdRef.current !== sessionId) {
        return;
      }
      setState((prev) => ({
        ...prev,
        loading: false,
        error: errorMessage(error),
      }));
    } finally {
      loadingRunsRef.current.delete(id);
      // 终态到达时如果同一条 run 还在加载，先记一个待补标记，
      // 等这次半截回放结束后立刻强制补一次，避免终态刷新被挡掉。
      if (pendingForceReplayRef.current.delete(id)) {
        void loadRun(id, { force: true });
      }
    }
  }, [enabled, sessionId]);

  const loadPageRuns = useCallback(async (
    runs: ConversationRunSummary[],
    sessionAtRequest: string
  ) => {
    const requestIds = selectReplayRequestIds(
      runs,
      attemptedRunsRef.current,
      loadingRunsRef.current,
      (requestId) => Boolean(latestStateRef.current.runs[requestId]?.loaded)
    );
    if (!requestIds.length) {
      return {} as Record<string, SessionRunTimelineSource>;
    }
    const loaded: Record<string, SessionRunTimelineSource> = {};
    await runWithConcurrency(requestIds, REPLAY_CONCURRENCY, async (requestId) => {
      if (sessionIdRef.current !== sessionAtRequest) {
        return;
      }
      loadingRunsRef.current.add(requestId);
      try {
        const replay = await conversationHistoryApi.getRunReplay(requestId);
        attemptedRunsRef.current.add(requestId);
        if (sessionIdRef.current !== sessionAtRequest) {
          return;
        }
        loaded[requestId] = toRunTimelineSource(replay);
      } catch (error) {
        // 单个 run 回放失败时保留 summary 壳，用户仍可从 ReplayDisclosure 重试。
        console.warn(`加载会话轨迹回放失败 (requestId=${requestId})`, error);
      } finally {
        loadingRunsRef.current.delete(requestId);
        // 页面级批量回放同样会与终态刷新撞车：这次拿到的是半截轨迹时，
        // 必须在结束后补一次强制回放，否则终态快照会被固定下来。
        if (pendingForceReplayRef.current.delete(requestId)) {
          void loadRun(requestId, { force: true });
        }
      }
    });
    return loaded;
  }, [loadRun]);

  const fetchHistory = useCallback(async () => {
    if (!enabled || !sessionId) {
      return null;
    }
    const page = await conversationHistoryApi.getSessionDetail(sessionId, {
      limit: SESSION_HISTORY_PAGE_SIZE,
    });
    if (sessionIdRef.current !== sessionId) {
      return null;
    }
    if (!activeRequestIdRef.current) {
      const latest = String(page.latestRequestId || page.runs.at(-1)?.requestId || "");
      if (latest) {
        setActiveRequestId(latest);
      }
    }
    // 先用 session summary 和 run summary 渲染页面，回放放后台增量补。
    setState((prev) => {
      return {
        ...prev,
        ready: true,
        history: page,
        loading: false,
        error: "",
        source: prev.source === "live" ? "live" : "history",
      };
    });
    void loadPageRuns(page.runs || [], sessionId).then((loaded) => {
      if (sessionIdRef.current !== sessionId) {
        return;
      }
      if (!Object.keys(loaded).length) {
        return;
      }
      setState((prev) => {
        const runs = { ...prev.runs };
        for (const [requestId, source] of Object.entries(loaded)) {
          runs[requestId] = mergeRunTimelineSource(source, runs[requestId])!;
        }
        return { ...prev, runs };
      });
    });
    return page;
  }, [enabled, loadPageRuns, sessionId]);

  useEffect(() => {
    if (!enabled || !sessionId) {
      setState(IDLE_STATE);
      attemptedRunsRef.current.clear();
      loadingRunsRef.current.clear();
      setActiveRequestId("");
      return;
    }
    attemptedRunsRef.current.clear();
    loadingRunsRef.current.clear();
    refreshedTerminalRef.current = "";
    terminalReplayRef.current = "";
    const cached = readSessionTimelineCache(sessionId);
    if (cached) {
      setActiveRequestId(cached.activeRequestId || "");
      setState({
        ...cached,
        loading: true,
      });
    } else {
      setActiveRequestId("");
      setState({
        ...IDLE_STATE,
        activeRequestId: "",
        loading: true,
      });
    }
  }, [enabled, sessionId]);

  useEffect(() => {
    latestStateRef.current = state;
    cacheSessionIdRef.current = sessionId;
    cacheEnabledRef.current = enabled;
    if (!enabled || !sessionId || !state.ready) {
      return;
    }
    if (cacheFlushTimerRef.current !== undefined) {
      return;
    }
    cacheFlushTimerRef.current = window.setTimeout(() => {
      cacheFlushTimerRef.current = undefined;
      flushTimelineCache();
    }, CACHE_WRITE_INTERVAL_MS);
  }, [enabled, sessionId, state, flushTimelineCache]);

  // 切 session / 关闭订阅 / 卸载前，把最后一次状态同步写入缓存。
  useEffect(() => {
    return () => {
      flushTimelineCache();
    };
  }, [enabled, sessionId, flushTimelineCache]);

  useEffect(() => {
    if (!enabled || !sessionId || !loadHistory) {
      return;
    }
    setState((prev) => ({ ...prev, loading: true, error: "" }));
    void fetchHistory().catch((error: unknown) => {
      if (sessionIdRef.current !== sessionId) {
        return;
      }
      setState((prev) => ({
        ...prev,
        ready: true,
        loading: false,
        error: errorMessage(error),
      }));
    });
  }, [enabled, sessionId, reloadSeq, fetchHistory, loadHistory]);

  useEffect(() => {
    if (!enabled || !liveRequestId) {
      return;
    }
    if (live.items.length === 0 && !live.status && !live.error) {
      return;
    }
    setState((prev) => {
      const previous = prev.runs[liveRequestId];
      const merged = mergeRunTimelineSource(previous, {
        items: live.items,
        status: live.status || previous?.status || "",
        loaded: Boolean(previous?.loaded || live.items.length || live.status),
      });
      return {
        ...prev,
        ready: true,
        loading: live.loading,
        error: live.error,
        source: live.items.length || live.status ? "live" : prev.source,
        reconnectAttempts: live.reconnectAttempts,
        reconnectExhausted: live.reconnectExhausted,
        runs: {
          ...prev.runs,
          [liveRequestId]: merged!,
        },
      };
    });
  }, [
    enabled,
    liveRequestId,
    live.items,
    live.status,
    live.loading,
    live.error,
    live.reconnectAttempts,
    live.reconnectExhausted,
  ]);

  useEffect(() => {
    if (!loadHistory || !enabled || !liveRequestId || !isRunTimelineTerminal(live.status)) {
      return;
    }
    if (refreshedTerminalRef.current === `${liveRequestId}:${live.status}`) {
      return;
    }
    refreshedTerminalRef.current = `${liveRequestId}:${live.status}`;
    flushTimelineCache();
    void fetchHistory().catch(() => undefined).finally(flushTimelineCache);
  }, [
    enabled,
    liveRequestId,
    live.status,
    loadHistory,
    fetchHistory,
    flushTimelineCache,
  ]);

  const liveRunStatus = String(options.liveRunStatus || "");
  const deferLiveRunReplay = shouldDeferLiveRunReplay(
    options.liveRunOwned === true,
    liveRunStatus
  );

  // 主对话只关心当前 run：跳过整页历史，直接补一次该 run 的账本回放。
  // 本端刚发起的 RUNNING run 不能抢跑：服务端 run 行可能还没创建。
  useEffect(() => {
    if (!enabled || !sessionId || loadHistory) {
      return;
    }
    if (!liveRequestId) {
      setState((prev) => ({ ...prev, ready: true, loading: false }));
      return;
    }
    if (deferLiveRunReplay) {
      setState((prev) => ({ ...prev, ready: true, loading: false }));
      return;
    }
    if (isRunTimelineTerminal(liveRunStatus)) {
      const key = `${liveRequestId}:${liveRunStatus}`;
      const plan = planTerminalReplay(
        terminalReplayRef.current,
        key,
        loadingRunsRef.current.has(liveRequestId)
      );
      if (plan === "skip") {
        return;
      }
      terminalReplayRef.current = key;
      if (plan === "defer") {
        pendingForceReplayRef.current.add(liveRequestId);
        return;
      }
      void loadRun(liveRequestId, { force: true });
      return;
    }
    void loadRun(liveRequestId);
  }, [
    deferLiveRunReplay,
    enabled,
    liveRequestId,
    liveRunStatus,
    loadHistory,
    loadRun,
    sessionId,
  ]);

  // 会话预览 / Agent 预览可能在 run 还在跑时先拿到半条轨迹；
  // 进入终态后强制补一次完整 replay，避免第一次响应成为永久快照。
  useEffect(() => {
    if (!loadHistory || !enabled || !liveRequestId) {
      return;
    }
    if (!isRunTimelineTerminal(live.status)) {
      return;
    }
    const key = `${liveRequestId}:${live.status}`;
    const plan = planTerminalReplay(
      terminalReplayRef.current,
      key,
      loadingRunsRef.current.has(liveRequestId)
    );
    if (plan === "skip") {
      return;
    }
    terminalReplayRef.current = key;
    if (plan === "defer") {
      pendingForceReplayRef.current.add(liveRequestId);
      return;
    }
    void loadRun(liveRequestId, { force: true });
  }, [
    enabled,
    live.status,
    liveRequestId,
    loadHistory,
    loadRun,
  ]);

  const loadMore = useCallback(async () => {
    const current = latestStateRef.current;
    const cursor = current.history?.nextCursor;
    if (
      !enabled
      || !sessionId
      || !cursor
      || loadingMoreRef.current
    ) {
      return;
    }
    loadingMoreRef.current = true;
    setLoadingMore(true);
    try {
      const page = await conversationHistoryApi.getSessionDetail(sessionId, {
        limit: SESSION_HISTORY_PAGE_SIZE,
        after: cursor,
      });
      if (sessionIdRef.current !== sessionId) {
        return;
      }
      setState((prev) => ({
        ...prev,
        ready: true,
        error: "",
        history: prev.history
          ? mergeSessionHistoryPages(prev.history, page)
          : page,
      }));
      void loadPageRuns(page.runs || [], sessionId).then((loaded) => {
        if (sessionIdRef.current !== sessionId || !Object.keys(loaded).length) {
          return;
        }
        setState((prev) => {
          const runs = { ...prev.runs };
          for (const [requestId, source] of Object.entries(loaded)) {
            runs[requestId] = mergeRunTimelineSource(source, runs[requestId])!;
          }
          return { ...prev, runs };
        });
      });
    } catch (error) {
      if (sessionIdRef.current !== sessionId) {
        return;
      }
      setState((prev) => ({
        ...prev,
        error: errorMessage(error),
      }));
    } finally {
      loadingMoreRef.current = false;
      setLoadingMore(false);
    }
  }, [enabled, loadPageRuns, sessionId]);

  const reload = useCallback((pendingRequestId?: string | null) => {
    const nextRequestId = String(pendingRequestId || "").trim();
    flushTimelineCache();
    if (nextRequestId) {
      setActiveRequestId(nextRequestId);
    }
    setReloadSeq((value) => value + 1);
  }, [flushTimelineCache]);

  const observeRun = useCallback((requestId: string) => {
    const id = String(requestId || "").trim();
    if (id) {
      setActiveRequestId(id);
    }
  }, []);

  return useMemo(() => ({
    ...state,
    activeRequestId: liveRequestId,
    reconnectAttempts: live.reconnectAttempts || state.reconnectAttempts,
    reconnectExhausted: live.reconnectExhausted || state.reconnectExhausted,
    loadingMore,
    reload,
    loadRun,
    loadMore,
    observeRun,
  }), [
    state,
    liveRequestId,
    live.reconnectAttempts,
    live.reconnectExhausted,
    loadingMore,
    reload,
    loadRun,
    loadMore,
    observeRun,
  ]);
}

export default useSessionTimeline;
