// 生图工作区 类型定义（架构降熵 P0 批次4 从页面目录下沉到 services）。
// services 此前反向 import 页面 types（services→pages 反向边）；
// 类型归 services 所有，页面经原 types.ts 的 re-export 继续引用，
// 页面内部文件零改动。新增类型直接加在这里，不要再加回页面 types.ts。

export type WorkspaceTab = "decode" | "generate";

export type RequestMode = "images" | "edits";

/**
 * Optional URL fields are resolved by `utils.ts` in this order:
 * preview: previewUrl -> domainUrl -> downloadUrl -> ossUrl;
 * download: downloadUrl -> ossUrl -> previewUrl -> domainUrl.
 */
export type ToolFileInfo = {
  fileName?: string;
  ossUrl?: string | null;
  domainUrl?: string | null;
  downloadUrl?: string | null;
  previewUrl?: string | null;
  fileSize?: number | null;
  mimeType?: string | null;
};

export type ImageGenerationToolResponse = {
  /** Backend summary text for the tool call; image contents are described by `fileInfo`. */
  data: string;
  fileInfo: ToolFileInfo[];
  requestId: string;
  mode?: RequestMode;
  usedFallback?: boolean;
  rawResponse?: unknown;
};

/**
 * 仅保存纯生成参数。该对象会写入 localStorage，禁止加入 apiKey、baseUrl
 * 等凭据字段，也不要把整个对象直接写入日志。
 */
export type GenerationConfig = {
  mode: RequestMode;
  size: string;
  batchMode: boolean;
};

export type EditorImageItem = {
  id: string;
  file: File;
  objectUrl: string;
  naturalWidth: number;
  naturalHeight: number;
  maskDataUrl: string | null;
};

export type DecodeResult = {
  dataUrl: string;
  mimeType: string;
  fileExtension: string;
  byteLength: number;
  base64Length: number;
};

export type ExtractedImageHit = {
  dataUrl?: string;
  url?: string;
};

export type ResultImageItem = {
  url: string;
  label: string;
  downloadUrl?: string;
  size?: string | null;
  fallbackUrls?: string[];
};

export type ImageGenerationHistoryBatch = {
  requestId: string;
  prompt: string;
  /** Raw persisted backend mode; history may predate the current RequestMode union. */
  mode: string;
  size?: string | null;
  batchCount?: number | null;
  sourceImageCount?: number | null;
  maskImageCount?: number | null;
  usedFallback?: boolean | null;
  createdAt?: string | null;
  images: ToolFileInfo[];
};

export type ImageGenerationHistoryPage = {
  total: number;
  list: ImageGenerationHistoryBatch[];
};

export type UserMessage = {
  id: string;
  role: "user";
  prompt: string;
  mode: RequestMode;
  images: string[];
  timestamp: number;
};

export type AssistantMessage = {
  id: string;
  role: "assistant";
  status: "loading" | "done" | "error";
  summary: string;
  text?: string;
  images: ResultImageItem[];
  error?: string;
  rawResponse?: unknown;
  timestamp: number;
};

export type GenerationMessage = UserMessage | AssistantMessage;
