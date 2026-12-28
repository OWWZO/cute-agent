import { useCallback, useEffect, useRef, useState } from "react";

import {
  conversationHistoryApi,
  type ConversationSessionItem,
} from "@/services/agentConversation";
import {
  subscribeSessionStatusChanged,
  subscribeSessionsIndexChanged,
} from "@/conversation/data/conversationProjectionSync";
import { preserveTerminalSessionStatus } from "./homeState";

const RECENT_SESSION_PAGE_SIZE = 10;
/** 刷新时按已加载深度请求上限，避免长列表被截断回第一页。 */
const RECENT_SESSION_REFRESH_LIMIT = 200;
const SEARCH_RESULT_LIMIT = 100;
const SEARCH_DEBOUNCE_MS = 220;
const INDEX_REFRESH_DEBOUNCE_MS = 300;

/**
 * 刷新结果与旧列表逐项浅比较：字段没变的会话复用旧对象引用，
 * 整表没变时直接返回旧数组。服务端整页替换原本每次刷新都换掉
 * 全部对象引用，侧栏行 memo 与分组 memo 全部失效、整表重渲染；
 * 复用后切换后的索引刷新与本地 upsert 合并成一次近乎无-op 的
 * 状态更新，只有真正变化的行才重渲染。
 */
export function reuseStableSessionObjects(
  previous: ConversationSessionItem[],
  next: ConversationSessionItem[]
): ConversationSessionItem[] {
  const previousById = new Map(
    previous.map((session) => [session.sessionId, session])
  );
  let allReused = previous.length === next.length;
  const reused = next.map((session, index) => {
    const candidate = previousById.get(session.sessionId);
    if (!candidate) {
      allReused = false;
      return session;
    }
    const keys = new Set([
      ...Object.keys(candidate),
      ...Object.keys(session),
    ]);
    for (const key of keys) {
      if (
        !Object.is(
          (candidate as unknown as Record<string, unknown>)[key],
          (session as unknown as Record<string, unknown>)[key]
        )
      ) {
        allReused = false;
        return session;
      }
    }
    if (previous[index] !== candidate) {
      allReused = false;
    }
    return candidate;
  });
  return allReused ? previous : reused;
}

