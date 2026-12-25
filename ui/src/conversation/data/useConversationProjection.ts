import { useCallback, useEffect, useMemo, useRef, useState } from "react";

import { conversationProjectionApi } from "@/services/conversationProjection";
import { featuredConversationApi } from "@/services/featuredConversation";
import { reconcileAgentCommands } from "@/services/agentRun";
import { pendingCommandRegistry } from "./pendingCommandRegistry";

import { normalizeConversationSnapshot } from "../protocol/snapshot";
import {
  type ConversationRow,
  type ConversationSessionState,
  isTerminalRowStatus,
} from "../protocol/rows";
import {
  type SessionProjectionState,
  useConversationProjectionStore,
} from "./conversationProjectionStore";
import { buildOptimisticRows } from "./optimisticCommands";
import {
  buildTurnRenderUnits,
  type CachedTurnRenderUnit,
  type TurnRenderUnit,
} from "../render/buildTurnRenderUnits";
import {
  acquireSessionConnection,
  resyncSessionConnection,
} from "./sessionConnection";

export type ConversationProjectionView = {
  sessionId: string;
  rows: ConversationRow[];
  turns: TurnRenderUnit[];
  state: SessionProjectionState | undefined;
  /** 服务端归约的会话级状态；旧服务端没有该字段时为 null。 */
  sessionState: ConversationSessionState | null;
  ready: boolean;
  hasRows: boolean;
  /** 是否存在仍在运行的行；用来驱动“已工作 X”和工具卡扫光。 */
  streaming: boolean;
  connection: SessionProjectionState["connection"];
  error: string | null;
  hasOlder: boolean;
  loadingOlder: boolean;
  reload: () => void;
  loadOlder: () => void;
  loadingTurnIds: ReadonlySet<string>;
  /** 展开某一轮时补齐完整执行轨迹；按 rowId 合并，不替换快照。 */
  loadTurnRows: (turnId: string) => Promise<void>;
};

const EMPTY_ROWS: ConversationRow[] = [];

/**
 * 订阅一个会话的展示行。
 *
 * <p>连接由 {@link acquireSessionConnection} 按 session 共享：同一会话
 * 被多个入口同时订阅时只有一条 rows SSE；断线重连、快照兜底和 keep-warm
 * 都在连接层处理。本 hook 只读 store，不再各自建连。</p>
 */
export function useConversationProjection(
  sessionId: string,
  enabled = true,
  tailRuns = 8,
  detail: "summary" | "full" = "full"
): ConversationProjectionView {
  const state = useConversationProjectionStore(
    useCallback(
      (store) => (sessionId ? store.sessions[sessionId] : undefined),
      [sessionId]
    )
  );
  const [loadingOlder, setLoadingOlder] = useState(false);
  const loadingOlderRef = useRef(false);
  const [loadingTurnIds, setLoadingTurnIds] = useState<ReadonlySet<string>>(
    () => new Set()
  );
  const loadingTurnIdsRef = useRef<Set<string>>(new Set());
  const optimistic = useConversationProjectionStore(
    useCallback((store) => store.optimistic, [])
  );
  /**
   * 轮次级身份缓存：流式期间未变化的轮次返回同一个 unit 对象，
   * 已完成轮次不会因为别的轮次追加正文而重渲染。
   *
   * 切换会话必须清空：不同 session 的 turnId 可能复用，旧对象不能串场。
   */
  const turnCacheRef = useRef(new Map<string, CachedTurnRenderUnit>());

  useEffect(() => {
    turnCacheRef.current.clear();
    // 会话切换时旧请求仍在飞；只重置本 hook 的加载态，不能取消已经发出的合并。
    loadingOlderRef.current = false;
    setLoadingOlder(false);
  }, [sessionId]);

  useEffect(() => {
    if (!enabled || !sessionId) {
      return;
    }
    const handle = acquireSessionConnection(sessionId, tailRuns, detail);
    return () => handle.release();
  }, [detail, enabled, sessionId, tailRuns]);

  useEffect(() => {
    if (!enabled || !sessionId) {
      return;
    }
    const pending = pendingCommandRegistry.list(sessionId);
    if (!pending.length) {
      return;
    }
    useConversationProjectionStore.getState().hydrateOptimisticCommands(
      sessionId,
      pending.map((item) => ({
        commandId: item.commandId,
        requestId: item.requestId,
        text: item.text,
        createdAt: item.issuedAt,
      }))
    );
    void reconcileAgentCommands(
      sessionId,
      pending.map((item) => item.commandId)
    )
      .then((items) => {
        const byCommandId = new Map(
          items.map((item) => [item.commandId, item])
        );
        for (const item of pending) {
          const reconciled = byCommandId.get(item.commandId);
          if (reconciled?.accepted === true) {
            // 已确认接受：保留乐观行，等待快照/队列对账自然回收。
            pendingCommandRegistry.resolveAccepted(sessionId, item.commandId);
          } else {
            // 被明确拒绝或服务端无记录：本地 pending 与乐观行都必须收口。
            pendingCommandRegistry.resolveRejected(sessionId, item.commandId);
            useConversationProjectionStore
              .getState()
              .dropOptimisticCommand(item.commandId);
          }
        }
      })
      .catch(() => {
        // 对账失败保留 pending，下次打开/刷新继续尝试。
      });
  }, [enabled, sessionId]);

  // store 已增量维护 sortedRows，这里零排序直接用。
  const serverRows = state?.sortedRows ?? EMPTY_ROWS;
  const { rows, streaming } = useMemo(() => {
    const provisional = buildOptimisticRows(
      Object.values(optimistic).filter(
        (command) => command.sessionId === sessionId
      ),
      serverRows,
      sessionId
    );
    const merged = provisional.length
      ? [...serverRows, ...provisional].sort(
          (left, right) => left.orderKey - right.orderKey
        )
      : serverRows;
    // 非终态计数由 store 增量维护；乐观行单独判（至多几行）。
    const isStreaming =
      (state?.nonTerminalRowCount ?? 0) > 0 ||
      provisional.some((row) => !isTerminalRowStatus(row.status));
    return { rows: merged, streaming: isStreaming };
  }, [optimistic, serverRows, sessionId, state?.nonTerminalRowCount]);
  const turns = useMemo(
    () =>
      buildTurnRenderUnits(rows, {
        cache: turnCacheRef.current,
        revisions: state?.turnRevisions,
        namespace: sessionId,
        rowsSorted: true,
      }),
    [rows, sessionId, state?.turnRevisions]
  );
  const reload = useCallback(() => {
    resyncSessionConnection(sessionId);
  }, [sessionId]);
  const loadOlder = useCallback(() => {
    if (!sessionId || loadingOlderRef.current) {
      return;
    }
    const current = useConversationProjectionStore.getState().sessions[sessionId];
    const cursor = current?.oldestCursor;
    if (!current?.hasOlder) {
      return;
    }
    if (!cursor) {
      // 老服务端可能只给 hasOlder 不给游标；重取快照比静默卡住更安全。
      reload();
      return;
    }
    loadingOlderRef.current = true;
    setLoadingOlder(true);
    void conversationProjectionApi
      .getOlderSnapshot(
        sessionId,
        cursor,
        tailRuns,
        detail === "summary" ? "summary" : undefined
      )
      .then((raw) => {
        const page = normalizeConversationSnapshot(raw);
        if (page) {
          useConversationProjectionStore
            .getState()
            .prependOlderRows(sessionId, page);
        }
      })
      .catch(() => {
        // 保留 hasOlder 与游标，用户可以直接重试；不能伪造“没有更早记录”。
      })
      .finally(() => {
        loadingOlderRef.current = false;
        setLoadingOlder(false);
      });
  }, [detail, reload, sessionId, tailRuns]);

  const loadTurnRows = useCallback(
    async (turnId: string): Promise<void> => {
      if (!sessionId || !turnId || loadingTurnIdsRef.current.has(turnId)) {
        return;
      }
      loadingTurnIdsRef.current.add(turnId);
      setLoadingTurnIds(new Set(loadingTurnIdsRef.current));
      try {
        const raw = await conversationProjectionApi.getTurnRows(sessionId, turnId);
        const page = normalizeConversationSnapshot(raw);
        if (page) {
          useConversationProjectionStore
            .getState()
            .mergeRows(sessionId, page.rows);
        }
      } catch {
        // 失败保留现有 summary；用户再次展开就是重试。
      } finally {
        loadingTurnIdsRef.current.delete(turnId);
        setLoadingTurnIds(new Set(loadingTurnIdsRef.current));
      }
    },
    [sessionId]
  );

  return {
    sessionId,
    rows,
    turns,
    state,
    sessionState: state?.state ?? null,
    ready: Boolean(state?.logEpoch) || rows.length > 0,
    hasRows: rows.length > 0,
    streaming,
    connection: state?.connection ?? "idle",
    error: state?.error ?? null,
    hasOlder: state?.hasOlder ?? false,
    loadingOlder,
    reload,
    loadOlder,
    loadingTurnIds,
    loadTurnRows,
  };
}

