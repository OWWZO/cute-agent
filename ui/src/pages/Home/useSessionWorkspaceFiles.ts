import { useCallback, useEffect, useRef, useState } from "react";
import {
  agentWorkspaceApi,
  toChatWorkspaceFile,
  type WorkspaceFileEntry,
} from "@/services/agentWorkspace";
import { subscribeSessionNotice } from "@/conversation/data/sessionNoticeBus";
import { workspaceFileKey } from "@/components/ActionView/workspaceFiles";
import { loadCachedSessionFiles } from "./sessionWorkspaceFiles";

const MAX_STAT_PATHS_PER_EVENT = 20;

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
  /** 文件事件按路径合并，避免 Agent 连续写入时每次事件都发一组 stat。 */
  const pendingStatPathsRef = useRef<Map<string, Set<string>>>(new Map());
  const sessionWorkspaceFileStatTimersRef = useRef<Map<string, number>>(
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
      if (
        !sessionWorkspaceFilesCacheRef.current.has(normalizedSessionId) &&
        !sessionWorkspaceFileRequestsRef.current.has(normalizedSessionId)
      ) {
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

  const applyFileStat = useCallback(
    (sessionId: string, entry: WorkspaceFileEntry) => {
      const cached = sessionWorkspaceFilesCacheRef.current.get(sessionId);
      if (!cached) {
        return;
      }
      const nextFile = toChatWorkspaceFile(entry);
      const nextKey = workspaceFileKey(nextFile);
      const next = cached.filter(
        (file) => workspaceFileKey(file) !== nextKey
      );
      next.push({ ...nextFile, url: nextFile.url || "" });
      sessionWorkspaceFilesCacheRef.current.set(sessionId, next);
      sessionWorkspaceFilesVersionRef.current.set(
        sessionId,
        (sessionWorkspaceFilesVersionRef.current.get(sessionId) || 0) + 1
      );
      if (currentSessionIdRef.current === sessionId) {
        setSessionWorkspaceFilesState({
          sessionId,
          files: next,
          loaded: true,
        });
      }
    },
    []
  );

  const refreshLiveFilePaths = useCallback(
    async (sessionId: string, paths: string[]) => {
      if (!sessionWorkspaceFilesCacheRef.current.has(sessionId)) {
        return;
      }
      if (!paths.length || paths.length > MAX_STAT_PATHS_PER_EVENT) {
        scheduleSessionWorkspaceFilesRefresh(sessionId);
        return;
      }
      const results = await Promise.all(
        paths.map(async (path) => {
          try {
            return {
              path,
              entry: await agentWorkspaceApi.statFile(sessionId, path),
            };
          } catch {
            return { path, entry: null };
          }
        })
      );
      let failed = false;
      for (const result of results) {
        if (result.entry) {
          applyFileStat(sessionId, result.entry);
        } else {
          // stat 失败不能等同于“文件已删除”：鉴权过期、网络抖动、服务重启
          // 都会走到这里。回退整树重读，让真正的删除和临时失败都能收敛。
          failed = true;
        }
      }
      if (failed) {
        scheduleSessionWorkspaceFilesRefresh(sessionId);
      }
    },
    [applyFileStat, scheduleSessionWorkspaceFilesRefresh]
  );

  const scheduleLiveFileStats = useCallback(
    (sessionId: string, paths: string[]) => {
      if (!paths.length) {
        scheduleSessionWorkspaceFilesRefresh(sessionId);
        return;
      }
      const pending =
        pendingStatPathsRef.current.get(sessionId) || new Set<string>();
      paths.forEach((path) => pending.add(path));
      pendingStatPathsRef.current.set(sessionId, pending);

      const existing =
        sessionWorkspaceFileStatTimersRef.current.get(sessionId);
      if (existing !== undefined) {
        window.clearTimeout(existing);
      }
      const timer = window.setTimeout(() => {
        sessionWorkspaceFileStatTimersRef.current.delete(sessionId);
        const batch = [...(pendingStatPathsRef.current.get(sessionId) || [])];
        pendingStatPathsRef.current.delete(sessionId);
        void refreshLiveFilePaths(sessionId, batch);
      }, 120);
      sessionWorkspaceFileStatTimersRef.current.set(sessionId, timer);
    },
    [refreshLiveFilePaths, scheduleSessionWorkspaceFilesRefresh]
  );

  const applyLiveWorkspaceFiles = useCallback(
    (sessionId: string, files: CHAT.TFile[] = [], eventPaths: string[] = []) => {
      const normalizedSessionId = sessionId?.trim();
      if (!normalizedSessionId) {
        return;
      }
      if (
        !sessionWorkspaceFilesCacheRef.current.has(normalizedSessionId) &&
        !sessionWorkspaceFileRequestsRef.current.has(normalizedSessionId)
      ) {
        return;
      }
      const paths = [
        ...new Set(
          [
            ...eventPaths,
            ...files.map(
              (file) => file.relativePath || file.originFileName || ""
            ),
          ]
            .map((path) => path.trim())
            .filter(Boolean)
        ),
      ];
      // 有相对路径时只 stat 受影响文件；没有路径时仍重读整棵树，作为漏帧兜底。
      if (paths.length) {
        scheduleLiveFileStats(normalizedSessionId, paths);
      } else {
        scheduleSessionWorkspaceFilesRefresh(normalizedSessionId);
      }
    },
    [scheduleLiveFileStats, scheduleSessionWorkspaceFilesRefresh]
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
    const statTimers = sessionWorkspaceFileStatTimersRef.current;
    return () => {
      timers.forEach((timer) => window.clearTimeout(timer));
      timers.clear();
      statTimers.forEach((timer) => window.clearTimeout(timer));
      statTimers.clear();
      pendingStatPathsRef.current.clear();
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
      const rootSessionId = String(
        notice.payload.rootSessionId || currentSessionId
      ).trim();
      const paths = Array.isArray(notice.payload.paths)
        ? notice.payload.paths
            .map((path) => String(path || "").trim())
            .filter(Boolean)
        : [];
      applyLiveWorkspaceFiles(rootSessionId, [], paths);
    });
  }, [applyLiveWorkspaceFiles, currentSessionId]);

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
      if (!sessionWorkspaceFilesCacheRef.current.has(sessionId)) {
        return;
      }
      void loadSessionWorkspaceFiles(sessionId, true);
    },
    [loadSessionWorkspaceFiles]
  );

  const clearSessionWorkspaceFiles = useCallback((sessionId: string) => {
    sessionWorkspaceFilesCacheRef.current.delete(sessionId);
    sessionWorkspaceFileRequestsRef.current.delete(sessionId);
    pendingStatPathsRef.current.delete(sessionId);
    const statTimer = sessionWorkspaceFileStatTimersRef.current.get(sessionId);
    if (statTimer !== undefined) {
      window.clearTimeout(statTimer);
      sessionWorkspaceFileStatTimersRef.current.delete(sessionId);
    }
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
