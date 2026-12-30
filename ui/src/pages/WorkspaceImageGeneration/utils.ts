import type {
  DecodeResult,
  ExtractedImageHit,
  ToolFileInfo,
} from "./types";
import {
  normalizeFileUrlForBrowser,
  normalizeToolBaseUrlForBrowser,
} from "@/utils/fileUrl";

const DATA_URL_RE = /^data:(image\/[a-z0-9.+-]+);base64,(.+)$/i;
const DATA_URL_IN_TEXT_RE =
  /data:image\/[a-z0-9.+-]+;base64,([A-Za-z0-9+/]+={0,2})/i;
const MARKDOWN_IMAGE_RE = /!\[[^\]]*]\((https?:\/\/[^)\s]+)\)/i;
const HTTP_IMAGE_RE = /https?:\/\/[^\s"'<>)]*\.(?:png|jpe?g|gif|webp|bmp|svg)(?:\?[^\s"'<>)]*)?/i;
const IMAGE_MAGIC_PREFIX_RE = /^(?:iVBOR|\/9j\/|R0lGOD|UklGR)/;
const BASE64_IMAGE_RE =
  /(?<![A-Za-z0-9+/])(?:iVBOR[A-Za-z0-9+/]{195,}={0,2}|\/9j\/[A-Za-z0-9+/]{196,}={0,2}|R0lGOD[A-Za-z0-9+/]{194,}={0,2}|UklGR[A-Za-z0-9+/]{195,}={0,2})/;

const MIME_EXTENSION_MAP: Record<string, string> = {
  "image/png": "png",
  "image/jpeg": "jpg",
  "image/gif": "gif",
  "image/webp": "webp",
  "image/bmp": "bmp",
  "image/svg+xml": "svg",
};

export const IMAGE_GENERATION_STORAGE_KEY = "workspace-image-generation:config";

/**
 * 比例 → size 映射（P1）：后端 generate 接口真支持 size 参数并透传上游，
 * 比例分段只改 config.size，不造假控件。风格无后端参数，不做风格 chips。
 */
export const IMAGE_RATIO_OPTIONS = [
  { ratio: "1:1", size: "1024x1024", shapeClassName: "h-3.5 w-3.5" },
  { ratio: "3:4", size: "768x1024", shapeClassName: "h-4 w-3" },
  { ratio: "16:9", size: "1536x864", shapeClassName: "h-2.5 w-4" },
] as const;

export function ratioForSize(size: string): string | null {
  return IMAGE_RATIO_OPTIONS.find((option) => option.size === size)?.ratio ?? null;
}

export const checkerboardStyle = {
  backgroundImage:
    "linear-gradient(45deg, #f5f5f7 25%, transparent 25%), linear-gradient(-45deg, #f5f5f7 25%, transparent 25%), linear-gradient(45deg, transparent 75%, #f5f5f7 75%), linear-gradient(-45deg, transparent 75%, #f5f5f7 75%)",
  backgroundSize: "16px 16px",
  backgroundPosition: "0 0, 0 8px, 8px -8px, -8px 0",
  backgroundColor: "#ffffff",
} as const;

export function buildDefaultToolBaseUrl(): string {
  return normalizeToolBaseUrlForBrowser(CUTE_TOOL_BASE_URL);
}

export function createLocalId(prefix: string): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return `${prefix}-${crypto.randomUUID()}`;
  }
  return `${prefix}-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

export function normalizeToDataUrl(rawText: string): DecodeResult {
  const raw = rawText.trim();
  if (!raw) {
    throw new Error("请输入 Base64 编码或 Data URL");
  }

  let mimeType = "image/png";
  let base64 = raw;
  const dataUrlMatch = raw.match(DATA_URL_RE);
  if (dataUrlMatch) {
    mimeType = dataUrlMatch[1].toLowerCase();
    base64 = dataUrlMatch[2];
  }

  base64 = base64.replace(/\s+/g, "");
  if (!/^[A-Za-z0-9+/=]+$/.test(base64)) {
    throw new Error("当前内容不是合法的 Base64 图片数据");
  }

  const fileExtension = MIME_EXTENSION_MAP[mimeType] || "png";
  return {
    dataUrl: `data:${mimeType};base64,${base64}`,
    mimeType,
    fileExtension,
    byteLength: estimateBase64Bytes(base64),
    base64Length: base64.length,
  };
}

export function estimateBase64Bytes(base64: string): number {
  const padding = (base64.match(/=+$/)?.[0].length || 0);
  return Math.max(0, Math.floor((base64.length * 3) / 4) - padding);
}

export function formatBytes(size?: number | null): string {
  const value = size || 0;
  if (value < 1024) {
    return `${value} B`;
  }
  if (value < 1024 * 1024) {
    return `${(value / 1024).toFixed(1)} KB`;
  }
  return `${(value / (1024 * 1024)).toFixed(2)} MB`;
}

export function findImageInText(text: string): ExtractedImageHit | null {
  if (!text) {
    return null;
  }

  const dataUrlMatch = DATA_URL_IN_TEXT_RE.exec(text);
  if (dataUrlMatch?.[1] && IMAGE_MAGIC_PREFIX_RE.test(dataUrlMatch[1])) {
    try {
      return { dataUrl: normalizeToDataUrl(dataUrlMatch[0]).dataUrl };
    } catch {
      // 忽略非法片段。
    }
  }

  const markdownMatch = text.match(MARKDOWN_IMAGE_RE);
  if (markdownMatch) {
    return { url: markdownMatch[1] };
  }

  const urlMatch = text.match(HTTP_IMAGE_RE);
  if (urlMatch) {
    return { url: urlMatch[0] };
  }

  const base64Match = text.match(BASE64_IMAGE_RE);
  if (base64Match) {
    try {
      return { dataUrl: normalizeToDataUrl(base64Match[0]).dataUrl };
    } catch {
      // 忽略非法片段。
    }
  }

  return null;
}

export function toPrettyJson(value: unknown): string {
  if (typeof value === "string") {
    return value;
  }
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

export async function fileToDataUrl(file: File): Promise<string> {
  return await new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error || new Error("读取图片失败"));
    reader.readAsDataURL(file);
  });
}

export async function loadImageElement(src: string): Promise<HTMLImageElement> {
  return await new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error("图片加载失败"));
    image.src = src;
  });
}

export async function resolveImageNaturalSize(src: string): Promise<{ width: number; height: number }> {
  const image = await loadImageElement(src);
  return {
    width: image.naturalWidth,
    height: image.naturalHeight,
  };
}

/** 超过这个像素量后按步长采样，避免一次读取几十 MB 的 imageData。 */
const CANVAS_FULL_SCAN_PIXEL_LIMIT = 1_000_000;
const CANVAS_SAMPLE_STRIDE = 4;

export function hasCanvasDrawing(canvas: HTMLCanvasElement): boolean {
  const width = canvas.width;
  const height = canvas.height;
  // 空画布调用 getImageData(0, 0, 0, 0) 会抛 IndexSizeError。
  if (width <= 0 || height <= 0) {
    return false;
  }
  const context = canvas.getContext("2d");
  if (!context) {
    return false;
  }

  try {
    if (width * height <= CANVAS_FULL_SCAN_PIXEL_LIMIT) {
      const { data } = context.getImageData(0, 0, width, height);
      for (let index = 3; index < data.length; index += 4) {
        if (data[index] > 0) {
          return true;
        }
      }
      return false;
    }

    // 大画布只抽样若干行 + 固定列步长；用户蒙版通常成片出现，不必全量扫描。
    for (let y = 0; y < height; y += CANVAS_SAMPLE_STRIDE) {
      const { data } = context.getImageData(0, y, width, 1);
      for (let x = 0; x < width; x += CANVAS_SAMPLE_STRIDE) {
        if (data[x * 4 + 3] > 0) {
          return true;
        }
      }
    }
    return false;
  } catch (error) {
    // tainted canvas 读取像素会抛 SecurityError；按「没有可导出的绘制」处理。
    console.warn("检测画布内容失败", error);
    return false;
  }
}

export async function buildMaskedComposite(options: {
  imageSrc: string;
  maskDataUrl: string;
  width: number;
  height: number;
}): Promise<string> {
  const image = await loadImageElement(options.imageSrc);
  const mask = await loadImageElement(options.maskDataUrl);
  const canvas = document.createElement("canvas");
  canvas.width = options.width || image.naturalWidth;
  canvas.height = options.height || image.naturalHeight;

  const context = canvas.getContext("2d");
  if (!context) {
    throw new Error("无法创建蒙版画布");
  }

  context.drawImage(image, 0, 0, canvas.width, canvas.height);
  context.drawImage(mask, 0, 0, canvas.width, canvas.height);
  return canvas.toDataURL("image/png");
}

export function resolvePreviewUrl(fileInfo: ToolFileInfo): string {
  return normalizeFileUrlForBrowser(
    fileInfo.previewUrl ||
    fileInfo.domainUrl ||
    fileInfo.downloadUrl ||
    fileInfo.ossUrl ||
    ""
  );
}

/**
 * 生成 size（"768x1024"）→ CSS aspect-ratio；解析不了返回 undefined，
 * 调用方回退方形容器但图片 object-contain，永不裁切。
 */
export function aspectRatioForSize(
  size?: string | null
): string | undefined {
  const match = /^\s*(\d+)\s*[x×]\s*(\d+)\s*$/i.exec(size || "");
  if (!match) return undefined;
  const width = Number(match[1]);
  const height = Number(match[2]);
  return width > 0 && height > 0 ? `${width} / ${height}` : undefined;
}

/**
 * 历史图全部候选地址（预览→下载→OSS→域名，去重保序）：旧批次
 * previewUrl 常是过期签名/已下线域名，单地址失败就判失效是误判，
 * 卡片按序逐个试，全败才切失效占位。
 */
export function resolveImageFallbackUrls(fileInfo: ToolFileInfo): string[] {
  const seen = new Set<string>();
  const urls: string[] = [];
  for (const raw of [
    fileInfo.previewUrl,
    fileInfo.downloadUrl,
    fileInfo.ossUrl,
    fileInfo.domainUrl,
  ]) {
    const url = normalizeFileUrlForBrowser(raw || "");
    if (url && !seen.has(url)) {
      seen.add(url);
      urls.push(url);
    }
  }
  return urls;
}

export function resolveDownloadUrl(fileInfo: ToolFileInfo): string {
  return normalizeFileUrlForBrowser(
    fileInfo.downloadUrl ||
    fileInfo.ossUrl ||
    fileInfo.previewUrl ||
    fileInfo.domainUrl ||
    ""
  );
}


export type TimestampedResultImage = {
  url: string;
  createdAt?: number | string | null;
};

function normalizeEpoch(value: number): number {
  // 秒级时间戳（10 位量级）补成毫秒；毫秒级原样。
  return Math.abs(value) < 10_000_000_000 ? value * 1000 : value;
}

/**
 * 统一生图时间戳到毫秒：会话消息是 Date.now() 毫秒数，历史批次是后端
 * LocalDateTime 序列化字符串（无时区，按本地时间解析，与会话同一时钟）。
 * 纯数字字符串与秒级数字一并归一；缺失或解析不了返回 null。
 */
export function parseImageCreatedAt(
  value: number | string | null | undefined
): number | null {
  if (value == null) {
    return null;
  }
  if (typeof value === "number") {
    return Number.isFinite(value) ? normalizeEpoch(value) : null;
  }
  const raw = value.trim();
  if (!raw) {
    return null;
  }
  if (/^-?\d+(\.\d+)?$/.test(raw)) {
    return normalizeEpoch(Number(raw));
  }
  const parsed = Date.parse(raw.replace(/^(\d{4}-\d{2}-\d{2}) (\d)/, "$1T$2"));
  return Number.isNaN(parsed) ? null : parsed;
}

/**
 * 合并会话新图与历史图：按 url 去重（同一张图保留时间最新的一份，
 * 时间相同保留先传入的，即会话优先），再按 createdAt 降序——
 * 会话消息本身是旧→新，直接拼接会把刚生成的新图压到后面。
 * 时间缺失或解析不了的沉底，同时间保持传入顺序。不改动入参。
 */
export function mergeResultImagesByRecency<
  T extends ReadonlyArray<readonly TimestampedResultImage[]>,
>(...groups: T): Array<T[number][number]> {
  const byUrl = new Map<
    string,
    { item: T[number][number]; time: number | null; order: number }
  >();
  let order = 0;
  for (const group of groups) {
    for (const item of group) {
      const time = parseImageCreatedAt(item.createdAt);
      const existing = byUrl.get(item.url);
      if (
        !existing ||
        (time ?? Number.NEGATIVE_INFINITY) >
          (existing.time ?? Number.NEGATIVE_INFINITY)
      ) {
        byUrl.set(item.url, { item, time, order: existing?.order ?? order });
      }
      order += 1;
    }
  }
  return [...byUrl.values()]
    .sort((a, b) => {
      if (a.time == null && b.time == null) {
        return a.order - b.order;
      }
      if (a.time == null) {
        return 1;
      }
      if (b.time == null) {
        return -1;
      }
      return b.time - a.time || a.order - b.order;
    })
    .map(({ item }) => item);
}

export type ImageHistorySectionState = "list" | "loading" | "error" | "empty";

/**
 * 「我的图片」区状态：无图时也必须有明确状态（加载/错误/空），
 * 不能整块不渲染留半屏空白；有图或生成中时历史刷新错误只作横幅，
 * 不吞掉已有图片。
 */
export function imageHistorySectionState(input: {
  imageCount: number;
  isGenerating: boolean;
  historyLoading: boolean;
  historyError: string;
}): ImageHistorySectionState {
  if (input.imageCount > 0 || input.isGenerating) return "list";
  if (input.historyLoading) return "loading";
  if (input.historyError) return "error";
  return "empty";
}
