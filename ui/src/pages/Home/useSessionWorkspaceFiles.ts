import { useCallback, useEffect, useRef, useState } from "react";
import {
  agentWorkspaceApi,
  toChatWorkspaceFile,
} from "@/services/agentWorkspace";
import { loadCachedSessionFiles } from "./sessionWorkspaceFiles";

/**
 * 会话文件清单（拉取式，阶段5）：只在打开/切换/显式同步时拉取，
 * 不再靠 workspace.watch 事件 + 防抖 stat 合并维护清单——文件
 * 变化由文件面板的 home_version 探针感知，工具产物走工具结果
 * artifacts 主通道。清单只作工具卡与文件身份的匹配目录。
 */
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

  useEffect(() => {
    const cached = sessionWorkspaceFilesCacheRef.current.get(currentSessionId);
    setSessionWorkspaceFilesState({
      sessionId: currentSessionId,
      files: cached || [],
      loaded: Boolean(cached),
    });
  }, [currentSessionId]);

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
      const normalizedSessionId = sessionId?.trim();
      if (!normalizedSessionId) {
        return;
      }
      void loadSessionWorkspaceFiles(normalizedSessionId, true);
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
    ensureCurrentSessionWorkspaceFiles,
    syncSessionWorkspaceFiles,
    clearSessionWorkspaceFiles,
    visibleSessionWorkspaceFiles,
    visibleSessionWorkspaceFilesLoaded,
  };
}
