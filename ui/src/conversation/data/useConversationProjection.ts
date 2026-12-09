import { useCallback, useEffect, useMemo, useRef, useState } from "react";

import {
  subscribeSessionRunSubmitted,
  subscribeSessionRunWake,
} from "@/events/sessionEvents";
import {
  buildConversationRowsStreamUrl,
  conversationProjectionApi,
} from "@/services/conversationProjection";
import querySSE from "@/utils/querySSE";

import {
  normalizeConversationDelta,
  normalizeConversationFrame,
} from "../protocol/delta";
import { normalizeConversationSnapshot } from "../protocol/snapshot";
import {
  type ConversationRow,
  compareConversationRows,
  isTerminalRowStatus,
} from "../protocol/rows";
import {
  type SessionProjectionState,
  useConversationProjectionStore,
} from "./conversationProjectionStore";
import {
  buildTurnRenderUnits,
  type TurnRenderUnit,
} from "../render/buildTurnRenderUnits";

const RECONNECT_BASE_MS = 1_000;
const RECONNECT_MAX_MS = 15_000;
const RECONNECT_MAX_ATTEMPTS = 8;

export type ConversationProjectionView = {
  sessionId: string;
  rows: ConversationRow[];
  turns: TurnRenderUnit[];
  state: SessionProjectionState | undefined;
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
};

function sortRows(rowsById: Record<string, ConversationRow>): ConversationRow[] {
  return Object.values(rowsById).sort(compareConversationRows);
}

/**
 * 订阅一个会话的展示行。
 *
 * 断线一律重连并重新取快照，前端不维护“该补哪一段”的游标。空闲会话
 * 由服务端保持长连接并心跳；只有连接异常才按指数退避重试。
 */
