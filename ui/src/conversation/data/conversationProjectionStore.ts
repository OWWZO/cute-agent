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
  type ConversationSnapshot,
  compareConversationRows,
  isTerminalRowStatus,
  normalizeConversationRow,
} from "../protocol/rows";

export const MAX_INACTIVE_SESSION_PROJECTIONS = 8;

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
  status: ConversationRowStatus;
  rowsById: Record<string, ConversationRow>;
  hasOlder: boolean;
  oldestCursor: string | null;
  latestRequestId: string | null;
  connection: ConversationConnection;
  error: string | null;
  /** 递增表示调用方要求“断开重连、重新取快照”。 */
  resyncNonce: number;
  /** 最近一次读取/更新时间，用于淘汰非活跃会话。 */
  lastAccessAt: number;
  /** 当前订阅该会话的 hook 数量；大于 0 时永不被淘汰。 */
  activeConsumers: number;
};

type ConversationProjectionStore = {
  sessions: Record<string, SessionProjectionState>;
  applySnapshot: (
    sessionId: string,
    snapshot: ConversationSnapshot
  ) => void;
  applyDelta: (
    sessionId: string,
    frame: ConversationFrame,
    delta: ConversationDelta
  ) => boolean;
  /** 把更早一页的行按 rowId 合并；不改变实时游标/纪元。 */
  prependOlderRows: (
    sessionId: string,
    snapshot: ConversationSnapshot
  ) => void;
  setConnection: (
    sessionId: string,
    connection: ConversationConnection,
    error?: string | null
  ) => void;
  /** 标记/解除一个活跃订阅；同一会话可被主会话、左侧树、右侧面板同时订阅。 */
  setSessionActive: (sessionId: string, active: boolean) => void;
  requestResync: (sessionId: string) => void;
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
    status: "COMPLETED",
    rowsById: {},
    hasOlder: false,
    oldestCursor: null,
    latestRequestId: null,
    connection: "idle",
    error: null,
    resyncNonce: 0,
    lastAccessAt: 0,
    activeConsumers: 0,
  };
}

function hasPayloadContent(payload: Record<string, unknown>): boolean {
  return Object.values(payload).some(
    (value) => value != null && String(value).trim().length > 0
  );
}

/**
 * 同一行的二次到达：终态是单向锁，空正文不能覆盖已有正文。
 * 其余字段以服务端最新一次 upsert 为准。
 */
function mergeRow(
  existing: ConversationRow,
  incoming: ConversationRow
): ConversationRow {
  const status =
    existing.status && isTerminalRowStatus(existing.status)
      ? existing.status
      : incoming.status;
  const payload = hasPayloadContent(incoming.payload)
    ? incoming.payload
    : existing.payload;
  return {
    ...existing,
    ...incoming,
    status,
    orderKey: existing.orderKey || incoming.orderKey,
    createdAt: existing.createdAt || incoming.createdAt,
    payload,
  };
}

function sortedRows(rowsById: Record<string, ConversationRow>): ConversationRow[] {
  return Object.values(rowsById).sort(compareConversationRows);
}

function evictInactiveSessions(
  sessions: Record<string, SessionProjectionState>
): Record<string, SessionProjectionState> {
  const inactive = Object.values(sessions)
    .filter((session) => session.activeConsumers <= 0)
    .sort((left, right) => left.lastAccessAt - right.lastAccessAt);
  if (inactive.length <= MAX_INACTIVE_SESSION_PROJECTIONS) {
    return sessions;
  }
  const next = { ...sessions };
  const removeCount = inactive.length - MAX_INACTIVE_SESSION_PROJECTIONS;
  for (let index = 0; index < removeCount; index += 1) {
    delete next[inactive[index].sessionId];
  }
  return next;
}

