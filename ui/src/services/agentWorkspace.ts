import request from "@/utils/request";
import { resolveServiceBaseUrl } from "@/utils/origin";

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
};

export type WorkspaceFileTree = {
  files: WorkspaceFileEntry[];
  truncated: boolean;
  total: number;
};

export type WorkspaceWatchRegistration = {
  watchId: string;
  rootSessionId: string;
  dirPath: string;
  recursive: boolean;
};

function absoluteUrl(url?: string | null): string {
  if (!url) {
    return "";
  }
  if (/^(https?:|blob:|data:)/i.test(url)) {
    return url;
  }
  const base = resolveServiceBaseUrl(SERVICE_BASE_URL);
  return `${base}${url.startsWith("/") ? "" : "/"}${url}`;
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
  listFiles: (
    sessionId: string,
    params: {
      path?: string;
      limit?: number;
      maxDepth?: number;
      includeDirectories?: boolean;
    } = {}
  ) =>
    request.get<WorkspaceFileTree>("/api/agent/workspace/files/tree", {
      params: { sessionId, ...params },
      silent: true,
    }) as unknown as Promise<WorkspaceFileTree>,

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

  watchDirectory: (
    sessionId: string,
    params: { path?: string; recursive?: boolean } = {}
  ) =>
    request.post<WorkspaceWatchRegistration>(
      "/api/agent/workspace/watch",
      { sessionId, ...params },
      { silent: true }
    ) as unknown as Promise<WorkspaceWatchRegistration>,

  unwatchDirectory: (watchId: string) =>
    request.delete(`/api/agent/workspace/watch/${encodeURIComponent(watchId)}`, {
      silent: true,
    }) as unknown as Promise<void>,
};
