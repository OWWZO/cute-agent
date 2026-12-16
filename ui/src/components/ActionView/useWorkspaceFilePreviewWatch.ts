import { useCallback, useEffect, useRef, useState } from "react";

import { subscribeSessionNotice } from "@/conversation/data/sessionNoticeBus";
import { subscribeSessionSnapshot } from "@/conversation/data/sessionSnapshotBus";
import {
  normalizeWatchPath,
  parentWatchDirectory,
  readWorkspaceWatchNotice,
} from "@/conversation/data/workspaceFileWatch";
import { agentWorkspaceApi } from "@/services/agentWorkspace";

const PREVIEW_RELOAD_DEBOUNCE_MS = 120;

export function useWorkspaceFilePreviewWatch(params: {
  sessionId?: string;
  relativePath?: string;
  enabled?: boolean;
  onFileChanged: (info: { invalidated: boolean }) => void;
}) {
  const sessionId = params.sessionId?.trim() || "";
  const relativePath = normalizeWatchPath(params.relativePath);
  const directoryPath = parentWatchDirectory(relativePath);
  const enabled = params.enabled !== false && Boolean(sessionId) && Boolean(relativePath);
  const watchIdRef = useRef<string | null>(null);
  const generationRef = useRef(0);
  const debounceTimerRef = useRef<number | undefined>(undefined);
  const onFileChangedRef = useRef(params.onFileChanged);
  const [resyncVersion, setResyncVersion] = useState(0);
  onFileChangedRef.current = params.onFileChanged;

  const scheduleReload = useCallback((invalidated: boolean) => {
    if (debounceTimerRef.current !== undefined) {
      window.clearTimeout(debounceTimerRef.current);
    }
    debounceTimerRef.current = window.setTimeout(() => {
      debounceTimerRef.current = undefined;
      onFileChangedRef.current({ invalidated });
    }, PREVIEW_RELOAD_DEBOUNCE_MS);
  }, []);

  useEffect(() => {
    if (!enabled) {
      return;
    }
    const generation = ++generationRef.current;
    let disposed = false;
    void agentWorkspaceApi
      .watchDirectory(sessionId, {
        path: directoryPath || undefined,
        recursive: false,
      })
      .then((registration) => {
        if (
          disposed ||
          generation !== generationRef.current ||
          !registration?.watchId
        ) {
          if (registration?.watchId) {
            void agentWorkspaceApi
              .unwatchDirectory(registration.watchId)
              .catch(() => undefined);
          }
          return;
        }
        watchIdRef.current = registration.watchId;
      })
      .catch((error) => {
        console.warn("预览文件监听注册失败", { sessionId, directoryPath }, error);
      });
    return () => {
      disposed = true;
      generationRef.current += 1;
      const watchId = watchIdRef.current;
      watchIdRef.current = null;
      if (watchId) {
        void agentWorkspaceApi.unwatchDirectory(watchId).catch(() => undefined);
      }
    };
  }, [directoryPath, enabled, resyncVersion, sessionId]);

  useEffect(() => {
    if (!enabled) {
      return;
    }
    return subscribeSessionNotice(sessionId, (notice) => {
      const event = readWorkspaceWatchNotice(notice);
      if (!event) {
        return;
      }
      if (event.watchId) {
        if (event.watchId !== watchIdRef.current) {
          return;
        }
      } else if (event.dirPath !== directoryPath) {
        return;
      }
      if (
        event.changedPath &&
        event.changedPath !== relativePath
      ) {
        return;
      }
      scheduleReload(event.invalidated || event.resync);
    });
  }, [directoryPath, enabled, relativePath, scheduleReload, sessionId]);

  useEffect(() => {
    if (!enabled) {
      return;
    }
    return subscribeSessionSnapshot(sessionId, () => {
      setResyncVersion((value) => value + 1);
      scheduleReload(true);
    });
  }, [enabled, scheduleReload, sessionId]);

  useEffect(() => {
    return () => {
      if (debounceTimerRef.current !== undefined) {
        window.clearTimeout(debounceTimerRef.current);
        debounceTimerRef.current = undefined;
      }
    };
  }, []);
}