export function useRecentSessions() {
  const [recentSessions, setRecentSessions] = useState<ConversationSessionItem[]>(
    []
  );
  const [recentSessionsLoading, setRecentSessionsLoading] = useState(false);
  const [recentSessionsLoadingMore, setRecentSessionsLoadingMore] =
    useState(false);
  const [recentSessionsHasMore, setRecentSessionsHasMore] = useState(false);
  const [searchResults, setSearchResults] = useState<ConversationSessionItem[] | null>(null);
  const [searchLoading, setSearchLoading] = useState(false);
  // 加载失败与真空分开：error 非空时侧栏显示错误+重试，不许伪装成「暂无/未找到」。
  const [recentSessionsError, setRecentSessionsError] = useState<string | null>(null);
  const [searchError, setSearchError] = useState<string | null>(null);
  const sessionsRef = useRef<ConversationSessionItem[]>([]);
  const nextCursorRef = useRef<string | null>(null);
  const hasMoreRef = useRef(false);
  const requestInFlightRef = useRef(false);
  const requestVersionRef = useRef(0);
  const indexRefreshTimerRef = useRef<ReturnType<typeof setTimeout> | null>(
    null
  );
  const searchVersionRef = useRef(0);
  const searchTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const activeSearchQueryRef = useRef("");
  const scheduleSearchRef = useRef<(query: string) => void>(() => {});

  const applySessionPage = useCallback(
    (
      page: Awaited<ReturnType<typeof conversationHistoryApi.listSessions>>,
      nextSessions: ConversationSessionItem[]
    ) => {
      sessionsRef.current = nextSessions;
      setRecentSessions(nextSessions);
      nextCursorRef.current = page?.nextCursor || null;
      hasMoreRef.current = Boolean(page?.hasMore && nextCursorRef.current);
      setRecentSessionsHasMore(hasMoreRef.current);
    },
    []
  );

  const refreshRecentSessions = useCallback((enabled = true) => {
    // 首页未进入会话态时跳过请求；失败只记录日志，不能阻断首页展示。
    if (!enabled) {
      return Promise.resolve([] as ConversationSessionItem[]);
    }
    const requestVersion = ++requestVersionRef.current;
    requestInFlightRef.current = true;
    // 已有列表时后台刷新静默进行：loading 开/关各触发一次侧栏
    // 重渲染，切换后 300ms 的索引刷新不该再掀两帧。空列表首载
    // 仍显示骨架。
    if (sessionsRef.current.length === 0) {
      setRecentSessionsLoading(true);
    }
    setRecentSessionsLoadingMore(false);
    // 刷新保留已加载深度：已分页加载的长列表只取第一页会截断、
    // 总高度塌缩、滚动位置被钳制瞬移。按已加载条数请求，
    // 只更新头部顺序与状态。
    const loadedCount = sessionsRef.current.length;
    const refreshLimit = Math.min(
      Math.max(RECENT_SESSION_PAGE_SIZE, loadedCount),
      RECENT_SESSION_REFRESH_LIMIT
    );
    return conversationHistoryApi
      .listSessions({ limit: refreshLimit })
      .then((page) => {
        if (requestVersion !== requestVersionRef.current) {
          return sessionsRef.current;
        }
        const previousById = new Map(
          sessionsRef.current.map((session) => [session.sessionId, session])
        );
        const pageSessions = (page?.sessions || []).map((session) =>
          preserveTerminalSessionStatus(
            previousById.get(session.sessionId),
            session
          )
        );
        // 已加载深度超过刷新上限时，保留上限之外的尾部不截断。
        const pageIds = new Set(pageSessions.map((session) => session.sessionId));
        const retainedTail =
          loadedCount > refreshLimit
            ? sessionsRef.current.filter(
                (session) => !pageIds.has(session.sessionId)
              )
            : [];
        const nextSessions = reuseStableSessionObjects(
          sessionsRef.current,
          [...pageSessions, ...retainedTail]
        );
        applySessionPage(page, nextSessions);
        setRecentSessionsError(null);
        return nextSessions;
      })
      .catch((error) => {
        console.error("加载近期会话失败", error);
        if (requestVersion === requestVersionRef.current) {
          // 已有列表时保留旧数据只报错（stale+错误提示），不清空伪装成空。
          setRecentSessionsError(
            error instanceof Error ? error.message : "加载会话列表失败"
          );
        }
        return sessionsRef.current;
      })
      .finally(() => {
        if (requestVersion === requestVersionRef.current) {
          requestInFlightRef.current = false;
          setRecentSessionsLoading(false);
        }
      });
  }, [applySessionPage]);

  const loadMoreRecentSessions = useCallback(() => {
    const after = nextCursorRef.current;
    if (requestInFlightRef.current || !hasMoreRef.current || !after) {
      return Promise.resolve(sessionsRef.current);
    }

    requestInFlightRef.current = true;
    const requestVersion = requestVersionRef.current;
    setRecentSessionsLoadingMore(true);
    return conversationHistoryApi
      .listSessions({
        limit: RECENT_SESSION_PAGE_SIZE,
        after,
      })
      .then((page) => {
        if (
          requestVersion !== requestVersionRef.current ||
          after !== nextCursorRef.current
        ) {
          return sessionsRef.current;
        }

        const merged = new Map(
          sessionsRef.current.map((session) => [session.sessionId, session])
        );
        (page?.sessions || []).forEach((session) => {
          if (session.sessionId && !merged.has(session.sessionId)) {
            merged.set(session.sessionId, session);
          }
        });
        const nextSessions = Array.from(merged.values());
        applySessionPage(page, nextSessions);
        return nextSessions;
      })
      .catch((error) => {
        console.error("加载更多近期会话失败", error);
        return sessionsRef.current;
      })
      .finally(() => {
        if (requestVersion === requestVersionRef.current) {
          requestInFlightRef.current = false;
          setRecentSessionsLoadingMore(false);
        }
      });
  }, [applySessionPage]);

  /**
   * 本地 patch 一条会话标题（重命名乐观更新 / 回滚用）。
   * recent 与搜索结果两份列表一起改，服务端 refresh 到达后以服务端为准。
   */
  const patchRecentSessionTitle = useCallback(
    (
      sessionId: string,
      title: string,
      titleSource: ConversationSessionItem["titleSource"]
    ) => {
      const patch = (items: ConversationSessionItem[]) =>
        items.map((item) =>
          item.sessionId === sessionId ? { ...item, title, titleSource } : item
        );
      sessionsRef.current = patch(sessionsRef.current);
      setRecentSessions((previous) => patch(previous));
      setSearchResults((previous) => (previous ? patch(previous) : previous));
    },
    []
  );

  /** 搜索失败重试：重跑当前查询（版本递增作废在途旧请求）。 */
  const retrySearch = useCallback(() => {
    const query = activeSearchQueryRef.current;
    if (!query) return;
    searchVersionRef.current += 1;
    if (searchTimerRef.current) {
      clearTimeout(searchTimerRef.current);
      searchTimerRef.current = null;
    }
    scheduleSearchRef.current(query);
  }, []);

  /** 本地 patch 置顶状态（乐观更新/回滚）；排序由 mergeRecentSessions 按 pinnedAt 重排。 */
  const patchSessionPinned = useCallback(
    (sessionId: string, pinnedAt: string | null) => {
      const patch = (items: ConversationSessionItem[]) =>
        items.map((item) =>
          item.sessionId === sessionId ? { ...item, pinnedAt } : item
        );
      sessionsRef.current = patch(sessionsRef.current);
      setRecentSessions((previous) => patch(previous));
      setSearchResults((previous) => (previous ? patch(previous) : previous));
    },
    []
  );

  /**
   * 本地移除一条会话（删除乐观更新），返回恢复函数供撤销/失败回滚。
   * 恢复按原 index 插回，列表顺序不乱。
   */
  const removeSessionLocally = useCallback((sessionId: string) => {
    const recentIndex = sessionsRef.current.findIndex(
      (item) => item.sessionId === sessionId
    );
    const removedRecent =
      recentIndex >= 0 ? sessionsRef.current[recentIndex] : null;
    if (removedRecent) {
      sessionsRef.current = sessionsRef.current.filter(
        (item) => item.sessionId !== sessionId
      );
      setRecentSessions(sessionsRef.current);
    }
    let removedSearch: ConversationSessionItem | null = null;
    let searchIndex = -1;
    setSearchResults((previous) => {
      if (!previous) return previous;
      searchIndex = previous.findIndex((item) => item.sessionId === sessionId);
      if (searchIndex < 0) return previous;
      removedSearch = previous[searchIndex];
      return previous.filter((item) => item.sessionId !== sessionId);
    });
    return () => {
      if (removedRecent && !sessionsRef.current.some((i) => i.sessionId === sessionId)) {
        const next = [...sessionsRef.current];
        next.splice(Math.min(recentIndex, next.length), 0, removedRecent);
        sessionsRef.current = next;
        setRecentSessions(next);
      }
      if (removedSearch) {
        const item = removedSearch;
        setSearchResults((previous) => {
          if (!previous || previous.some((i) => i.sessionId === sessionId)) {
            return previous;
          }
          const next = [...previous];
          next.splice(Math.min(searchIndex, next.length), 0, item);
          return next;
        });
      }
    };
  }, []);

  const scheduleSearch = useCallback((trimmed: string) => {
    const version = searchVersionRef.current;
    setSearchLoading(true);
    searchTimerRef.current = setTimeout(() => {
      searchTimerRef.current = null;
      conversationHistoryApi
        .listSessions({ query: trimmed, limit: SEARCH_RESULT_LIMIT })
        .then((page) => {
          if (version !== searchVersionRef.current) {
            return;
          }
          setSearchResults(page?.sessions || []);
          setSearchError(null);
        })
        .catch((error) => {
          if (version !== searchVersionRef.current) {
            return;
          }
          console.error("搜索会话失败", error);
          // 失败不转空数组：保留上次结果并置错误态，侧栏给重试入口。
          setSearchError(
            error instanceof Error ? error.message : "搜索会话失败"
          );
        })
        .finally(() => {
          if (version === searchVersionRef.current) {
            setSearchLoading(false);
          }
        });
    }, SEARCH_DEBOUNCE_MS);
  }, []);

  scheduleSearchRef.current = scheduleSearch;

  const searchSessions = useCallback((query: string) => {
    const trimmed = query.trim();
    activeSearchQueryRef.current = trimmed;
    searchVersionRef.current += 1;
    if (searchTimerRef.current) {
      clearTimeout(searchTimerRef.current);
      searchTimerRef.current = null;
    }
    if (!trimmed) {
      setSearchResults(null);
      setSearchError(null);
      setSearchLoading(false);
      return;
    }
    scheduleSearch(trimmed);
  }, [scheduleSearch]);

  const applySessionStatus = useCallback((sessionId: string, status: string) => {
    const patch = (items: ConversationSessionItem[]) => {
      let changed = false;
      const next = items.map((item) => {
        if (item.sessionId !== sessionId || item.status === status) {
          return item;
        }
        changed = true;
        return { ...item, status };
      });
      return changed ? next : items;
    };
    const nextSessions = patch(sessionsRef.current);
    if (nextSessions !== sessionsRef.current) {
      sessionsRef.current = nextSessions;
      setRecentSessions(nextSessions);
    }
    setSearchResults((previous) => (previous ? patch(previous) : previous));
  }, []);

  /**
   * 其它标签页新建会话或推进运行态时，只重取一次权威列表。
   * 不接收目录内容，因此不会出现两个标签页各自拼一份摘要的漂移。
   */
  useEffect(() => {
    return subscribeSessionsIndexChanged(() => {
      if (indexRefreshTimerRef.current) {
        return;
      }
      const runIndexRefresh = () => {
        indexRefreshTimerRef.current = null;
        // 已有刷新在途时不并行再发：等它结束合并成尾随一次，
        // 切换触发的 upsert 与索引刷新不叠成多次列表更新。
        if (requestInFlightRef.current) {
          indexRefreshTimerRef.current = setTimeout(
            runIndexRefresh,
            INDEX_REFRESH_DEBOUNCE_MS
          );
          return;
        }
        void refreshRecentSessions();
        const activeQuery = activeSearchQueryRef.current;
        if (activeQuery) {
          searchVersionRef.current += 1;
          if (searchTimerRef.current) {
            clearTimeout(searchTimerRef.current);
            searchTimerRef.current = null;
          }
          scheduleSearch(activeQuery);
        }
      };
      indexRefreshTimerRef.current = setTimeout(
        runIndexRefresh,
        INDEX_REFRESH_DEBOUNCE_MS
      );
    });
  }, [refreshRecentSessions, scheduleSearch]);

  useEffect(
    () => subscribeSessionStatusChanged(applySessionStatus),
    [applySessionStatus]
  );

  useEffect(() => {
    return () => {
      if (searchTimerRef.current) {
        clearTimeout(searchTimerRef.current);
        searchTimerRef.current = null;
      }
      if (indexRefreshTimerRef.current) {
        clearTimeout(indexRefreshTimerRef.current);
        indexRefreshTimerRef.current = null;
      }
    };
  }, []);

  return {
    recentSessions,
    recentSessionsLoading,
    recentSessionsLoadingMore,
    recentSessionsHasMore,
    recentSessionsError,
    searchResults,
    searchLoading,
    searchError,
    refreshRecentSessions,
    patchRecentSessionTitle,
    patchSessionPinned,
    removeSessionLocally,
    loadMoreRecentSessions,
    searchSessions,
    retrySearch,
  };
}
