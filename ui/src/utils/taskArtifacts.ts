import { normalizeFileUrlForBrowser } from "@/utils/fileUrl";
import { createStringMemo } from "@/utils/stringMemo";
import {
  isBinaryBackedKind,
  resolveFilePreviewKind,
} from "@/lib/filePreview/kinds";
import type { ToolDisplayFile } from "@/conversation/protocol/rows";

/**
 * 任务产物和附件引用归一化工具。
 *
 * <p>实时事件、历史回放和工具结果的文件字段并不完全一致；本模块将它们收敛为
 * {@code CHAT.TFile}，并集中决定预览、下载、复制和缺失资源语义，页面组件不直接
 * 解析后端的多种旧字段。</p>
 */
const toText = (value: unknown) => {
  if (value == null) {
    return "";
  }
  return String(value).trim();
};

const basePathMemo = createStringMemo(600);
const relativePathMemo = createStringMemo(900);
const extensionMemo = createStringMemo(600);

/** 供测试在切换全局环境后清空缓存。 */
export function resetTaskArtifactCaches(): void {
  basePathMemo.clear();
  relativePathMemo.clear();
  extensionMemo.clear();
}

const firstText = (...values: unknown[]) => {
  for (const value of values) {
    const text = toText(value);
    if (text) {
      return text;
    }
  }
  return "";
};

const isBareFileReference = (value: string) => {
  return Boolean(value) &&
    !value.includes("/") &&
    !value.includes("\\") &&
    !/^[a-z][a-z0-9+.-]*:/i.test(value) &&
    !value.startsWith("//") &&
    !value.startsWith("#");
};

export function basenameOfPath(pathLike?: string | null): string {
  const raw = pathLike == null ? "" : String(pathLike);
  const cached = basePathMemo.get(raw);
  if (cached !== undefined) {
    return cached;
  }
  const normalized = toText(pathLike).replace(/\\/g, "/");
  const segments = normalized.split("/").filter(Boolean);
  const value = normalized
    ? segments[segments.length - 1] || normalized
    : "";
  basePathMemo.set(raw, value);
  return value;
}

export function normalizeRelativePath(pathLike?: string | null): string {
  const raw = pathLike == null ? "" : String(pathLike);
  const cached = relativePathMemo.get(raw);
  if (cached !== undefined) {
    return cached;
  }
  let stripped = toText(pathLike).replace(/\\/g, "/");
  // Sandbox absolute paths (/home/user/workspace/home/<homePath>) and
  // local Home physical paths (.../home-data/<owner>/home/<homePath>)
  // are the same file as the homePath; strip to the single identity
  // so artifact tabs merge with catalog/panel entries.
  const sandboxHome = stripped.match(
    /(?:^|\/)home\/user\/workspace\/home\/(.+)$/
  );
  const localHome = stripped.match(/\/home-data\/[^/]+\/home\/(.+)$/);
  if (sandboxHome) {
    stripped = sandboxHome[1];
  } else if (localHome) {
    stripped = localHome[1];
  }
  while (stripped.startsWith("./")) {
    stripped = stripped.slice(2);
  }
  while (stripped.startsWith("/")) {
    stripped = stripped.slice(1);
  }
  const parts = stripped
    ? stripped.split("/").filter((part) => part && part !== ".")
    : [];
  const value =
    !parts.length || parts.some((part) => part === "..")
      ? ""
      : parts.join("/");
  relativePathMemo.set(raw, value);
  return value;
}

const parseWorkspaceDescriptionPath = (description?: unknown) => {
  const text = toText(description);
  if (/^workspace:/i.test(text)) {
    return text.slice("workspace:".length);
  }
  return "";
};

/**
 * URL 只认后端下发的 preview/download 地址（1601 旧址由
 * normalizeFileUrlForBrowser 改写，阶段3/5 删）。
 * 裸文件名不是 URL、也不是身份：不再拼 preview/{session}/{name}
 * 猜地址；文件靠 homePath 身份经目录清单 / stat 拿 previewUrl。
 */
const resolveTaskFileUrl = (rawUrl: unknown) => {
  const value = firstText(rawUrl);
  if (isBareFileReference(value)) {
    return "";
  }
  return normalizeFileUrlForBrowser(value);
};

const toSize = (value: unknown) => {
  if (typeof value === "number" && Number.isFinite(value)) {
    return value;
  }
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : 0;
};