/**
 * 只读已经存在于 store 的会话投影，不建立 rows SSE 连接。
 *
 * <p>用于从父会话/子会话的已加载时间线里回找卡片身份；来源会话没有打开时
 * 返回空视图，调用方应使用 tab 自带的 previewRef / fallback 快照兜底。</p>
 */
export function useExistingConversationProjection(
  sessionId: string
): ConversationProjectionView {
  return useConversationProjection(sessionId, false);
}

/**
 * 只读加载一个会话的 canonical 行，不建立实时连接。
 *
 * <p>精品详情这类只读入口会按子会话 ID 打开 Agent 面板；面板必须拿到同一
 * 协议的 canonical 投影，不能用实时订阅，也不能伪造空投影造成永久加载态。</p>
 */
export function useReadOnlyConversationProjection(
  sessionId: string,
  enabled = true,
  tailRuns = 8,
  detail: "summary" | "full" = "full",
  featuredId = ""
): ConversationProjectionView {
  const [failure, setFailure] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);

  useEffect(() => {
    setFailure(null);
    setLoaded(false);
    if (!enabled || !sessionId) {
      return;
    }
    let disposed = false;
    const request = featuredId
      ? featuredConversationApi.getChildRows(featuredId, sessionId, tailRuns, detail)
      : conversationProjectionApi.getSnapshot(sessionId, tailRuns, detail);
    void request
      .then((raw) => {
        if (disposed) {
          return;
        }
        const snapshot = normalizeConversationSnapshot(raw);
        if (!snapshot) {
          setFailure("会话轨迹格式无效");
          return;
        }
        useConversationProjectionStore.getState().applySnapshot(sessionId, snapshot);
        setLoaded(true);
      })
      .catch((error: unknown) => {
        if (disposed) {
          return;
        }
        setFailure(error instanceof Error ? error.message : "会话轨迹读取失败");
      });
    return () => {
      disposed = true;
    };
  }, [detail, enabled, featuredId, sessionId, tailRuns]);

  const projection = useConversationProjection(sessionId, false, tailRuns, detail);
  const session = useConversationProjectionStore(
    useCallback(
      (store) => (sessionId ? store.sessions[sessionId] : undefined),
      [sessionId]
    )
  );
  if (!failure && loaded && session?.logEpoch) {
    return projection;
  }
  return {
    ...projection,
    ready: true,
    connection: "idle",
    error: failure,
  };
}
