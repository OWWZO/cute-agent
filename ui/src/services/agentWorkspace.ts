import request from "@/utils/request";
import { resolveServiceBaseUrl } from "@/utils/origin";
import { isHomeRelativePath } from "@/utils/homePreviewUrl";

export type WorkspaceFileEntry = {
  /** homePath：Home 相对逻辑 POSIX 路径，文件身份；previewUrl 由后端拼。 */
  relativePath: string;
  name: string;
  directory: boolean;
  size: number;
  modifiedAt: number;
  version?: string | null;
  contentType?: string | null;
  previewUrl?: string | null;
  downloadUrl?: string | null;
  /** 目录可见子项提示（懒加载一层才有；黑名单子项不计）。 */
  hasChildren?: boolean | null;
  childCount?: number | null;
};

export type WorkspaceFileLayer = {
  path: string;
  files: WorkspaceFileEntry[];
  /** 非空即本层被截断，带它继续翻页。 */
  nextCursor?: string | null;
  truncated: boolean;
  homeVersion?: number | null;
};

export type WorkspaceFileTree = {
  files: WorkspaceFileEntry[];
  truncated: boolean;
  total: number;
  /** Home 总版本号：下次探针/带版本拉树的基线（阶段5）。 */
  homeVersion?: number | null;
};

/** 面板开着时的 home_version 探针间隔（5.9：3~5 秒）。 */
export const HOME_VERSION_PROBE_INTERVAL_MS = 4000;

function absoluteUrl(url?: string | null): string {
  if (!url) {
    return "";
  }
  if (/^(https?:|blob:|data:)/i.test(url)) {
    return url;
  }
  // Relative preview URLs stay same-origin: absolutizing to the API origin
  // makes preview fetch cross-origin, and the content endpoint's 302 to
  // the Python origin then taints Origin so Python returns no ACAO and
  // text/Markdown previews are CORS-blocked. Same-origin first hop (dev
  // proxy / prod reverse proxy) keeps the redirect chain readable.
  if (url.startsWith("/")) {
    return url;
  }
  const base = resolveServiceBaseUrl(SERVICE_BASE_URL);
  return `${base}/${url}`;
}

function fileType(name: string): string {
  const leaf = name.split("/").pop() || name;
  const dot = leaf.lastIndexOf(".");
  return dot >= 0 && dot < leaf.length - 1
    ? leaf.slice(dot + 1).toLowerCase()
    : "";
}

export function toChatWorkspaceFile(entry: WorkspaceFileEntry): CHAT.TFile {
  const previewUrl = absoluteUrl(entry.previewUrl);
  const downloadUrl = absoluteUrl(entry.downloadUrl);
  return {
    name: entry.name,
    type: fileType(entry.name),
    size: entry.size,
    version: entry.version || undefined,
    modifiedAt: entry.modifiedAt,
    mimeType: entry.contentType,
    previewUrl,
    downloadUrl,
    url: previewUrl || downloadUrl,
    // 与工具卡里的 homePath 使用同一个身份键，点击工具卡能命中同一份文件。
    resourceKey: entry.relativePath,
    homePath: entry.relativePath,
    relativePath: entry.relativePath,
    originFileName: entry.relativePath,
  };
}

