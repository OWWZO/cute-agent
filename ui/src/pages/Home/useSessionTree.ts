import { useCallback, useEffect, useRef, useState } from "react";

import { conversationHistoryApi } from "@/services/agentConversation";
import {
  buildSessionTree,
  flattenSessionTree,
  type SessionTreeNode,
} from "@/utils/sessionTree";

/**
 * 侧栏会话树的展开状态与子会话加载。
 *
 * 侧栏列表本身只有主会话（后端白名单），子会话按需拉取：展开某个主会话时才请求
 * `/sessions/{id}/tree`。不做缓存——子会话是执行期产物，缓存只会让展开后看到过期结果，
 * 一次点击一次请求反而更简单也更新鲜。
 */
export function toggleExpandedSessionId(previous: ReadonlySet<string>, sessionId: string) {
  const next = new Set(previous);
  const expanding = !next.has(sessionId);
  if (expanding) {
    next.add(sessionId);
  } else {
    next.delete(sessionId);
  }
  return { next, expanding };
}

export function extractSessionTreeDescendants(
  rows: Awaited<ReturnType<typeof conversationHistoryApi.getSessionTree>>,
  sessionId: string
) {
  const target = extractSessionTreeNode(rows, sessionId);
  if (!target) {
    return [];
  }
  return flattenSessionTree([target]).filter(
    (node) => node.session.sessionId !== sessionId
  );
}

/** 从树接口返回的扁平列表里取指定节点，保留它的直接 children。 */
export function extractSessionTreeNode(
  rows: Awaited<ReturnType<typeof conversationHistoryApi.getSessionTree>>,
  sessionId: string
): SessionTreeNode | null {
  const { roots } = buildSessionTree(rows);
  return flattenSessionTree(roots).find(
    (node) => node.session.sessionId === sessionId
  ) ?? null;
}

export function useSessionTree(revision = 0) {
  const [expandedIds, setExpandedIds] = useState<Set<string>>(new Set());
  const expandedIdsRef = useRef<Set<string>>(new Set());
  const [treeByNode, setTreeByNode] = useState<
    Record<string, SessionTreeNode | null>
  >({});
  const [loadingIds, setLoadingIds] = useState<Set<string>>(new Set());
  const requestVersionByNodeRef = useRef<Record<string, number>>({});

  const loadChildren = useCallback((sessionId: string) => {
    const requestVersion =
      (requestVersionByNodeRef.current[sessionId] || 0) + 1;
    requestVersionByNodeRef.current[sessionId] = requestVersion;
    setLoadingIds((prev) => new Set(prev).add(sessionId));
    return conversationHistoryApi
      .getSessionTree(sessionId)
      .then((rows) => {
        if (requestVersionByNodeRef.current[sessionId] !== requestVersion) {
          return;
        }
        const node = extractSessionTreeNode(rows, sessionId) ?? (() => {
          const row = rows.find((item) => item.sessionId === sessionId);
          return row ? { session: row, children: [], depth: 0 } : null;
        })();
        setTreeByNode((prev) => ({
          ...prev,
          [sessionId]: node
        }));
      })
      .catch((error) => {
        if (requestVersionByNodeRef.current[sessionId] !== requestVersion) {
          return;
        }
        console.error("加载子会话失败", error);
        setTreeByNode((prev) => ({
          ...prev,
          [sessionId]: null
        }));
      })
      .finally(() => {
        if (requestVersionByNodeRef.current[sessionId] === requestVersion) {
          setLoadingIds((prev) => {
            const next = new Set(prev);
            next.delete(sessionId);
            return next;
          });
        }
      });
  }, []);

  const toggle = useCallback((sessionId: string) => {
    const { next, expanding } = toggleExpandedSessionId(expandedIdsRef.current, sessionId);
    expandedIdsRef.current = next;
    setExpandedIds(next);
    if (!expanding) {
      return;
    }

    void loadChildren(sessionId);
  }, [loadChildren]);

  useEffect(() => {
    if (revision <= 0) {
      return;
    }
    // 会话刚结束或主动刷新时，已展开的树必须重新拉取；否则新子会话要等整页刷新。
    expandedIdsRef.current.forEach((sessionId) => {
      void loadChildren(sessionId);
    });
  }, [loadChildren, revision]);

  return {
    // 原始状态集合供行 memo 比较：展开中的行靠它们感知后代变化，
    // 折叠行忽略，避免树状态变化拖全表重渲染。
    expandedIds,
    loadingIds,
    treeByNode,
    isExpanded: (sessionId: string) => expandedIds.has(sessionId),
    isLoading: (sessionId: string) => loadingIds.has(sessionId),
    childrenOf: (sessionId: string): SessionTreeNode[] =>
      treeByNode[sessionId]?.children ?? [],
    toggle,
  };
}

export type SessionTreeApi = ReturnType<typeof useSessionTree>;
