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

export const checkerboardStyle = {
  backgroundImage:
    "linear-gradient(45deg, #f1f5f9 25%, transparent 25%), linear-gradient(-45deg, #f1f5f9 25%, transparent 25%), linear-gradient(45deg, transparent 75%, #f1f5f9 75%), linear-gradient(-45deg, transparent 75%, #f1f5f9 75%)",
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

export function resolveDownloadUrl(fileInfo: ToolFileInfo): string {
  return normalizeFileUrlForBrowser(
    fileInfo.downloadUrl ||
    fileInfo.ossUrl ||
    fileInfo.previewUrl ||
    fileInfo.domainUrl ||
    ""
  );
}