const toExtension = (name: string, fallbackType?: string) => {
  const nameText = String(name || "");
  // 长度前缀让 name 与 fallbackType 的边界唯一，避免分隔符出现在文件名里时串键。
  const key = `${nameText.length}:${nameText}${String(fallbackType || "")}`;
  const cached = extensionMemo.get(key);
  if (cached !== undefined) {
    return cached;
  }
  const value = computeExtension(nameText, fallbackType);
  extensionMemo.set(key, value);
  return value;
};

function computeExtension(name: string, fallbackType?: string): string {
  const base = String(name || "").trim();
  const fromName = base.includes(".")
    ? base.split(".").pop()?.toLowerCase() || ""
    : "";
  // 避免把「无扩展名的中文名」整段当成 type；也归一化 mime 如 text/html
  if (fromName && fromName.length <= 8 && !fromName.includes("/") && fromName !== base.toLowerCase()) {
    return fromName;
  }
  const fallback = String(fallbackType || "").toLowerCase().trim();
  if (!fallback) {
    return fromName;
  }
  if (fallback.includes("html")) return "html";
  if (fallback.includes("pdf")) return "pdf";
  if (fallback.includes("markdown")) return "md";
  if (fallback.includes("json")) return "json";
  if (fallback.includes("csv") || fallback.includes("excel") || fallback.includes("spreadsheet")) {
    return fallback.includes("csv") ? "csv" : "xlsx";
  }
  if (fallback.includes("png") || fallback.includes("jpeg") || fallback.includes("jpg") || fallback.includes("image/")) {
    if (fallback.includes("png")) return "png";
    if (fallback.includes("jpeg") || fallback.includes("jpg")) return "jpg";
    return "png";
  }
  // text/plain → txt；application/xxx → 取末段
  if (fallback.includes("/")) {
    const leaf = fallback.split("/").pop() || "";
    if (leaf === "plain") return "txt";
    if (leaf.length <= 8) return leaf;
  }
  return fallback.length <= 8 ? fallback : fromName;
}

const normalizeExtension = (value?: string | null) => {
  return String(value || "")
    .trim()
    .toLowerCase()
    .replace(/^\./, "");
};

export const resolveTaskFilePreviewKind = (
  fileLike?: Pick<CHAT.TFile, "type" | "name"> | null
) => {
  if (!fileLike) {
    return "unknown" as const;
  }
  const type = normalizeExtension(fileLike.type);
  const name = String(fileLike.name || "");
  const hasNameExtension = /\.[^./\\]+$/.test(name);
  const previewName =
    type && !type.includes("/") && !hasNameExtension
      ? `${name || "file"}.${type}`
      : name;
  const mimeType =
    (fileLike as { mimeType?: string | null }).mimeType ||
    (type.includes("/") ? fileLike.type : undefined);
  return resolveFilePreviewKind({ name: previewName, mimeType, url: name });
};

/**
 * 不同来源的任务附件可能只带 fileInfo，也可能只带 artifactRefs。
 * 这里统一归一化成前端稳定的文件结构，避免各组件各写一套兜底逻辑。
 */
export const normalizeTaskFile = (
  raw: any,
  // sessionId/requestId 旧入参保留兼容；URL 不再靠它们拼 preview 地址。
  _options?: { requestId?: string; sessionId?: string }
): CHAT.TFile | null => {
  if (!raw || typeof raw !== "object") {
    return null;
  }

  const resourceKey = firstText(
    raw.resourceKey,
    raw.ossUrl,
    raw.downloadUrl,
    raw.domainUrl,
    raw.fileName,
    raw.displayName,
    raw.name
  );
  const relativePath = normalizeRelativePath(
    firstText(
      raw.homePath,
      raw.relative_path,
      raw.relativePath,
      toText(raw.originFileName).includes("/") || toText(raw.originFileName).includes("\\")
        ? raw.originFileName
        : undefined,
      parseWorkspaceDescriptionPath(raw.description),
      toText(raw.fileName).includes("/") || toText(raw.fileName).includes("\\")
        ? raw.fileName
        : undefined
    )
  );
  const name = firstText(
    relativePath ? basenameOfPath(relativePath) : undefined,
    raw.displayName,
    raw.fileName,
    raw.name,
    isBareFileReference(toText(raw.url)) ? raw.url : undefined,
    resourceKey,
    "未命名文件"
  );
  const previewUrl = resolveTaskFileUrl(
    firstText(raw.previewUrl, raw.domainUrl, raw.url, raw.ossUrl, raw.downloadUrl)
  );
  const downloadUrl = resolveTaskFileUrl(
    firstText(raw.downloadUrl, raw.ossUrl, raw.domainUrl, raw.url, raw.previewUrl)
  );
  const missing = Boolean(raw.missing) || (!previewUrl && !downloadUrl);

  return {
    name,
    url: previewUrl || downloadUrl || "",
    type: toExtension(name, raw.artifactType || raw.type),
    size: toSize(raw.fileSize ?? raw.size),
    version: firstText(raw.version) || undefined,
    modifiedAt: Number.isFinite(Number(raw.modifiedAt))
      ? Number(raw.modifiedAt)
      : undefined,
    requestId: firstText(raw.requestId) || undefined,
    artifactRole: firstText(raw.artifactRole) || undefined,
    previewUrl: previewUrl || undefined,
    downloadUrl: downloadUrl || undefined,
    missing,
    missingReason: firstText(
      raw.missingReason,
      missing ? "引用资源不存在或已失效" : undefined
    ) || undefined,
    resourceKey: resourceKey || undefined,
    mimeType: raw.mimeType ?? null,
    originFileName: firstText(raw.originFileName, relativePath) || undefined,
    homePath: relativePath || undefined,
    relativePath: relativePath || undefined,
  };
};

