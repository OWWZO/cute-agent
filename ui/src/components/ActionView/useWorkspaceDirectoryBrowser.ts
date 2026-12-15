import { useCallback, useEffect, useMemo, useRef, useState } from "react";

import { subscribeSessionNotice } from "@/conversation/data/sessionNoticeBus";
import {
  agentWorkspaceApi,
  toChatWorkspaceFile,
  type WorkspaceFileEntry,
} from "@/services/agentWorkspace";
import { normalizeRelativePath } from "@/utils/taskArtifacts";
import type { PanelItemType } from "@/components/ActionPanel";
import {
  type WorkspaceFileItem,
  type WorkspaceTreeNode,
} from "./workspaceFiles";

const DIRECTORY_LAYER_LIMIT = 500;
const MAX_STAT_PATHS_PER_EVENT = 20;
const WORKSPACE_REFRESH_DEBOUNCE_MS = 120;

export type WorkspaceDirectoryViewState = {
  status: "loading" | "loaded" | "error";
  truncated: boolean;
  total: number;
  error: string | null;
};

type DirectoryLayer = WorkspaceDirectoryViewState & {
  path: string;
  entries: WorkspaceFileEntry[];
};

function normalizeDirectoryPath(path?: string | null): string {
  return normalizeRelativePath(path);
}

function parentDirectory(path: string): string {
  const index = path.lastIndexOf("/");
  return index > 0 ? path.slice(0, index) : "";
}

function toWorkspaceFileItem(entry: WorkspaceFileEntry): WorkspaceFileItem {
  const file = toChatWorkspaceFile(entry);
  return {
    ...file,
    task: { messageType: "file" } as PanelItemType,
  };
}

function compareDirectoryNodes(
  left: WorkspaceTreeNode,
  right: WorkspaceTreeNode
): number {
  if (left.kind !== right.kind) {
    return left.kind === "dir" ? -1 : 1;
  }
  return left.name.localeCompare(right.name, "zh");
}

function buildDirectoryNodes(
  layers: Map<string, DirectoryLayer>
): WorkspaceTreeNode[] {
  const visited = new Set<string>();
  const build = (directoryPath: string): WorkspaceTreeNode[] => {
    if (visited.has(directoryPath)) {
      return [];
    }
    visited.add(directoryPath);
    const layer = layers.get(directoryPath);
    if (!layer) {
      return [];
    }
    const nodes: WorkspaceTreeNode[] = [];
    for (const entry of layer.entries) {
      const relativePath =
        normalizeRelativePath(entry.relativePath) || entry.relativePath;
      if (!relativePath) {
        continue;
      }
      if (entry.directory) {
        const children = build(relativePath);
        nodes.push({
          kind: "dir",
          name: entry.name || relativePath.split("/").pop() || relativePath,
          path: relativePath,
          size: children.reduce((sum, child) => sum + child.size, 0),
          children,
        });
        continue;
      }
      const file = toWorkspaceFileItem(entry);
      nodes.push({
        kind: "file",
        name: file.name || relativePath.split("/").pop() || relativePath,
        path: relativePath,
        size: file.size || 0,
        file,
      });
    }
    return nodes.sort(compareDirectoryNodes);
  };
  return build("");
}

function errorMessage(cause: unknown, fallback: string): string {
  return cause instanceof Error && cause.message ? cause.message : fallback;
}