export const agentWorkspaceApi = {
  /**
   * 拉一层目录树。带 knownVersion 且 Home 未变时后端回 304，
   * 这里返回 null 表示「不用重渲染」；变了回整层 + 最新 homeVersion。
   */
  listFiles: async (
    sessionId: string,
    params: {
      path?: string;
      limit?: number;
      maxDepth?: number;
      includeDirectories?: boolean;
      knownVersion?: number;
    } = {}
  ): Promise<WorkspaceFileTree | null> => {
    const result = (await request.get("/api/agent/workspace/files/tree", {
      params: { sessionId, ...params },
      silent: true,
      validateStatus: (status: number) => status === 200 || status === 304,
    })) as unknown as WorkspaceFileTree & { status?: number };
    if (result && typeof result === "object" && result.status === 304) {
      return null;
    }
    return result as WorkspaceFileTree;
  },

  /**
   * 懒加载一层（阶段5追加）：只拉 path 目录的一层子项，目录带
   * hasChildren/childCount，未展开不下钻；带 knownVersion 未变
   * 回 null（304，复用已缓存层）；nextCursor 翻页。
   */
  listDirectoryLayer: async (
    sessionId: string,
    path: string,
    params: { cursor?: string; limit?: number; knownVersion?: number } = {}
  ): Promise<WorkspaceFileLayer | null> => {
    const result = (await request.get("/api/agent/workspace/files/list", {
      params: { sessionId, path: path || undefined, ...params },
      silent: true,
      validateStatus: (status: number) => status === 200 || status === 304,
    })) as unknown as WorkspaceFileLayer & { status?: number };
    if (result && typeof result === "object" && result.status === 304) {
      return null;
    }
    return result as WorkspaceFileLayer;
  },

  /**
   * Home 版本探针：带 knownVersion 未变回 null（HTTP 304），
   * 变了回最新版本号。版本号汇总主 Agent、子 Agent 与其他会话的
   * 全部写入，面板靠它感知变化，不订阅任何 Agent 的流。
   */
  probeHomeVersion: async (
    sessionId: string,
    knownVersion?: number
  ): Promise<number | null> => {
    const result = (await request.get("/api/agent/workspace/home-version", {
      params: { sessionId, knownVersion },
      silent: true,
      validateStatus: (status: number) => status === 200 || status === 304,
    })) as unknown as { homeVersion?: number; status?: number };
    if (result && typeof result === "object" && result.status === 304) {
      return null;
    }
    return typeof result?.homeVersion === "number" ? result.homeVersion : null;
  },

  /** path 为 homePath 精确身份，不做后缀/剥目录猜测。 */
  statFile: (sessionId: string, path: string) =>
    request.get<WorkspaceFileEntry>("/api/agent/workspace/files/stat", {
      params: { sessionId, path },
      silent: true,
    }) as unknown as Promise<WorkspaceFileEntry>,

  getCwd: (sessionId: string) =>
    request.get<{ sessionId: string; cwd: string }>("/api/agent/workspace/cwd", {
      params: { sessionId },
      silent: true,
    }) as unknown as Promise<{ sessionId: string; cwd: string }>,

  /** cwd 为 Home 相对逻辑目录（如 workspace/projects/demo）。 */
  changeCwd: (sessionId: string, cwd: string) =>
    request.patch<{ sessionId: string; cwd: string }>(
      "/api/agent/workspace/cwd",
      null,
      { params: { sessionId, cwd }, silent: true }
    ) as unknown as Promise<{ sessionId: string; cwd: string }>,
};

/**
 * 按 homePath stat 拿新票；旧身份缺 `workspace/` 前缀（旧
 * workspace 根相对路径）时补前缀再试一次。stat 是精确身份
 * 查询，补前缀是确定映射（旧根 = 新 Home 的 workspace/），
 * 不是后缀猜测，不会串到同名其他目录文件。
 */
export async function statWorkspaceFileWithLegacyPrefix(
  sessionId: string,
  path: string
): Promise<WorkspaceFileEntry> {
  const normalized = (path || "").trim().replace(/\\/g, "/");
  try {
    return await agentWorkspaceApi.statFile(sessionId, normalized);
  } catch (error) {
    if (normalized && !isHomeRelativePath(normalized) && !normalized.startsWith("../")) {
      return agentWorkspaceApi.statFile(sessionId, `workspace/${normalized}`);
    }
    throw error;
  }
}

/**
 * stat 换当前 previewUrl（新票）；失败返回空串，调用方降级。
 * 同一文件常同时出现在终答嵌图与交付缩略图、虚拟列表还会反复
 * 挂载：并发同键只发一次 stat，成功结果短缓存 60s（票据有效期
 * 远长于此），避免旧会话一排图逐张串行等换票。失败不缓存，
 * 下次挂载可重试。
 */
const FRESH_PREVIEW_CACHE_MS = 60_000;
const freshPreviewCache = new Map<string, { url: string; at: number }>();
const freshPreviewInflight = new Map<string, Promise<string>>();

export function resolveFreshPreviewUrl(
  sessionId: string,
  homePath: string
): Promise<string> {
  if (!sessionId || !homePath) {
    return Promise.resolve("");
  }
  const key = `${sessionId}\0${homePath}`;
  const cached = freshPreviewCache.get(key);
  if (cached && Date.now() - cached.at < FRESH_PREVIEW_CACHE_MS) {
    return Promise.resolve(cached.url);
  }
  const inflight = freshPreviewInflight.get(key);
  if (inflight) {
    return inflight;
  }
  const request = (async () => {
    try {
      const entry = await statWorkspaceFileWithLegacyPrefix(sessionId, homePath);
      const url =
        entry && !entry.directory
          ? toChatWorkspaceFile(entry).previewUrl || ""
          : "";
      if (url) {
        freshPreviewCache.set(key, { url, at: Date.now() });
      }
      return url;
    } catch {
      return "";
    } finally {
      freshPreviewInflight.delete(key);
    }
  })();
  freshPreviewInflight.set(key, request);
  return request;
}