/**
 * 工具卡 display 里的文件引用转成预览文件。
 *
 * <p>display 文件自带预览 URL 时优先保留，避免会话文件目录尚未刷新时任务预览只剩文件名。</p>
 */
export function normalizeToolDisplayFile(
  file?: ToolDisplayFile | null
): CHAT.TFile | null {
  if (!file) {
    return null;
  }
  const path = file.path || file.name || "";
  return normalizeTaskFile({
    fileName: file.name || path,
    displayName: file.name || path,
    relativePath: path || undefined,
    previewUrl: file.url || undefined,
    downloadUrl: file.url || undefined,
    url: file.url || undefined,
    fileSize: file.size ?? 0,
    mimeType: file.mime || null,
    artifactType: file.mime || undefined,
  });
}

export function normalizeSessionArtifactFiles(
  artifacts?: MESSAGE.ArtifactReference[] | null,
  sessionId?: string
): CHAT.TFile[] {
  return (artifacts || [])
    .map((artifact) => normalizeTaskFile({
      ...artifact,
      fileName: artifact.displayName,
      originFileName: artifact.originFileName || artifact.relativePath,
      type: artifact.artifactType,
    }, { sessionId }))
    .filter((file): file is CHAT.TFile => Boolean(file));
}

/**
 * 图片文件既可能带 mimeType，也可能只能从扩展名识别。
 * 统一收口后，附件列表和工作区预览就不会各自维护一套判断规则。
 */
export const isImageFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => {
  const kind = resolveTaskFilePreviewKind(fileLike);
  return kind === "image" || kind === "svg";
};

/**
 * GLB/GLTF：工作区走 Model3D 预览，禁止当文本打开。
 */
export const isModel3DFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => {
  return resolveTaskFilePreviewKind(fileLike) === "model3d";
};

/**
 * PDF：工作区走 pdf.js 预览，不要进文本 FileRenderer。
 */
export const isPdfFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => {
  return resolveTaskFilePreviewKind(fileLike) === "pdf";
};

/**
  * DOCX：docx-preview 高保真只读预览。
 */
export const isDocxFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => {
  return resolveTaskFilePreviewKind(fileLike) === "docx";
};

/**
 * 老 .doc：仅下载，不尝试前端解析。
 */
export const isLegacyDocFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => {
  return resolveTaskFilePreviewKind(fileLike) === "doc";
};

/** Word 家族（docx 可预览 + doc 仅下载） */
export const isWordFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => isDocxFileLike(fileLike) || isLegacyDocFileLike(fileLike);

/**
 * 二进制/office 等禁止 response.text() 复制。
 */
export const isBinaryPreviewFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => {
  return isBinaryBackedKind(resolveTaskFilePreviewKind(fileLike));
};

export const isTextCopyableFileLike = (
  fileLike?: Pick<CHAT.TFile, "type" | "name" | "mimeType"> | null
) => {
  if (!fileLike || isBinaryPreviewFileLike(fileLike)) {
    return false;
  }
  const kind = resolveTaskFilePreviewKind(fileLike);
  if (
    kind === "markdown" ||
    kind === "code" ||
    kind === "csv" ||
    kind === "html"
  ) {
    return true;
  }
  const mime = fileLike.mimeType?.toLowerCase() || "";
  if (mime.startsWith("text/") || mime.includes("json") || mime.includes("xml")) {
    return true;
  }
  return kind === "text" &&
    normalizeExtension(fileLike.name?.split(".").pop()) === "txt";
};

