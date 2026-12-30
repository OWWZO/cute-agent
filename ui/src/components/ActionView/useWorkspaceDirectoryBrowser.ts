import { useCallback, useEffect, useMemo, useRef, useState } from "react";

import {
  agentWorkspaceApi,
  HOME_VERSION_PROBE_INTERVAL_MS,
  toChatWorkspaceFile,
  type WorkspaceFileEntry,
} from "@/services/agentWorkspace";
import { normalizeRelativePath } from "@/utils/taskArtifacts";
import {
  type WorkspaceFileItem,
  type WorkspaceTreeNode,
} from "./workspaceFiles";

const DIRECTORY_LAYER_LIMIT = 500;
const REFRESH_CONCURRENCY = 2;

export type WorkspaceDirectoryViewState = {
  status: "loading" | "loaded" | "error";
  truncated: boolean;
  total: number;
  nextCursor?: string | null;
  error: string | null;
};

type DirectoryLayer = WorkspaceDirectoryViewState & {
  path: string;
  entries: WorkspaceFileEntry[];
};

type RefreshMode = "initial" | "manual" | "probe";
type LoadResult = "loaded" | "not-modified" | "error" | "skipped";

function normalizeDirectoryPath(path?: string | null): string {
  return normalizeRelativePath(path);
}

