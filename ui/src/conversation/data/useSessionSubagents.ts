import { useCallback, useEffect, useRef, useState } from "react";

import {
  subscribeSessionRunSubmitted,
  subscribeSessionRunWake,
} from "@/events/sessionEvents";
import {
  conversationHistoryApi,
  type SubagentDirectoryEntry,
  type SubagentDirectoryResponse,
} from "@/services/agentConversation";

const PAGE_SIZE = 20;

export type SessionSubagentsState = {
  data: SubagentDirectoryResponse | null;
  loading: boolean;
  loadingMore: boolean;
  error: string | null;
  refresh: () => void;
  loadMore: () => void;
};

function mergeEnded(
  current: SubagentDirectoryEntry[],
  incoming: SubagentDirectoryEntry[]
): SubagentDirectoryEntry[] {
  const seen = new Set<string>();
  const merged: SubagentDirectoryEntry[] = [];
  for (const entry of [...current, ...incoming]) {
    const key =
      entry.childSessionId ||
      entry.backgroundTaskId ||
      entry.toolCallId ||
      entry.agentId;
    if (!key || seen.has(key)) {
      continue;
    }
    seen.add(key);
    merged.push(entry);
  }
  return merged;
}

/**
 * 当前会话直接子 Agent 目录。
 *
 * <p>失败时保留上次已加载的条目，只把 error 暴露给 UI 重试；绝不把
 * “查询失败”伪装成“没有子 Agent”。</p>
 */
export function useSessionSubagents(
  sessionId: string | undefined,
  enabled = true
): SessionSubagentsState {
  const [data, setData] = useState<SubagentDirectoryResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [reloadToken, setReloadToken] = useState(0);
  const requestGeneration = useRef(0);

  const refresh = useCallback(() => {
    setReloadToken((token) => token + 1);
  }, []);

  useEffect(() => {
    if (!sessionId) {
      setData(null);
      setError(null);
      setLoading(false);
      return;
    }
    return subscribeSessionRunSubmitted((detail) => {
      if (detail.sessionId === sessionId) {
        refresh();
      }
    });
  }, [refresh, sessionId]);

  useEffect(() => {
    if (!sessionId) {
      return;
    }
    return subscribeSessionRunWake((detail) => {
      if (detail.sessionId === sessionId) {
        refresh();
      }
    });
  }, [refresh, sessionId]);

  useEffect(() => {
    if (!enabled || !sessionId) {
      return;
    }
    const generation = ++requestGeneration.current;
    setLoading(true);
    setError(null);
    conversationHistoryApi
      .getSessionSubagents(sessionId, { endedLimit: PAGE_SIZE })
      .then((response) => {
        if (requestGeneration.current !== generation) {
          return;
        }
        setData(response);
      })
      .catch((cause) => {
        if (requestGeneration.current !== generation) {
          return;
        }
        setError(
          cause instanceof Error ? cause.message : "加载子 Agent 目录失败"
        );
      })
      .finally(() => {
        if (requestGeneration.current === generation) {
          setLoading(false);
        }
      });
  }, [enabled, reloadToken, sessionId]);

  const loadMore = useCallback(() => {
    if (
      !sessionId ||
      !data?.ended.hasMore ||
      !data.ended.nextCursor ||
      loadingMore
    ) {
      return;
    }
    const generation = requestGeneration.current;
    setLoadingMore(true);
    setError(null);
    conversationHistoryApi
      .getSessionSubagents(sessionId, {
        endedCursor: data.ended.nextCursor,
        endedLimit: PAGE_SIZE,
      })
      .then((next) => {
        if (requestGeneration.current !== generation) {
          return;
        }
        setData((current) =>
          current
            ? {
                ...next,
                running: next.running,
                ended: {
                  ...next.ended,
                  items: mergeEnded(current.ended.items, next.ended.items),
                },
              }
            : next
        );
      })
      .catch((cause) => {
        if (requestGeneration.current === generation) {
          setError(
            cause instanceof Error ? cause.message : "加载更多子 Agent 失败"
          );
        }
      })
      .finally(() => {
        if (requestGeneration.current === generation) {
          setLoadingMore(false);
        }
      });
  }, [data, loadingMore, sessionId]);

  return { data, loading, loadingMore, error, refresh, loadMore };
}