export function useConversationProjection(
  sessionId: string,
  enabled = true,
  tailRuns = 8
): ConversationProjectionView {
  const state = useConversationProjectionStore(
    useCallback(
      (store) => (sessionId ? store.sessions[sessionId] : undefined),
      [sessionId]
    )
  );
  const resyncNonce = state?.resyncNonce ?? 0;
  const [wakeNonce, setWakeNonce] = useState(0);
  const [loadingOlder, setLoadingOlder] = useState(false);
  const loadingOlderRef = useRef(false);

  useEffect(() => {
    // 会话切换时旧请求仍在飞；只重置本 hook 的加载态，不能取消已经发出的合并。
    loadingOlderRef.current = false;
    setLoadingOlder(false);
  }, [sessionId]);

  useEffect(() => {
    if (!enabled || !sessionId) {
      return;
    }
    return subscribeSessionRunSubmitted((detail) => {
      if (detail.sessionId === sessionId) {
        setWakeNonce((value) => value + 1);
      }
    });
  }, [enabled, sessionId]);

  useEffect(() => {
    if (!enabled || !sessionId) {
      return;
    }
    return subscribeSessionRunWake((detail) => {
      if (detail.sessionId === sessionId) {
        setWakeNonce((value) => value + 1);
      }
    });
  }, [enabled, sessionId]);

  useEffect(() => {
    if (!enabled || !sessionId) {
      return;
    }
    const store = useConversationProjectionStore.getState();
    store.setSessionActive(sessionId, true);
    let disposed = false;
    let controller: AbortController | null = null;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;
    let attempt = 0;
    let generation = 0;

    const setConnection = (
      connection: SessionProjectionState["connection"],
      error: string | null = null
    ) => {
      if (!disposed) {
        store.setConnection(sessionId, connection, error);
      }
    };

    const applyRestSnapshot = () => {
      // SSE 快照一旦建立纪元，就以它为准；迟到的 REST 快照属于另一个
      // 投影实例，覆盖会把已经收到的实时行截回去。
      if (store.sessions[sessionId]?.logEpoch) {
        return;
      }
      void conversationProjectionApi
        .getSnapshot(sessionId, tailRuns)
        .then((snapshot) => {
          if (disposed) {
            return;
          }
          const normalized = normalizeConversationSnapshot(snapshot);
          if (normalized) {
            store.applySnapshot(sessionId, normalized);
          }
        })
        .catch(() => {
          // 首屏兜底失败不覆盖 SSE 的真实错误；SSE 自己会报连接状态。
        });
    };

    const scheduleRetry = (error?: Error) => {
      if (disposed || retryTimer !== undefined) {
        return;
      }
      if (attempt >= RECONNECT_MAX_ATTEMPTS) {
        setConnection(
          "error",
          error?.message ?? "会话轨迹连接中断，请点刷新重试"
        );
        return;
      }
      const delay = Math.min(
        RECONNECT_MAX_MS,
        RECONNECT_BASE_MS * 2 ** Math.min(attempt, 4)
      );
      attempt += 1;
      setConnection("reconnecting", error?.message ?? null);
      retryTimer = setTimeout(() => {
        retryTimer = undefined;
        open();
      }, delay);
    };

    const reconnectNow = () => {
      if (disposed) {
        return;
      }
      attempt = 0;
      if (retryTimer !== undefined) {
        clearTimeout(retryTimer);
        retryTimer = undefined;
      }
      controller?.abort();
      open();
    };

    const open = () => {
      if (disposed) {
        return;
      }
      const currentGeneration = ++generation;
      controller?.abort();
      controller = new AbortController();
      setConnection(attempt > 0 ? "reconnecting" : "connecting");
      querySSE(
        {
          method: "GET",
          body: null,
          signal: controller.signal,
          retryOnError: false,
          handleOpen: () => {
            if (currentGeneration !== generation) {
              return;
            }
            setConnection("live");
          },
          handleMessage: (raw) => {
            if (currentGeneration !== generation) {
              return;
            }
            const frame = normalizeConversationFrame(raw);
            if (!frame) {
              return;
            }
            if (frame.frameType === "snapshot") {
              attempt = 0;
              const snapshot = normalizeConversationSnapshot(frame.payload);
              if (snapshot) {
                store.applySnapshot(sessionId, {
                  ...snapshot,
                  sessionId: snapshot.sessionId || frame.sessionId || sessionId,
                  logEpoch: snapshot.logEpoch || frame.logEpoch,
                  seq: snapshot.seq || frame.seq,
                });
              }
              return;
            }
            if (frame.frameType !== "delta") {
              return;
            }
            const delta = normalizeConversationDelta(frame.payload);
            if (!delta) {
              return;
            }
            if (!store.applyDelta(sessionId, frame, delta)) {
              // 跳号 / 纪元变化 / 目标行不存在：不再猜测，直接重取快照。
              reconnectNow();
            }
          },
          handleError: (error) => {
            if (currentGeneration !== generation) {
              return;
            }
            scheduleRetry(error);
          },
          handleClose: () => {
            if (currentGeneration !== generation) {
              return;
            }
            scheduleRetry();
          },
        },
        buildConversationRowsStreamUrl(sessionId, tailRuns)
      );
    };

    applyRestSnapshot();
    open();

    return () => {
      disposed = true;
      generation += 1;
      controller?.abort();
      if (retryTimer !== undefined) {
        clearTimeout(retryTimer);
        retryTimer = undefined;
      }
      store.setConnection(sessionId, "idle", null);
      store.setSessionActive(sessionId, false);
    };
  }, [enabled, resyncNonce, sessionId, tailRuns, wakeNonce]);

  const rows = useMemo(
    () => (state ? sortRows(state.rowsById) : []),
    [state]
  );
  const turns = useMemo(() => buildTurnRenderUnits(rows), [rows]);
  const streaming = useMemo(
    () => rows.some((row) => !isTerminalRowStatus(row.status)),
    [rows]
  );
  const reload = useCallback(() => {
    useConversationProjectionStore.getState().requestResync(sessionId);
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
      .getOlderSnapshot(sessionId, cursor, tailRuns)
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
  }, [reload, sessionId, tailRuns]);

  return {
    sessionId,
    rows,
    turns,
    state,
    ready: Boolean(state?.logEpoch) || rows.length > 0,
    hasRows: rows.length > 0,
    streaming,
    connection: state?.connection ?? "idle",
    error: state?.error ?? null,
    hasOlder: state?.hasOlder ?? false,
    loadingOlder,
    reload,
    loadOlder,
  };
}
