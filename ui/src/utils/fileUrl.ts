import { createStringMemo } from "@/utils/stringMemo";

const TOOL_PATH_PREFIX = "/tool/";
const FILE_TOOL_PATH_PREFIX = "/v1/file_tool";
const LEGACY_TOOL_PORT = "1601";
const LEGACY_TOOL_HOSTNAMES = new Set([
  "owwzo.top",
  "www.owwzo.top",
  "owwzo.cloud",
  "www.owwzo.cloud",
]);
const SAFE_URL_BASE = "https://safe-url.invalid";

const fileUrlMemo = createStringMemo(1000);
const toolBaseUrlMemo = createStringMemo(200);
const filePreviewUrlMemo = createStringMemo(1000);

type ToolContext = {
  origin: string;
  baseUrl: string;
};

const EMPTY_TOOL_CONTEXT: ToolContext = { origin: "", baseUrl: "" };
let cachedToolContext: ToolContext | null = null;
let cachedHost = "";
let cachedProtocol = "";

/** Validate a browser destination after URL normalization, including obfuscated schemes. */
export function isSafeBrowserUrl(
  rawUrl: string | null | undefined,
  allowedProtocols: readonly string[] = ["http:", "https:"]
): boolean {
  const value = (rawUrl || "").trim();
  if (!value) {
    return false;
  }
  try {
    const parsed = new URL(value, SAFE_URL_BASE);
    return allowedProtocols.includes(parsed.protocol.toLowerCase());
  } catch {
    return false;
  }
}

export function trimTrailingSlash(url: string): string {
  return (url || "").trim().replace(/\/+$/, "");
}

/**
 * 浏览器端只使用当前页面的 origin，避免服务端返回的旧工具地址把资源请求带回历史端口。
 * location 在 SPA 生命周期内不变；缓存后不再每次读 window.location 或重建 base URL。
 */
function currentToolContext(): ToolContext {
  if (typeof window === "undefined") {
    return EMPTY_TOOL_CONTEXT;
  }
  const host = window.location.host;
  const protocol = window.location.protocol;
  if (cachedToolContext && cachedHost === host && cachedProtocol === protocol) {
    return cachedToolContext;
  }
  cachedHost = host;
  cachedProtocol = protocol;
  const origin = `${protocol}//${host}`;
  cachedToolContext = {
    origin,
    baseUrl: `${origin}/tool`,
  };
  // origin 变化（正常 SPA 不会发生，测试会）后旧结果不再成立。
  fileUrlMemo.clear();
  toolBaseUrlMemo.clear();
  filePreviewUrlMemo.clear();
  return cachedToolContext;
}

function buildCurrentToolOrigin(): string {
  return currentToolContext().origin;
}

function applyCurrentToolBase(
  parsed: URL,
  context: ToolContext,
  alreadyPrefixed: boolean
): string {
  if (!context.origin) {
    return parsed.toString();
  }
  const pathname = alreadyPrefixed ? parsed.pathname : `/tool${parsed.pathname}`;
  return `${context.origin}${pathname}${parsed.search}${parsed.hash}`;
}

/**
 * 清空按 origin 缓存的结果。
 *
 * SPA 生命周期内 location 不变；测试或多入口宿主切换 origin 后必须调用，
 * 否则带缓存的原值会先于 origin 校验返回。
 */
export function resetFileUrlCaches(): void {
  fileUrlMemo.clear();
  toolBaseUrlMemo.clear();
  filePreviewUrlMemo.clear();
  cachedToolContext = null;
  cachedHost = "";
  cachedProtocol = "";
}

export function buildFilePreviewUrlForBrowser(
  requestId?: string | null,
  fileName?: string | null
): string {
  const origin = buildCurrentToolOrigin();
  const normalizedRequestId = (requestId || "").trim();
  const normalizedFileName = (fileName || "").trim();
  if (!origin || !normalizedRequestId || !normalizedFileName) {
    return "";
  }
  const encodedPath = normalizedFileName
    .replace(/\\/g, "/")
    .split("/")
    .filter(Boolean)
    .map(encodeURIComponent)
    .join("/");
  return `${origin}/tool/v1/file_tool/preview/${encodeURIComponent(normalizedRequestId)}/${encodedPath}`;
}

// 本地开发端口、旧域名和当前工具路径都可能出现在历史产物中，需要统一迁移到当前页面。
function shouldRewriteToCurrentTool(url: URL): boolean {
  if (typeof window === "undefined") {
    return false;
  }

  const currentHost = window.location.host;
  const currentHostname = window.location.hostname;
  const isLoopback =
    url.hostname === "127.0.0.1" ||
    url.hostname === "localhost";
  const isLegacyTopDomain = LEGACY_TOOL_HOSTNAMES.has(url.hostname);
  const isToolPort = url.port === LEGACY_TOOL_PORT;

  if (isToolPort || (isLoopback && !url.port)) {
    return true;
  }

  if (isLegacyTopDomain && currentHostname !== url.hostname) {
    return true;
  }

  return url.host === currentHost && url.pathname.startsWith(TOOL_PATH_PREFIX);
}

