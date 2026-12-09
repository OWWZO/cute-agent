import { useCallback, useEffect, useRef, useState } from "react";
import { conversationHistoryApi } from "@/services/agentConversation";
import { mergeWorkspaceFiles } from "@/utils/chat/workspaceFileEvents";
import { normalizeSessionArtifactFiles } from "@/utils/taskArtifacts";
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
  /** 文件事件只做即时合并；随后按根会话树对账一次权威清单。 */
  const sessionWorkspaceFilesSyncTimersRef = useRef<Map<string, number>>(
    new Map()
  );
  const sessionWorkspaceFileRequestsRef = useRef<
    Map<string, Promise<CHAT.TFile[]>>
  >(new Map());
  const [sessionWorkspaceFilesState, setSessionWorkspaceFilesState] = useState<{
    sessionId: string;
    files: CHAT.TFile[];
  }>({
    sessionId: "",
    files: [],
  });

  const loadSessionWorkspaceFiles = useCallback((sessionId: string, force = false) => {
    const normalizedSessionId = sessionId?.trim();
    if (!normalizedSessionId) {
      return Promise.resolve([] as CHAT.TFile[]);
    }

    return loadCachedSessionFiles<CHAT.TFile[]>(
      normalizedSessionId,
      sessionWorkspaceFilesCacheRef.current,
      sessionWorkspaceFileRequestsRef.current,
      async (id) => {
        const files = await conversationHistoryApi.getSessionFiles(id);
        return mergeWorkspaceFiles(
          sessionWorkspaceFilesCacheRef.current.get(id) || [],
          normalizeSessionArtifactFiles(files, id)
        );
      },
      force
    )
      .then((files) => {
        if (currentSessionIdRef.current === normalizedSessionId) {
          setSessionWorkspaceFilesState({
            sessionId: normalizedSessionId,
            files,
          });
        }
        return files;
      })
      .catch((error) => {
        console.error(
          `加载会话文件清单失败 (sessionId=${normalizedSessionId})`,
          error
        );
        return [] as CHAT.TFile[];
      });
  }, []);

  const scheduleSessionWorkspaceFilesSync = useCallback(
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
      }, 250);
      sessionWorkspaceFilesSyncTimersRef.current.set(normalizedSessionId, timer);
    },
    [loadSessionWorkspaceFiles]
  );

  const applyLiveWorkspaceFiles = useCallback(
    (sessionId: string, files: CHAT.TFile[]) => {
      const normalizedSessionId = sessionId?.trim();
      if (!normalizedSessionId || !files.length) {
        return;
      }
      const existing =
        sessionWorkspaceFilesCacheRef.current.get(normalizedSessionId) || [];
      const next = mergeWorkspaceFiles(existing, files);
      if (next === existing) {
        return;
      }
      sessionWorkspaceFilesCacheRef.current.set(normalizedSessionId, next);
      if (currentSessionIdRef.current === normalizedSessionId) {
        setSessionWorkspaceFilesState({
          sessionId: normalizedSessionId,
          files: next,
        });
      }
      // 子 Agent / 后台 Agent 的文件事件可能只带来增量元数据；用根会话树
      // 的权威清单再做一次对账，避免漏帧或事件载荷不完整导致左侧列表缺文件。
      scheduleSessionWorkspaceFilesSync(normalizedSessionId);
    },
    [scheduleSessionWorkspaceFilesSync]
  );

  useEffect(() => {
    setSessionWorkspaceFilesState({
      sessionId: currentSessionId,
      files: sessionWorkspaceFilesCacheRef.current.get(currentSessionId) || [],
    });
  }, [currentSessionId]);

  useEffect(() => {
    const timers = sessionWorkspaceFilesSyncTimersRef.current;
    return () => {
      timers.forEach((timer) => window.clearTimeout(timer));
      timers.clear();
    };
  }, []);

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
    setSessionWorkspaceFilesState({ sessionId, files: [] });
  }, []);

  const visibleSessionWorkspaceFiles =
    sessionWorkspaceFilesState.sessionId === currentSessionId
      ? sessionWorkspaceFilesState.files
      : [];

  return {
    loadSessionWorkspaceFiles,
    applyLiveWorkspaceFiles,
    ensureCurrentSessionWorkspaceFiles,
    syncSessionWorkspaceFiles,
    clearSessionWorkspaceFiles,
    visibleSessionWorkspaceFiles,
  };
}
