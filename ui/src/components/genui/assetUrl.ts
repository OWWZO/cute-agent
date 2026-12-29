import {
  isSafeBrowserUrl,
  isToolFilePath,
  normalizeFileUrlForBrowser,
} from "@/utils/fileUrl";
import { normalizeRelativePath } from "@/utils/taskArtifacts";

const SAFE_ASSET_PROTOCOLS = ["http:", "https:", "blob:", "data:"] as const;

function isBrowserReachableUrl(value: string): boolean {
  return /^(?:https?:)?\/\//i.test(value);
}

/**
 * Model3D / media src 来自模型输出：可能是 preview URL、homePath
 * 或本地路径。URL 只做同源改写（1601 旧址，阶段3/5 删）；
 * homePath 不在这里拼 preview 地址——调用方按 homePath stat
 * 拿后端 previewUrl（见 genUiAssetHomePath）。裸文件名不再
 * basename 猜目录，返回空走缺失态。
 */
export function resolveGenUiAssetUrl(raw?: string | null): string {
  const value = (raw || "").trim();
  if (!value) {
    return "";
  }
  if (!isSafeBrowserUrl(value, SAFE_ASSET_PROTOCOLS)) {
    return "";
  }
  if (/^(?:blob:|data:)/i.test(value)) {
    return value;
  }
  if (isBrowserReachableUrl(value) || isToolFilePath(value)) {
    return normalizeFileUrlForBrowser(value);
  }
  return "";
}

/**
 * src 是 homePath 身份时返回归一后的 homePath，供 stat 换 previewUrl。
 * 绝对宿主路径 / 裸文件名 / 越界路径都不是身份，返回空不猜。
 */
export function genUiAssetHomePath(raw?: string | null): string {
  const value = (raw || "").trim();
  if (!value || !isSafeBrowserUrl(value, SAFE_ASSET_PROTOCOLS)) {
    return "";
  }
  if (
    /^(?:blob:|data:)/i.test(value) ||
    isBrowserReachableUrl(value) ||
    isToolFilePath(value) ||
    /^[a-z]:[\\/]/i.test(value) ||
    value.startsWith("/")
  ) {
    return "";
  }
  const homePath = normalizeRelativePath(value);
  // 裸文件名没有目录身份，stat 只会命中 Home 根同名文件，属于猜测。
  return homePath.includes("/") ? homePath : "";
}