function normalizeExpandedPaths(
  paths?: readonly string[]
): Set<string> {
  return new Set((paths ?? []).map(normalizeDirectoryPath).filter(Boolean));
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
          childCount: entry.childCount ?? null,
          hasChildren: entry.hasChildren ?? null,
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
  /**
   * 该会话恢复的展开目录集（刷新 / 切会话时由上层按会话传入）。
   * 只在挂载与 sessionId 变化时消费；展开变化经 onExpandedPathsChange
   * 上报上层持久化。未传时展开集为空（原行为）。
   */
  initialExpandedPaths?: readonly string[];
  onExpandedPathsChange?: (paths: string[]) => void;
}) {
  const sessionId = params.sessionId?.trim() || "";
  const enabled = params.enabled !== false;
  const initialExpandedRef = useRef(params.initialExpandedPaths);
  initialExpandedRef.current = params.initialExpandedPaths;
  const onExpandedPathsChangeRef = useRef(params.onExpandedPathsChange);
  onExpandedPathsChangeRef.current = params.onExpandedPathsChange;

  const sessionIdRef = useRef(sessionId);
  const enabledRef = useRef(enabled);
  const epochRef = useRef(0);
  const requestTokenRef = useRef(0);
  const requestTokensRef = useRef(new Map<string, number>());
  const layersRef = useRef(new Map<string, DirectoryLayer>());
  const inflightRef = useRef(new Map<string, Promise<LoadResult>>());
  const expandedPathsRef = useRef(
    normalizeExpandedPaths(params.initialExpandedPaths)
  );
  // 展开集恢复可能晚到（首帧账号 scope 未恢复、存档读空，之后才
  // 拿到真展开集）：记录已应用的初始集与用户是否手动改过，晚到时
  // 只在用户没改过的前提下原样应用，不覆盖用户当前展开。
  const appliedInitialExpandedRef = useRef(
    [...expandedPathsRef.current].sort().join("\n")
  );
  const expandedUserModifiedRef = useRef(false);
  /** 探针基线：根层最近一次拉取时的 home_version（阶段5）。 */
  const knownVersionRef = useRef<number | null>(null);
  const dirtyRef = useRef(false);
  const [layers, setLayers] = useState(new Map<string, DirectoryLayer>());
  const [expandedPaths, setExpandedPathsState] = useState<Set<string>>(
    () => new Set(expandedPathsRef.current)
  );

  const updateLayer = useCallback((layer: DirectoryLayer) => {
    const next = new Map(layersRef.current);
    next.set(layer.path, layer);
    layersRef.current = next;
    setLayers(next);
  }, []);

  const setExpandedPaths = useCallback(
    (updater: (prev: Set<string>) => Set<string>) => {
      const next = updater(expandedPathsRef.current);
      if (next === expandedPathsRef.current) {
        return;
      }
      expandedPathsRef.current = next;
      setExpandedPathsState(next);
      onExpandedPathsChangeRef.current?.([...next]);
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
    (
      rawPath = "",
      force = false,
      mode: RefreshMode = "initial",
      knownVersion?: number
    ): Promise<LoadResult> => {
      const currentSessionId = sessionIdRef.current;
      if (!currentSessionId) {
        return Promise.resolve("skipped");
      }
      const path = normalizeDirectoryPath(rawPath);
      const existing = layersRef.current.get(path);
      if (!force && existing?.status === "loaded") {
        return Promise.resolve("skipped");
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
      const previousCursor = existing?.nextCursor ?? null;

      if (knownVersion === undefined) {
        updateLayer({
          path,
          status: "loading",
          entries: previousEntries,
          truncated: previousTruncated,
          total: previousTotal,
          nextCursor: previousCursor,
          error: null,
        });
      }

      // 懒加载一层：只拉当前目录子项，未展开目录不请求。
      const request = agentWorkspaceApi
        .listDirectoryLayer(currentSessionId, path, {
          limit: DIRECTORY_LAYER_LIMIT,
          knownVersion,
        })
        .then((tree): LoadResult => {
          if (
            sessionIdRef.current !== currentSessionId ||
            epochRef.current !== requestEpoch ||
            requestTokensRef.current.get(path) !== requestToken
          ) {
            return "skipped";
          }
          if (tree === null) {
            // 304：Home 未变，保留现有层不重渲染。
            return "not-modified";
          }
          if (!path && typeof tree.homeVersion === "number") {
            // 只有根层拉取推进探针基线：展开层拉取若推进，
            // 会掩盖根层尚未感知的变化。
            knownVersionRef.current = tree.homeVersion;
          }
          const entries = Array.isArray(tree?.files) ? tree.files : [];
          updateLayer({
            path,
            status: "loaded",
            entries,
            truncated: Boolean(tree?.truncated),
            total: entries.length,
            nextCursor: tree?.nextCursor ?? null,
            error: null,
          });
          return "loaded";
        })
        .catch((cause): LoadResult => {
          if (
            sessionIdRef.current !== currentSessionId ||
            epochRef.current !== requestEpoch ||
            requestTokensRef.current.get(path) !== requestToken
          ) {
            return "skipped";
          }
          if (mode === "probe" && path) {
            // 探针刷新时目录已不存在（被删/改名）：剪掉该层并刷新父层。
            pruneLayerAndDescendants(path);
            const parent = parentDirectory(path);
            void loadDirectory(parent, true, "probe");
            return "error";
          }
          updateLayer({
            path,
            status: "error",
            entries: mode === "probe" ? [] : previousEntries,
            truncated: mode === "probe" ? false : previousTruncated,
            total: mode === "probe" ? 0 : previousTotal,
            nextCursor: mode === "probe" ? null : previousCursor,
            error: errorMessage(cause, "目录加载失败"),
          });
          return "error";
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

  /** 本层被截断时按 cursor 续拉下一页并追加（单目录上限分页）。 */
  const loadMoreDirectory = useCallback(
    async (rawPath = "") => {
      const path = normalizeDirectoryPath(rawPath);
      const layer = layersRef.current.get(path);
      const currentSessionId = sessionIdRef.current;
      if (!currentSessionId || !layer?.nextCursor) {
        return;
      }
      const next = await agentWorkspaceApi.listDirectoryLayer(
        currentSessionId,
        path,
        { cursor: layer.nextCursor, limit: DIRECTORY_LAYER_LIMIT }
      );
      if (!next || sessionIdRef.current !== currentSessionId) {
        return;
      }
      const current = layersRef.current.get(path);
      if (!current) {
        return;
      }
      const entries = [...current.entries, ...(next.files ?? [])];
      updateLayer({
        ...current,
        status: "loaded",
        entries,
        truncated: Boolean(next.truncated),
        total: entries.length,
        nextCursor: next.nextCursor ?? null,
        error: null,
      });
    },
    [updateLayer]
  );

  const ensureDirectory = useCallback(
    (rawPath = "", force = false) =>
      loadDirectory(rawPath, force, force ? "manual" : "initial"),
    [loadDirectory]
  );

  const refreshDirectory = useCallback(
    (path = "") =>
      loadDirectory(
        path,
        true,
        "manual",
        // 手动刷新根层带已知版本：未变 304 不重拉树。
        !normalizeDirectoryPath(path) && knownVersionRef.current !== null
          ? knownVersionRef.current
          : undefined
      ),
    [loadDirectory]
  );

  /**
   * 拉取式刷新（阶段5）：根层带 knownVersion 拉树，未变 304 直接
   * 返回不重拉任何层；变了才重拉根层 + 已展开层。手动刷新、
   * 打开面板、切会话都走这里。探针发现变化后传 checkVersion=false
   * 强制拉最新（探针已经确认变了，再带版本只会多一次往返）。
   */
  const refreshLoadedDirectories = useCallback(
    async (checkVersion = true) => {
      if (!enabledRef.current) {
        dirtyRef.current = true;
        return;
      }
      const knownVersion =
        checkVersion && knownVersionRef.current !== null
          ? knownVersionRef.current
          : undefined;
      const rootResult = await loadDirectory(
        "",
        true,
        checkVersion ? "manual" : "probe",
        knownVersion
      );
      if (rootResult === "not-modified") {
        return;
      }
      const expanded = [...expandedPathsRef.current].map(
        normalizeDirectoryPath
      );
      await runWithConcurrency(
        [...new Set(expanded)],
        REFRESH_CONCURRENCY,
        async (path) => {
          await loadDirectory(path, true, checkVersion ? "manual" : "probe");
        }
      );
    },
    [loadDirectory]
  );

  /**
   * 版本探针：面板开着时每 4 秒问一次 home_version 变没变。
   * 子 Agent/其他会话改文件都汇总进同一版本号，不靠任何 Agent
   * 的流；关面板（enabled=false）或页面隐藏（空闲）停探针。
   */
  useEffect(() => {
    if (!enabled || !sessionId) {
      return;
    }
    let cancelled = false;
    const tick = async () => {
      if (cancelled || document.hidden) {
        return;
      }
      const known = knownVersionRef.current;
      let version: number | null;
      try {
        version = await agentWorkspaceApi.probeHomeVersion(
          sessionId,
          known ?? undefined
        );
      } catch {
        return;
      }
      if (cancelled || version === null) {
        return;
      }
      if (known !== null && version === known) {
        return;
      }
      // 变了（或尚无基线）：重拉已加载层，根层响应推进基线。
      await refreshLoadedDirectories(false);
    };
    const timer = window.setInterval(() => {
      void tick();
    }, HOME_VERSION_PROBE_INTERVAL_MS);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [enabled, refreshLoadedDirectories, sessionId]);

  const toggleDirectory = useCallback(
    (rawPath: string, expanded: boolean) => {
      expandedUserModifiedRef.current = true;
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
      expandedUserModifiedRef.current = true;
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

  useEffect(() => {
    const sessionChanged = sessionIdRef.current !== sessionId;
    sessionIdRef.current = sessionId;
    if (!sessionChanged) {
      return;
    }
    // 切会话复用已缓存层（Home 全用户共享）：不清空层缓存，标记脏
    // 后由下方 effect 带 knownVersion 校验，未变 304 直接复用，
    // 变了只重拉根层 + 已展开层。展开集是会话级面板状态，换成
    // 新会话的恢复集，不串上一会话（也不上报，避免覆盖其存档）。
    const restored = normalizeExpandedPaths(initialExpandedRef.current);
    expandedPathsRef.current = restored;
    setExpandedPathsState(restored);
    appliedInitialExpandedRef.current = [...restored].sort().join("\n");
    expandedUserModifiedRef.current = false;
    epochRef.current += 1;
    requestTokensRef.current.clear();
    inflightRef.current.clear();
    dirtyRef.current = true;
  }, [sessionId]);

  // 初始展开集晚到：与已应用集不同且用户没手动改过时应用并加载
  // 对应目录层；不经 setExpandedPaths 上报，避免把恢复集写回存档
  // 时与上层状态互相追赶。
  const initialExpandedPaths = params.initialExpandedPaths;
  useEffect(() => {
    const restored = normalizeExpandedPaths(initialExpandedPaths);
    const signature = [...restored].sort().join("\n");
    if (signature === appliedInitialExpandedRef.current) {
      return;
    }
    appliedInitialExpandedRef.current = signature;
    if (expandedUserModifiedRef.current) {
      return;
    }
    expandedPathsRef.current = restored;
    setExpandedPathsState(restored);
    if (enabledRef.current && sessionIdRef.current) {
      for (const path of restored) {
        void ensureDirectory(path, false);
      }
    }
  }, [ensureDirectory, initialExpandedPaths]);

  useEffect(() => {
    enabledRef.current = enabled;
    if (!enabled || !sessionId) {
      dirtyRef.current = true;
      return;
    }
    if (!layersRef.current.has("")) {
      void ensureDirectory("", false);
      for (const path of expandedPathsRef.current) {
        void ensureDirectory(path, false);
      }
      return;
    }
    if (dirtyRef.current) {
      dirtyRef.current = false;
      void refreshLoadedDirectories();
    }
  }, [enabled, ensureDirectory, refreshLoadedDirectories, sessionId]);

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
        nextCursor: layer.nextCursor,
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
    rootNextCursor: rootLayer?.nextCursor ?? null,
    loadMoreDirectory,
    ensureDirectory,
    revealDirectory,
    refreshDirectory,
    refreshLoadedDirectories,
  };
}
