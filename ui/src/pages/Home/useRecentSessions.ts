import { useCallback, useEffect, useRef, useState } from "react";

import {
  conversationHistoryApi,
  type ConversationSessionItem,
} from "@/services/agentConversation";
import { subscribeSessionsIndexChanged } from "@/conversation/data/conversationProjectionSync";

const RECENT_SESSION_PAGE_SIZE = 10;
const SEARCH_RESULT_LIMIT = 100;
const SEARCH_DEBOUNCE_MS = 220;
const INDEX_REFRESH_DEBOUNCE_MS = 300;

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
    setRecentSessionsLoading(true);
    setRecentSessionsLoadingMore(false);
    return conversationHistoryApi
      .listSessions({ limit: RECENT_SESSION_PAGE_SIZE })
      .then((page) => {
        if (requestVersion !== requestVersionRef.current) {
          return sessionsRef.current;
        }
        const nextSessions = page?.sessions || [];
        applySessionPage(page, nextSessions);
        return nextSessions;
      })
      .catch((error) => {
        console.error("加载近期会话失败", error);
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
        })
        .catch((error) => {
          if (version !== searchVersionRef.current) {
            return;
          }
          console.error("搜索会话失败", error);
          setSearchResults([]);
        })
        .finally(() => {
          if (version === searchVersionRef.current) {
            setSearchLoading(false);
          }
        });
    }, SEARCH_DEBOUNCE_MS);
  }, []);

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
      setSearchLoading(false);
      return;
    }
    scheduleSearch(trimmed);
  }, [scheduleSearch]);

  /**
   * 其它标签页新建会话或推进运行态时，只重取一次权威列表。
   * 不接收目录内容，因此不会出现两个标签页各自拼一份摘要的漂移。
   */
  useEffect(() => {
    return subscribeSessionsIndexChanged(() => {
      if (indexRefreshTimerRef.current) {
        return;
      }
      indexRefreshTimerRef.current = setTimeout(() => {
        indexRefreshTimerRef.current = null;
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
      }, INDEX_REFRESH_DEBOUNCE_MS);
    });
  }, [refreshRecentSessions, scheduleSearch]);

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
    searchResults,
    searchLoading,
    refreshRecentSessions,
    patchRecentSessionTitle,
    loadMoreRecentSessions,
    searchSessions,
  };
}
