import { useCallback, useEffect, useRef, useState } from "react";
import {
  agentWorkspaceApi,
  toChatWorkspaceFile,
} from "@/services/agentWorkspace";
import { subscribeSessionNotice } from "@/conversation/data/sessionNoticeBus";
import { loadCachedSessionFiles } from "./sessionWorkspaceFiles";

export function useSessionWorkspaceFiles(params: {
  currentSessionId: string;
  hasContent: boolean;
}) {
  const { currentSessionId, hasContent } = params;
  const currentSessionIdRef = useRef(currentSessionId);
  currentSessionIdRef.current = currentSessionId;

  const sessionWorkspaceFilesCacheRef = useRef<Map<string, CHAT.TFile[]>>(
    new Map()
  );
  /** 文件事件只是“workspace 变了”的失效信号；合并短时间内的多次事件。 */
  const sessionWorkspaceFilesSyncTimersRef = useRef<Map<string, number>>(
    new Map()
  );
  const sessionWorkspaceFileRequestsRef = useRef<
    Map<string, Promise<CHAT.TFile[]>>
  >(new Map());
  const sessionWorkspaceFilesVersionRef = useRef<Map<string, number>>(
    new Map()
  );
  const [sessionWorkspaceFilesState, setSessionWorkspaceFilesState] = useState<{
    sessionId: string;
    files: CHAT.TFile[];
    /** 该会话是否已经拿到过 workspace 清单；空数组只有 loaded=true 才是“真的没有文件”。 */
    loaded: boolean;
  }>({
    sessionId: "",
    files: [],
    loaded: false,
  });

  const loadSessionWorkspaceFiles = useCallback((sessionId: string, force = false) => {
    const normalizedSessionId = sessionId?.trim();
    if (!normalizedSessionId) {
      return Promise.resolve([] as CHAT.TFile[]);
    }
    const version =
      (sessionWorkspaceFilesVersionRef.current.get(normalizedSessionId) || 0) + 1;
    sessionWorkspaceFilesVersionRef.current.set(normalizedSessionId, version);

    return loadCachedSessionFiles<CHAT.TFile[]>(
      normalizedSessionId,
      sessionWorkspaceFilesCacheRef.current,
      sessionWorkspaceFileRequestsRef.current,
      async (id) => {
        const tree = await agentWorkspaceApi.listFiles(id);
        return (tree?.files || [])
          .filter((entry) => !entry.directory)
          .map(toChatWorkspaceFile);
      },
      force
    )
      .then((files) => {
        if (
          currentSessionIdRef.current === normalizedSessionId &&
          sessionWorkspaceFilesVersionRef.current.get(normalizedSessionId) === version
        ) {
          setSessionWorkspaceFilesState({
            sessionId: normalizedSessionId,
            files,
            loaded: true,
          });
        }
        return files;
      })
      .catch((error) => {
        console.error(
          `加载会话文件清单失败 (sessionId=${normalizedSessionId})`,
          error
        );
        return (
          sessionWorkspaceFilesCacheRef.current.get(normalizedSessionId) || []
        );
      });
  }, []);

  const scheduleSessionWorkspaceFilesRefresh = useCallback(
    (sessionId: string) => {
      const normalizedSessionId = sessionId.trim();
      if (!normalizedSessionId) {
        return;
      }
      const pending =
        sessionWorkspaceFilesSyncTimersRef.current.get(normalizedSessionId);
      if (pending !== undefined) {
        window.clearTimeout(pending);
      }
      const timer = window.setTimeout(() => {
        sessionWorkspaceFilesSyncTimersRef.current.delete(normalizedSessionId);
        void loadSessionWorkspaceFiles(normalizedSessionId, true);
      }, 120);
      sessionWorkspaceFilesSyncTimersRef.current.set(normalizedSessionId, timer);
    },
    [loadSessionWorkspaceFiles]
  );

  const applyLiveWorkspaceFiles = useCallback(
    (sessionId: string) => {
      const normalizedSessionId = sessionId?.trim();
      if (!normalizedSessionId) {
        return;
      }
      // 事件载荷不是文件真相：不把它直接拼进列表，而是重新读取 workspace 树。
      // 这样主 Agent / 子 Agent / 后台 Agent 的写入都走同一条事实链。
      scheduleSessionWorkspaceFilesRefresh(normalizedSessionId);
    },
    [scheduleSessionWorkspaceFilesRefresh]
  );

  useEffect(() => {
    const cached = sessionWorkspaceFilesCacheRef.current.get(currentSessionId);
    setSessionWorkspaceFilesState({
      sessionId: currentSessionId,
      files: cached || [],
      loaded: Boolean(cached),
    });
  }, [currentSessionId]);

  useEffect(() => {
    const timers = sessionWorkspaceFilesSyncTimersRef.current;
    return () => {
      timers.forEach((timer) => window.clearTimeout(timer));
      timers.clear();
    };
  }, []);

  /**
   * 工作区文件树只认 canonical 流的失效通知：主 Agent、子 Agent、后台
   * Agent 写文件都会冒泡到同一棵 workspace，不依赖某一条会话流是否打开。
   */
  useEffect(() => {
    if (!currentSessionId) {
      return;
    }
    return subscribeSessionNotice(currentSessionId, (notice) => {
      if (notice.kind !== "workspace.changed") {
        return;
      }
      scheduleSessionWorkspaceFilesRefresh(currentSessionId);
    });
  }, [currentSessionId, scheduleSessionWorkspaceFilesRefresh]);

  const ensureCurrentSessionWorkspaceFiles = useCallback((force = false) => {
    if (!hasContent) {
      return Promise.resolve([] as CHAT.TFile[]);
    }
    return loadSessionWorkspaceFiles(currentSessionId, force);
  }, [
    currentSessionId,
    hasContent,
    loadSessionWorkspaceFiles,
  ]);

  const syncSessionWorkspaceFiles = useCallback(
    (sessionId: string) => {
      void loadSessionWorkspaceFiles(sessionId, true);
    },
    [loadSessionWorkspaceFiles]
  );

  const clearSessionWorkspaceFiles = useCallback((sessionId: string) => {
    sessionWorkspaceFilesCacheRef.current.delete(sessionId);
    sessionWorkspaceFileRequestsRef.current.delete(sessionId);
    sessionWorkspaceFilesVersionRef.current.set(
      sessionId,
      (sessionWorkspaceFilesVersionRef.current.get(sessionId) || 0) + 1
    );
    setSessionWorkspaceFilesState({ sessionId, files: [], loaded: true });
  }, []);

  const visibleSessionWorkspaceFiles =
    sessionWorkspaceFilesState.sessionId === currentSessionId
      ? sessionWorkspaceFilesState.files
      : [];
  const visibleSessionWorkspaceFilesLoaded =
    sessionWorkspaceFilesState.sessionId === currentSessionId &&
    sessionWorkspaceFilesState.loaded;

  return {
    loadSessionWorkspaceFiles,
    applyLiveWorkspaceFiles,
    ensureCurrentSessionWorkspaceFiles,
    syncSessionWorkspaceFiles,
    clearSessionWorkspaceFiles,
    visibleSessionWorkspaceFiles,
    visibleSessionWorkspaceFilesLoaded,
  };
}
