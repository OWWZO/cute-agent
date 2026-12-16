import { useCallback, useEffect, useMemo, useRef } from "react";

import { subscribeSessionNotice } from "@/conversation/data/sessionNoticeBus";
import { subscribeSessionSnapshot } from "@/conversation/data/sessionSnapshotBus";
import {
  normalizeWatchPath,
  readWorkspaceWatchNotice,
} from "@/conversation/data/workspaceFileWatch";
import { agentWorkspaceApi } from "@/services/agentWorkspace";

type WatchRegistration = {
  watchId: string;
  sessionId: string;
};

export function useWorkspaceFileTreeWatchers(params: {
  sessionId?: string;
  watchedDirectoryPaths: ReadonlySet<string>;
  enabled?: boolean;
  onDirectoryChange: (dirPath: string) => void;
  onResync?: () => void;
}) {
  const sessionId = params.sessionId?.trim() || "";
  const enabled = params.enabled !== false;
  const registrationsRef = useRef(new Map<string, WatchRegistration>());
  const generationRef = useRef(0);
  const activeSessionRef = useRef("");
  const sessionIdRef = useRef(sessionId);
  const enabledRef = useRef(enabled);
  const watchedSetRef = useRef<Set<string>>(new Set());
  const onDirectoryChangeRef = useRef(params.onDirectoryChange);
  const onResyncRef = useRef(params.onResync);

  const watchedKey = useMemo(
    () =>
      JSON.stringify(
        [...params.watchedDirectoryPaths].map(normalizeWatchPath).sort()
      ),
    [params.watchedDirectoryPaths]
  );
  const watchedSet = useMemo(
    () => new Set(JSON.parse(watchedKey) as string[]),
    [watchedKey]
  );

  sessionIdRef.current = sessionId;
  enabledRef.current = enabled;
  watchedSetRef.current = watchedSet;
  onDirectoryChangeRef.current = params.onDirectoryChange;
  onResyncRef.current = params.onResync;

  const unwatchAll = useCallback(() => {
    const current = [...registrationsRef.current.values()];
    registrationsRef.current.clear();
    for (const registration of current) {
      void agentWorkspaceApi
        .unwatchDirectory(registration.watchId)
        .catch(() => undefined);
    }
  }, []);

  const registerOne = useCallback(
    async (path: string, generation: number) => {
      const currentSessionId = sessionIdRef.current;
      if (!currentSessionId || !enabledRef.current) {
        return;
      }
      if (registrationsRef.current.has(path)) {
        return;
      }
      try {
        const registration = await agentWorkspaceApi.watchDirectory(
          currentSessionId,
          { path: path || undefined, recursive: false }
        );
        const stillWanted =
          generation === generationRef.current &&
          sessionIdRef.current === currentSessionId &&
          enabledRef.current &&
          watchedSetRef.current.has(path);
        if (!stillWanted || !registration?.watchId) {
          if (registration?.watchId) {
            void agentWorkspaceApi
              .unwatchDirectory(registration.watchId)
              .catch(() => undefined);
          }
          return;
        }
        registrationsRef.current.set(path, {
          watchId: registration.watchId,
          sessionId: currentSessionId,
        });
      } catch (error) {
        console.warn("工作区目录监听注册失败", { sessionId: currentSessionId, path }, error);
      }
    },
    []
  );

  const reconcile = useCallback(() => {
    const currentSessionId = sessionIdRef.current;
    if (!currentSessionId || !enabledRef.current) {
      unwatchAll();
      return;
    }
    const desired = watchedSetRef.current;
    for (const [path, registration] of [...registrationsRef.current]) {
      if (
        registration.sessionId !== currentSessionId ||
        !desired.has(path)
      ) {
        registrationsRef.current.delete(path);
        void agentWorkspaceApi
          .unwatchDirectory(registration.watchId)
          .catch(() => undefined);
      }
    }
    const generation = generationRef.current;
    for (const path of desired) {
      if (!registrationsRef.current.has(path)) {
        void registerOne(path, generation);
      }
    }
  }, [registerOne, unwatchAll]);

  useEffect(() => {
    const previousSessionId = activeSessionRef.current;
    activeSessionRef.current = sessionId;
    sessionIdRef.current = sessionId;
    enabledRef.current = enabled;
    if (previousSessionId && previousSessionId !== sessionId) {
      generationRef.current += 1;
      unwatchAll();
    }
    if (!sessionId || !enabled) {
      generationRef.current += 1;
      unwatchAll();
      return;
    }
    reconcile();
  }, [enabled, reconcile, sessionId, unwatchAll, watchedKey]);

  useEffect(() => {
    if (!sessionId || !enabled) {
      return;
    }
    return subscribeSessionNotice(sessionId, (notice) => {
      const event = readWorkspaceWatchNotice(notice);
      if (!event) {
        return;
      }
      const registrations = [...registrationsRef.current.values()];
      const owned = event.watchId
        ? registrations.some((item) => item.watchId === event.watchId)
        : registrationsRef.current.has(event.dirPath);
      if (!owned) {
        return;
      }
      if (event.resync) {
        onResyncRef.current?.();
        return;
      }
      onDirectoryChangeRef.current(event.dirPath);
    });
  }, [enabled, sessionId]);

  useEffect(() => {
    if (!sessionId || !enabled) {
      return;
    }
    return subscribeSessionSnapshot(sessionId, () => {
      generationRef.current += 1;
      unwatchAll();
      reconcile();
      onResyncRef.current?.();
    });
  }, [enabled, reconcile, sessionId, unwatchAll]);

  useEffect(() => {
    return () => {
      generationRef.current += 1;
      unwatchAll();
    };
  }, [unwatchAll]);
}
