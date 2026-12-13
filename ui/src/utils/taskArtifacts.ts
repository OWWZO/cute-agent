import {
  buildFilePreviewUrlForBrowser,
  normalizeFileUrlForBrowser,
} from "@/utils/fileUrl";
import { createStringMemo } from "@/utils/stringMemo";
import { resolveTaskFields } from "@/utils/chat/toolCalls";
import {
  isBinaryBackedKind,
  resolveFilePreviewKind,
} from "@/lib/filePreview/kinds";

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

/** workspace_write/edit 的 file 事件只同步文件目录，不参与工作区自动跟随。 */
export function isFileListOnlyTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task> | null
): boolean {
  if (!task) {
    return false;
  }
  const resultMap = resolveTaskFields(task);
  const taskType = toText(task.messageType).toLowerCase();
  const resultType = toText(resultMap.messageType).toLowerCase();
  const messageType = taskType && taskType !== "task" ? taskType : resultType;
  const value = resultMap.fileListOnly ??
    (task as unknown as Record<string, unknown>).fileListOnly;
  return messageType === "file" && (
    value === true || String(value).toLowerCase() === "true"
  );
}

const parseWorkspaceDescriptionPath = (description?: unknown) => {
  const text = toText(description);
  if (/^workspace:/i.test(text)) {
    return text.slice("workspace:".length);
  }
  return "";
};