export function useWorkspaceDirectoryBrowser(params: {
  sessionId?: string;
  enabled?: boolean;
}) {
  const sessionId = params.sessionId?.trim() || "";
  const enabled = params.enabled !== false;

  const sessionIdRef = useRef(sessionId);
  const enabledRef = useRef(enabled);
  const epochRef = useRef(0);
  const requestTokenRef = useRef(0);
  const requestTokensRef = useRef(new Map<string, number>());
  const layersRef = useRef(new Map<string, DirectoryLayer>());
  const inflightRef = useRef(new Map<string, Promise<void>>());
  const pendingPathsRef = useRef(new Set<string>());
  const refreshAllRef = useRef(false);
  const refreshTimerRef = useRef<number | undefined>(undefined);
  const dirtyRef = useRef(false);
  const [layers, setLayers] = useState(new Map<string, DirectoryLayer>());

  const updateLayer = useCallback((layer: DirectoryLayer) => {
    const next = new Map(layersRef.current);
    next.set(layer.path, layer);
    layersRef.current = next;
    setLayers(next);
  }, []);

  const ensureDirectory = useCallback(
    (rawPath = "", force = false): Promise<void> => {
      const currentSessionId = sessionIdRef.current;
      if (!currentSessionId) {
        return Promise.resolve();
      }
      const path = normalizeDirectoryPath(rawPath);
      const existing = layersRef.current.get(path);
      if (!force && existing?.status === "loaded") {
        return Promise.resolve();
      }
      if (!force) {
        const pending = inflightRef.current.get(path);
        if (pending) {
          return pending;
        }
      }

      const requestEpoch = epochRef.current;
      const requestToken = ++requestTokenRef.current;
      requestTokensRef.current.set(path, requestToken);
      const previousEntries = existing?.entries ?? [];
      const previousTruncated = existing?.truncated ?? false;
      const previousTotal = existing?.total ?? 0;

      updateLayer({
        path,
        status: "loading",
        entries: previousEntries,
        truncated: previousTruncated,
        total: previousTotal,
        error: null,
      });

      const request = agentWorkspaceApi
        .listFiles(currentSessionId, {
          path: path || undefined,
          maxDepth: 1,
          includeDirectories: true,
          limit: DIRECTORY_LAYER_LIMIT,
        })
        .then((tree) => {
          if (
            sessionIdRef.current !== currentSessionId ||
            epochRef.current !== requestEpoch ||
            requestTokensRef.current.get(path) !== requestToken
          ) {
            return;
          }
          const entries = Array.isArray(tree?.files) ? tree.files : [];
          updateLayer({
            path,
            status: "loaded",
            entries,
            truncated: Boolean(tree?.truncated),
            total: Number.isFinite(tree?.total) ? tree.total : entries.length,
            error: null,
          });
        })
        .catch((cause) => {
          if (
            sessionIdRef.current !== currentSessionId ||
            epochRef.current !== requestEpoch ||
            requestTokensRef.current.get(path) !== requestToken
          ) {
            return;
          }
          updateLayer({
            path,
            status: "error",
            entries: previousEntries,
            truncated: previousTruncated,
            total: previousTotal,
            error: errorMessage(cause, "目录加载失败"),
          });
        })
        .finally(() => {
          if (inflightRef.current.get(path) === request) {
            inflightRef.current.delete(path);
          }
        });
      inflightRef.current.set(path, request);
      return request;
    },
    [updateLayer]
  );

  const refreshLoadedDirectories = useCallback(async () => {
    const paths = [...layersRef.current.keys()];
    if (!paths.length) {
      if (enabledRef.current) {
        await ensureDirectory("", true);
      }
      return;
    }
    await Promise.all(paths.map((path) => ensureDirectory(path, true)));
  }, [ensureDirectory]);

  const refreshChangedPaths = useCallback(
    async (rawPaths: string[]) => {
      const currentSessionId = sessionIdRef.current;
      if (!currentSessionId) {
        return;
      }
      const paths = [
        ...new Set(
          rawPaths
            .map((path) => normalizeRelativePath(path))
            .filter(Boolean)
        ),
      ];
      if (!paths.length || paths.length > MAX_STAT_PATHS_PER_EVENT) {
        await refreshLoadedDirectories();
        return;
      }

      const grouped = new Map<string, string[]>();
      for (const path of paths) {
        const parent = parentDirectory(path);
        if (!layersRef.current.has(parent)) {
          continue;
        }
        const group = grouped.get(parent) || [];
        group.push(path);
        grouped.set(parent, group);
      }
      if (!grouped.size) {
        return;
      }

      const requestEpoch = epochRef.current;
      for (const [parent, changedPaths] of grouped) {
        const layer = layersRef.current.get(parent);
        if (!layer) {
          continue;
        }
        let nextEntries = [...layer.entries];
        let shouldReloadLayer = false;
        for (const path of changedPaths) {
          try {
            const entry = await agentWorkspaceApi.statFile(
              currentSessionId,
              path
            );
            if (
              sessionIdRef.current !== currentSessionId ||
              epochRef.current !== requestEpoch
            ) {
              return;
            }
            if (!entry || entry.directory) {
              shouldReloadLayer = true;
              break;
            }
            const index = nextEntries.findIndex(
              (item) => normalizeRelativePath(item.relativePath) === path
            );
            if (index >= 0) {
              nextEntries[index] = entry;
            } else {
              nextEntries = [...nextEntries, entry];
            }
          } catch {
            // stat 失败可能是文件被删除，也可能是短暂网络错误；只重读
            // 当前父目录这一层，绝不退回整棵工作区扫描。
            shouldReloadLayer = true;
            break;
          }
        }
        if (shouldReloadLayer) {
          await ensureDirectory(parent, true);
          continue;
        }
        updateLayer({
          path: parent,
          status: "loaded",
          entries: nextEntries,
          truncated: layer.truncated,
          total: nextEntries.length,
          error: null,
        });
      }
    },
    [ensureDirectory, refreshLoadedDirectories, updateLayer]
  );

  const scheduleWorkspaceRefresh = useCallback(
    (paths: string[]) => {
      if (!enabledRef.current) {
        dirtyRef.current = true;
        return;
      }
      if (!paths.length) {
        refreshAllRef.current = true;
      } else {
        for (const path of paths) {
          const normalized = normalizeRelativePath(path);
          if (normalized) {
            pendingPathsRef.current.add(normalized);
          }
        }
      }
      if (refreshTimerRef.current !== undefined) {
        window.clearTimeout(refreshTimerRef.current);
      }
      refreshTimerRef.current = window.setTimeout(() => {
        refreshTimerRef.current = undefined;
        const refreshAll = refreshAllRef.current;
        const pending = [...pendingPathsRef.current];
        refreshAllRef.current = false;
        pendingPathsRef.current.clear();
        if (!enabledRef.current) {
          dirtyRef.current = true;
          return;
        }
        if (refreshAll || pending.length > MAX_STAT_PATHS_PER_EVENT) {
          void refreshLoadedDirectories();
        } else if (pending.length) {
          void refreshChangedPaths(pending);
        }
      }, WORKSPACE_REFRESH_DEBOUNCE_MS);
    },
    [refreshChangedPaths, refreshLoadedDirectories]
  );

  useEffect(() => {
    sessionIdRef.current = sessionId;
    epochRef.current += 1;
    requestTokensRef.current.clear();
    layersRef.current = new Map();
    inflightRef.current.clear();
    pendingPathsRef.current.clear();
    refreshAllRef.current = false;
    dirtyRef.current = false;
    if (refreshTimerRef.current !== undefined) {
      window.clearTimeout(refreshTimerRef.current);
      refreshTimerRef.current = undefined;
    }
    setLayers(new Map());
  }, [sessionId]);

  useEffect(() => {
    enabledRef.current = enabled;
    if (!enabled || !sessionId) {
      return;
    }
    if (!layersRef.current.has("")) {
      void ensureDirectory("", false);
      return;
    }
    if (dirtyRef.current) {
      dirtyRef.current = false;
      void refreshLoadedDirectories();
    }
  }, [
    enabled,
    ensureDirectory,
    refreshLoadedDirectories,
    sessionId,
  ]);

  useEffect(() => {
    if (!sessionId) {
      return;
    }
    return subscribeSessionNotice(sessionId, (notice) => {
      if (notice.kind !== "workspace.changed") {
        return;
      }
      const paths = Array.isArray(notice.payload.paths)
        ? notice.payload.paths
            .map((path) => String(path || "").trim())
            .filter(Boolean)
        : [];
      scheduleWorkspaceRefresh(paths);
    });
  }, [scheduleWorkspaceRefresh, sessionId]);

  useEffect(() => {
    return () => {
      if (refreshTimerRef.current !== undefined) {
        window.clearTimeout(refreshTimerRef.current);
        refreshTimerRef.current = undefined;
      }
    };
  }, []);

  const nodes = useMemo(() => buildDirectoryNodes(layers), [layers]);
  const directoryStates = useMemo(() => {
    const states = new Map<string, WorkspaceDirectoryViewState>();
    layers.forEach((layer, path) => {
      if (!path) {
        return;
      }
      states.set(path, {
        status: layer.status,
        truncated: layer.truncated,
        total: layer.total,
        error: layer.error,
      });
    });
    return states;
  }, [layers]);

  const rootLayer = layers.get("");
  return {
    nodes,
    directoryStates,
    rootLoading: rootLayer?.status === "loading",
    rootLoaded: rootLayer?.status === "loaded",
    rootError: rootLayer?.status === "error" ? rootLayer.error : null,
    rootTruncated: rootLayer?.truncated ?? false,
    rootTotal: rootLayer?.total ?? 0,
    ensureDirectory,
    refreshDirectory: (path = "") => ensureDirectory(path, true),
    refreshLoadedDirectories,
  };
}