export const useConversationProjectionStore =
  create<ConversationProjectionStore>((set, get) => ({
    sessions: {},

    applySnapshot: (sessionId, snapshot) => {
      if (!sessionId) {
        return;
      }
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
        let minOrderKey = Number.POSITIVE_INFINITY;
        for (const raw of snapshot.rows) {
          const row = normalizeConversationRow(raw);
          if (row) {
            rowsById[row.rowId] = row;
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
        return {
          sessions: evictInactiveSessions({
            ...state.sessions,
            [sessionId]: {
              ...(current ?? createEmptySessionProjection(sessionId)),
              sessionId,
              logEpoch: snapshot.logEpoch,
              seq: snapshot.seq,
              watermark: snapshot.watermark,
              status: snapshot.status,
              rowsById,
              hasOlder: snapshot.hasOlder,
              oldestCursor,
              latestRequestId: snapshot.latestRequestId ?? null,
              lastAccessAt: nextAccessAt(),
              error: null,
            },
          }),
        };
      });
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
      if (frame.seq !== current.seq + 1) {
        return false;
      }

      const rowsById = { ...current.rowsById };
      let status = current.status;

      if (delta.op === "upsertRow") {
        const row = delta.row;
        if (!row) {
          return false;
        }
        const existing = rowsById[row.rowId];
        rowsById[row.rowId] = existing ? mergeRow(existing, row) : row;
      } else if (delta.op === "appendText") {
        const existing = delta.rowId ? rowsById[delta.rowId] : undefined;
        if (!existing) {
          return false;
        }
        if (existing.status && isTerminalRowStatus(existing.status)) {
          // 终态行拒绝追加；序号仍前进，避免把一条无害迟到帧当成断流。
        } else if (delta.text) {
          const text = String(existing.payload?.text ?? "") + delta.text;
          rowsById[existing.rowId] = {
            ...existing,
            updatedAt: frame.sentAt || existing.updatedAt,
            payload: { ...existing.payload, text },
          };
        }
      } else if (delta.op === "updateStatus") {
        const existing = delta.rowId ? rowsById[delta.rowId] : undefined;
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
          rowsById[existing.rowId] = {
            ...existing,
            status: incoming,
            updatedAt: frame.sentAt || existing.updatedAt,
          };
          if (existing.rowId.startsWith("turn:") && existing.rowId.endsWith(":header")) {
            status = incoming;
          }
        }
      } else {
        if (delta.rowId) {
          delete rowsById[delta.rowId];
        }
      }

      set((state) => ({
        sessions: evictInactiveSessions({
          ...state.sessions,
          [sessionId]: {
            ...current,
            seq: frame.seq,
            watermark: Math.max(current.watermark, frame.seq),
            rowsById,
            status,
            lastAccessAt: nextAccessAt(),
          },
        }),
      }));
      return true;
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
        const rowsById = { ...current.rowsById };
        for (const raw of snapshot.rows) {
          const row = normalizeConversationRow(raw);
          // 同 rowId 以现有行为准：实时状态永远比历史页新。
          if (row && !rowsById[row.rowId]) {
            rowsById[row.rowId] = row;
          }
        }
        return {
          sessions: evictInactiveSessions({
            ...state.sessions,
            [sessionId]: {
              ...current,
              rowsById,
              hasOlder: snapshot.hasOlder,
              oldestCursor: snapshot.hasOlder
                ? snapshot.oldestCursor ?? current.oldestCursor
                : null,
              lastAccessAt: nextAccessAt(),
            },
          }),
        };
      });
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
        return {
          sessions: evictInactiveSessions({
            ...state.sessions,
            [sessionId]: {
              ...current,
              connection,
              error,
              lastAccessAt: nextAccessAt(),
            },
          }),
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
        return {
          sessions: evictInactiveSessions({
            ...state.sessions,
            [sessionId]: {
              ...base,
              activeConsumers,
              lastAccessAt: nextAccessAt(),
            },
          }),
        };
      });
    },

    requestResync: (sessionId) => {
      if (!sessionId) {
        return;
      }
      set((state) => {
        const current =
          state.sessions[sessionId] ?? createEmptySessionProjection(sessionId);
        return {
          sessions: {
            ...state.sessions,
            [sessionId]: {
              ...current,
              resyncNonce: current.resyncNonce + 1,
            },
          },
        };
      });
    },

    reset: (sessionId) => {
      set((state) => {
        if (!state.sessions[sessionId]) {
          return state;
        }
        const sessions = { ...state.sessions };
        delete sessions[sessionId];
        return { sessions };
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
  return state ? sortedRows(state.rowsById) : [];
}

export function resyncConversationProjection(sessionId: string): void {
  useConversationProjectionStore.getState().requestResync(sessionId);
}