const resolveTaskFileUrl = (
  rawUrl: unknown,
  fileName: string,
  requestId?: string
) => {
  const value = firstText(rawUrl);
  if (isBareFileReference(value)) {
    const fallback = buildFilePreviewUrlForBrowser(requestId, fileName);
    return fallback || normalizeFileUrlForBrowser(value);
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
  options?: { requestId?: string; sessionId?: string }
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
  const requestId = firstText(
    options?.sessionId,
    options?.requestId,
    raw.sessionId,
    raw.requestId
  );
  const urlName = relativePath || name;
  const previewUrl = resolveTaskFileUrl(
    firstText(raw.previewUrl, raw.domainUrl, raw.url, raw.ossUrl, raw.downloadUrl),
    urlName,
    requestId
  );
  const downloadUrl = resolveTaskFileUrl(
    firstText(raw.downloadUrl, raw.ossUrl, raw.domainUrl, raw.url, raw.previewUrl),
    urlName,
    requestId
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
    relativePath: relativePath || undefined,
  };
};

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

const readResultMapFile = (
  resultMap?: Record<string, unknown>,
  requestId?: string
) => {
  if (!resultMap || typeof resultMap !== "object") {
    return null;
  }

  const primaryFileName = firstText(
    resultMap.primaryFileName,
    resultMap.fileName,
    resultMap.filename,
    resultMap.displayName,
    resultMap.name
  );
  const previewUrl = resolveTaskFileUrl(
    firstText(resultMap.previewUrl, resultMap.domainUrl, resultMap.url),
    primaryFileName,
    requestId
  );
  const downloadUrl = resolveTaskFileUrl(
    firstText(
      resultMap.downloadUrl,
      resultMap.ossUrl,
      resultMap.previewUrl,
      resultMap.domainUrl,
      resultMap.url
    ),
    primaryFileName,
    requestId
  );

  if (!previewUrl && !downloadUrl && !primaryFileName) {
    return null;
  }

  return {
    previewUrl,
    downloadUrl,
    domainUrl: previewUrl,
    ossUrl: downloadUrl,
    fileName: primaryFileName,
    displayName: primaryFileName,
  };
};

const readPrimaryResultMapFile = (taskLike: any, requestId?: string) => {
  const resolvedResultMap = resolveTaskFields(taskLike);
  const currentFile = readResultMapFile(
    resolvedResultMap as unknown as Record<string, unknown>,
    requestId
  );

  if (!currentFile) {
    return null;
  }

  return currentFile;
};

const readRawFiles = (taskLike: any) => {
  if (!taskLike || typeof taskLike !== "object") {
    return [];
  }

  const resolvedResultMap = resolveTaskFields(taskLike);
  const candidates: unknown[] = [
    taskLike?.artifactRefs,
    taskLike?.fileInfo,
    taskLike?.fileList,
    resolvedResultMap.artifactRefs,
    resolvedResultMap.fileInfo,
    resolvedResultMap.fileList,
  ];

  const files = candidates.flatMap((candidate) =>
    Array.isArray(candidate) ? candidate : []
  );
  return [...files, ...readToolResultFiles(taskLike)];
};

const readToolResultFiles = (taskLike: any): unknown[] => {
  const resultMap = resolveTaskFields(taskLike) as unknown as Record<string, unknown>;
  const candidates = [taskLike?.toolResult, resultMap.toolResult];
  const files: unknown[] = [];

  for (const candidate of candidates) {
    const values = Array.isArray(candidate) ? candidate : [candidate];
    for (const value of values) {
      if (!value) {
        continue;
      }
      if (typeof value === "object") {
        const record = value as Record<string, unknown>;
        files.push(record.fileList, record.fileInfo, record.artifactRefs);
        if (typeof record.toolResult === "string") {
          try {
            files.push(JSON.parse(record.toolResult));
          } catch {
            // 工具结果可能是普通文本，不包含结构化文件信息。
          }
        }
        continue;
      }
      if (typeof value !== "string") {
        continue;
      }
      try {
        const parsed = JSON.parse(value) as Record<string, unknown>;
        files.push(parsed.fileList, parsed.fileInfo, parsed.artifactRefs);
        if (parsed.detail && typeof parsed.detail === "object") {
          const detail = parsed.detail as Record<string, unknown>;
          files.push(detail.fileList, detail.fileInfo, detail.artifactRefs);
        }
      } catch {
        // 工具结果可能是 key=value 文本，不包含结构化文件信息。
      }
    }
  }

  return files.flatMap((value) => (Array.isArray(value) ? value : []));
};

const resolveTaskFileRequestId = (taskLike: any) => {
  if (!taskLike || typeof taskLike !== "object") {
    return "";
  }
  const resolvedResultMap = resolveTaskFields(taskLike);
  return firstText(
    taskLike.sessionId,
    resolvedResultMap.sessionId,
    taskLike.requestId,
    resolvedResultMap.requestId
  );
};

export const getTaskFiles = (taskLike: any): CHAT.TFile[] => {
  const dedup = new Map<string, CHAT.TFile>();
  // 同一文件在 artifactRefs / fileInfo 里可能一份带相对路径、一份只有下载地址。
  // 身份以 relativePath 为主，但所有已知地址都作为别名参与合并，避免同一文件被拆成两张卡。
  const aliases = new Map<string, string>();
  const requestId = resolveTaskFileRequestId(taskLike);

  const identitiesOf = (file: CHAT.TFile): string[] => {
    const values = [file.relativePath, file.resourceKey, file.downloadUrl, file.url]
      .map((value) => value?.trim())
      .filter(Boolean) as string[];
    if (!values.length && file.name) {
      values.push(`name:${file.name.trim()}`);
    }
    return [...new Set(values)];
  };

  readRawFiles(taskLike).forEach((raw) => {
    const file = normalizeTaskFile(raw, { requestId });
    if (!file) {
      return;
    }
    const identities = identitiesOf(file);
    const key =
      identities.map((identity) => aliases.get(identity)).find(Boolean) ||
      identities[0];
    if (!key) {
      return;
    }
    const existing = dedup.get(key);
    if (!existing) {
      dedup.set(key, file);
      identities.forEach((identity) => aliases.set(identity, key));
      return;
    }
    const merged = {
      ...existing,
      ...file,
      relativePath: file.relativePath || existing.relativePath,
      originFileName: file.originFileName || existing.originFileName,
    };
    dedup.set(key, merged);
    identitiesOf(merged).forEach((identity) => aliases.set(identity, key));
  });

  const files = Array.from(dedup.values());
  const primaryFilePatch = normalizeTaskFile(
    readPrimaryResultMapFile(taskLike, requestId),
    { requestId }
  );

  if (!primaryFilePatch) {
    return files;
  }

  if (!files.length) {
    return [primaryFilePatch];
  }

  // 历史回放里 fileInfo 常带预览地址，而顶层 resultMap 更适合补充主文件名和下载地址。
  files[0] = {
    ...files[0],
    name:
      files[0].name && files[0].name !== "未命名文件"
        ? files[0].name
        : primaryFilePatch.name,
    url: files[0].url || primaryFilePatch.url,
    downloadUrl: primaryFilePatch.downloadUrl || files[0].downloadUrl,
    missing: files[0].missing && primaryFilePatch.missing,
    missingReason: files[0].missingReason || primaryFilePatch.missingReason,
    resourceKey: files[0].resourceKey || primaryFilePatch.resourceKey,
    version: files[0].version || primaryFilePatch.version,
    modifiedAt: files[0].modifiedAt ?? primaryFilePatch.modifiedAt,
    mimeType: files[0].mimeType || primaryFilePatch.mimeType,
    relativePath: files[0].relativePath || primaryFilePatch.relativePath,
    originFileName: files[0].originFileName || primaryFilePatch.originFileName,
  };

  return files;
};

export const getPrimaryTaskFile = (taskLike: any): CHAT.TFile | undefined => {
  return getTaskFiles(taskLike)[0];
};

/**
 * file/get 的历史回放有时只有正文和主文件名，不一定还能恢复出完整附件引用。
 * 这里统一补一个文件名兜底，保证工作区和动作标题都能明确展示“读取了哪个文件”。
 */
export const getPrimaryTaskFileName = (taskLike: any): string => {
  const primaryFile = getPrimaryTaskFile(taskLike);
  if (primaryFile?.name?.trim()) {
    return primaryFile.name.trim();
  }

  return firstText(
    taskLike?.primaryFileName,
    taskLike?.fileName,
    taskLike?.filename
  );
};