export function normalizeToolBaseUrlForBrowser(rawUrl?: string | null): string {
  const normalized = trimTrailingSlash(rawUrl || "");
  const cached = toolBaseUrlMemo.get(normalized);
  if (cached !== undefined) {
    return cached;
  }
  const context = currentToolContext();
  const value = normalizeToolBaseUrlUncached(normalized, context);
  toolBaseUrlMemo.set(normalized, value);
  return value;
}

function normalizeToolBaseUrlUncached(
  normalized: string,
  context: ToolContext
): string {
  if (!normalized) {
    return context.baseUrl;
  }

  try {
    // 正常分支保留查询参数和 hash；只有命中旧地址规则时才替换 origin/path。
    const parsed = new URL(
      normalized,
      context.origin || "https://workspace.local"
    );
    if (!shouldRewriteToCurrentTool(parsed)) {
      return parsed.toString().replace(/\/$/, "");
    }

    if (!context.baseUrl) {
      return parsed.toString().replace(/\/$/, "");
    }

    return applyCurrentToolBase(
      parsed,
      context,
      parsed.pathname.startsWith("/tool")
    ).replace(/\/$/, "");
  } catch {
    // 部分历史值不是完整 URL，按路径前缀兜底，保证坏数据不会阻断页面渲染。
    if (!context.baseUrl) {
      return normalized;
    }
    if (normalized === "/tool") {
      return context.baseUrl;
    }
    if (normalized.startsWith(TOOL_PATH_PREFIX)) {
      return `${context.origin}${normalized}`;
    }
    if (normalized.startsWith("/")) {
      return `${context.origin}${normalized}`;
    }
    return normalized;
  }
}

/**
 * 工具代理路径前缀的唯一清单：新增工具路由时只改这里，
 * GenUI 资源解析和下面的相对路径兜底才不会出现一套认识、一套不认识。
 */
export function isToolFilePath(value: string): boolean {
  return (
    value.startsWith(TOOL_PATH_PREFIX) ||
    value.startsWith("preview/") ||
    value.startsWith("/preview/") ||
    value.startsWith("download/") ||
    value.startsWith("/download/")
  );
}

/**
 * 把下载地址收敛到同源预览地址。
 *
 * 部分任务产物只回传 downloadUrl，上游兜底会把它塞进 previewUrl；
 * 「在新窗口打开」必须打开预览端点，而不是让浏览器直接下载文件。
 */
export function toFilePreviewUrl(rawUrl?: string | null): string {
  const raw = (rawUrl || "").trim();
  if (!raw) {
    return "";
  }
  const cached = filePreviewUrlMemo.get(raw);
  if (cached !== undefined) {
    return cached;
  }
  const normalized = normalizeFileUrlForBrowser(raw);
  let value = normalized;
  if (normalized) {
    try {
      const parsed = new URL(normalized);
      if (parsed.pathname.includes("/download/")) {
        parsed.pathname = parsed.pathname.replace("/download/", "/preview/");
        value = parsed.toString();
      }
    } catch {
      return normalized;
    }
  }
  filePreviewUrlMemo.set(raw, value);
  return value;
}

export function normalizeFileUrlForBrowser(rawUrl?: string | null): string {
  const normalized = (rawUrl || "").trim();
  if (!normalized) {
    return "";
  }
  const cached = fileUrlMemo.get(normalized);
  if (cached !== undefined) {
    return cached;
  }
  const context = currentToolContext();
  const value = normalizeFileUrlUncached(normalized, context);
  fileUrlMemo.set(normalized, value);
  return value;
}

function normalizeFileUrlUncached(
  normalized: string,
  context: ToolContext
): string {
  try {
    // 文件资源沿用同一套旧地址迁移规则，但保留文件自身的查询参数和 hash。
    const parsed = new URL(normalized);
    if (!shouldRewriteToCurrentTool(parsed)) {
      return parsed.toString();
    }

    if (!context.baseUrl) {
      return parsed.toString();
    }

    return applyCurrentToolBase(
      parsed,
      context,
      parsed.pathname.startsWith("/tool/")
    );
  } catch {
    // 相对路径无法被 URL 解析时，仅补当前 origin，不猜测其它外部主机。
    if (normalized.startsWith(TOOL_PATH_PREFIX)) {
      return context.origin ? `${context.origin}${normalized}` : normalized;
    }
    if (context.baseUrl && isToolFilePath(normalized)) {
      return normalized.startsWith("/")
        ? `${context.baseUrl}${FILE_TOOL_PATH_PREFIX}${normalized}`
        : `${context.baseUrl}${FILE_TOOL_PATH_PREFIX}/${normalized}`;
    }
    return normalized;
  }
}
