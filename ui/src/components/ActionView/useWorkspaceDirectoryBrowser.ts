import { useCallback, useEffect, useMemo, useRef, useState } from "react";

import {
  agentWorkspaceApi,
  toChatWorkspaceFile,
  type WorkspaceFileEntry,
} from "@/services/agentWorkspace";
import { normalizeRelativePath } from "@/utils/taskArtifacts";
import {
  type WorkspaceFileItem,
  type WorkspaceTreeNode,
} from "./workspaceFiles";
import { useWorkspaceFileTreeWatchers } from "./useWorkspaceFileTreeWatchers";

const DIRECTORY_LAYER_LIMIT = 500;
const WATCH_REFRESH_DEBOUNCE_MS = 300;
const WATCH_REFRESH_CONCURRENCY = 2;
const WATCH_REFRESH_FALLBACK_THRESHOLD = 50;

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

type RefreshMode = "initial" | "manual" | "watch";

function normalizeDirectoryPath(path?: string | null): string {
  return normalizeRelativePath(path);
}

function parentDirectory(path: string): string {
  const index = path.lastIndexOf("/");
  return index > 0 ? path.slice(0, index) : "";
}

function toWorkspaceFileItem(entry: WorkspaceFileEntry): WorkspaceFileItem {
  return toChatWorkspaceFile(entry);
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

async function runWithConcurrency(
  paths: string[],
  limit: number,
  worker: (path: string) => Promise<void>
): Promise<void> {
  const queue = [...paths];
  const runners = Array.from(
    { length: Math.min(Math.max(1, limit), Math.max(1, queue.length)) },
    async () => {
      while (queue.length) {
        const path = queue.shift();
        if (path === undefined) {
          return;
        }
        await worker(path);
      }
    }
  );
  await Promise.all(runners);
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
  const refreshBatchVersionRef = useRef(0);
  const requestTokensRef = useRef(new Map<string, number>());
  const layersRef = useRef(new Map<string, DirectoryLayer>());
  const inflightRef = useRef(new Map<string, Promise<void>>());
  const expandedPathsRef = useRef(new Set<string>());
  const pendingWatchPathsRef = useRef(new Set<string>());
  const refreshTimerRef = useRef<number | undefined>(undefined);
  const dirtyRef = useRef(false);
  const [layers, setLayers] = useState(new Map<string, DirectoryLayer>());
  const [expandedPaths, setExpandedPathsState] = useState<Set<string>>(
    () => new Set()
  );

  const updateLayer = useCallback((layer: DirectoryLayer) => {
    const next = new Map(layersRef.current);
    next.set(layer.path, layer);
    layersRef.current = next;
    setLayers(next);
  }, []);

  const setExpandedPaths = useCallback(
    (updater: (prev: Set<string>) => Set<string>) => {
      setExpandedPathsState((prev) => {
        const next = updater(prev);
        expandedPathsRef.current = next;
        return next;
      });
    },
    []
  );

  const pruneLayerAndDescendants = useCallback((path: string) => {
    const normalized = normalizeDirectoryPath(path);
    const prefix = normalized ? `${normalized}/` : "";
    const next = new Map(layersRef.current);
    for (const key of [...next.keys()]) {
      if (
        key === normalized ||
        (prefix && key.startsWith(prefix))
      ) {
        next.delete(key);
      }
    }
    layersRef.current = next;
    setLayers(next);
    setExpandedPaths((prev) => {
      const kept = [...prev].filter(
        (item) =>
          item !== normalized &&
          !(prefix && item.startsWith(prefix))
      );
      return kept.length === prev.size ? prev : new Set(kept);
    });
  }, [setExpandedPaths]);

  const loadDirectory = useCallback(
    (rawPath = "", force = false, mode: RefreshMode = "initial"): Promise<void> => {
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
          if (mode === "watch" && path) {
            pruneLayerAndDescendants(path);
            const parent = parentDirectory(path);
            void loadDirectory(parent, true, "watch");
            return;
          }
          updateLayer({
            path,
            status: "error",
            entries: mode === "watch" ? [] : previousEntries,
            truncated: mode === "watch" ? false : previousTruncated,
            total: mode === "watch" ? 0 : previousTotal,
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
    [pruneLayerAndDescendants, updateLayer]
  );

  const ensureDirectory = useCallback(
    (rawPath = "", force = false) =>
      loadDirectory(rawPath, force, force ? "manual" : "initial"),
    [loadDirectory]
  );

  const refreshDirectory = useCallback(
    (path = "") => loadDirectory(path, true, "manual"),
    [loadDirectory]
  );

  const refreshLoadedDirectories = useCallback(async () => {
    if (!enabledRef.current) {
      dirtyRef.current = true;
      return;
    }
    const paths = [
      "",
      ...expandedPathsRef.current,
    ];
    const unique = [...new Set(paths.map(normalizeDirectoryPath))];
    await runWithConcurrency(unique, WATCH_REFRESH_CONCURRENCY, (path) =>
      loadDirectory(path, true, "manual")
    );
  }, [loadDirectory]);

  const flushWatchRefresh = useCallback(() => {
    const pending = [...pendingWatchPathsRef.current];
    pendingWatchPathsRef.current.clear();
    if (!enabledRef.current) {
      dirtyRef.current = true;
      return;
    }
    const paths =
      pending.length > WATCH_REFRESH_FALLBACK_THRESHOLD
        ? ["", ...expandedPathsRef.current]
        : pending;
    const unique = [...new Set(paths.map(normalizeDirectoryPath))];
    if (!unique.length) {
      return;
    }
    refreshBatchVersionRef.current += 1;
    void runWithConcurrency(unique, WATCH_REFRESH_CONCURRENCY, (path) =>
      loadDirectory(path, true, "watch")
    );
  }, [loadDirectory]);

  const scheduleWatchRefresh = useCallback(
    (dirPath: string) => {
      if (!enabledRef.current) {
        dirtyRef.current = true;
        return;
      }
      pendingWatchPathsRef.current.add(normalizeDirectoryPath(dirPath));
      if (refreshTimerRef.current !== undefined) {
        window.clearTimeout(refreshTimerRef.current);
      }
      refreshTimerRef.current = window.setTimeout(() => {
        refreshTimerRef.current = undefined;
        flushWatchRefresh();
      }, WATCH_REFRESH_DEBOUNCE_MS);
    },
    [flushWatchRefresh]
  );

  const toggleDirectory = useCallback(
    (rawPath: string, expanded: boolean) => {
      const path = normalizeDirectoryPath(rawPath);
      if (!path) {
        return;
      }
      setExpandedPaths((prev) => {
        if (expanded === prev.has(path)) {
          return prev;
        }
        const next = new Set(prev);
        if (expanded) {
          next.add(path);
        } else {
          next.delete(path);
        }
        return next;
      });
      if (expanded) {
        void ensureDirectory(path);
      }
    },
    [ensureDirectory, setExpandedPaths]
  );

  /**
   * 面包屑下钻（P2）：把目标目录的每一级祖先展开并确保已加载，
   * 文件树直接定位到该目录；空路径只保证根已加载。
   */
  const revealDirectory = useCallback(
    (rawPath: string) => {
      const path = normalizeDirectoryPath(rawPath);
      void ensureDirectory("");
      if (!path) {
        return;
      }
      const parts = path.split("/").filter(Boolean);
      const prefixes = parts.map((_, index) =>
        parts.slice(0, index + 1).join("/")
      );
      setExpandedPaths((prev) => {
        const next = new Set(prev);
        for (const prefix of prefixes) next.add(prefix);
        return next.size === prev.size ? prev : next;
      });
      for (const prefix of prefixes) {
        void ensureDirectory(prefix);
      }
    },
    [ensureDirectory, setExpandedPaths]
  );

  const watchedDirectoryPaths = useMemo(
    () => new Set(["", ...expandedPaths]),
    [expandedPaths]
  );

  useWorkspaceFileTreeWatchers({
    sessionId,
    watchedDirectoryPaths,
    enabled,
    onDirectoryChange: scheduleWatchRefresh,
    onResync: () => {
      void refreshLoadedDirectories();
    },
  });

  useEffect(() => {
    const sessionChanged = sessionIdRef.current !== sessionId;
    sessionIdRef.current = sessionId;
    if (!sessionChanged) {
      return;
    }
    epochRef.current += 1;
    requestTokensRef.current.clear();
    layersRef.current = new Map();
    inflightRef.current.clear();
    pendingWatchPathsRef.current.clear();
    expandedPathsRef.current = new Set();
    dirtyRef.current = false;
    if (refreshTimerRef.current !== undefined) {
      window.clearTimeout(refreshTimerRef.current);
      refreshTimerRef.current = undefined;
    }
    setLayers(new Map());
    setExpandedPathsState(new Set());
  }, [sessionId]);

  useEffect(() => {
    enabledRef.current = enabled;
    if (!enabled || !sessionId) {
      dirtyRef.current = true;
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
  }, [enabled, ensureDirectory, refreshLoadedDirectories, sessionId]);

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
    expandedPaths,
    toggleDirectory,
    rootLoading: rootLayer?.status === "loading",
    rootLoaded: rootLayer?.status === "loaded",
    rootError: rootLayer?.status === "error" ? rootLayer.error : null,
    rootTruncated: rootLayer?.truncated ?? false,
    rootTotal: rootLayer?.total ?? 0,
    ensureDirectory,
    revealDirectory,
    refreshDirectory,
    refreshLoadedDirectories,
  };
}
