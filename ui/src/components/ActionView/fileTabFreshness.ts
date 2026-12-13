import type { WorkspaceFileItem } from "./workspaceFiles";

/**
 * 文件 tab 只是身份和兜底；URL 必须由最新 workspace catalog 解析。
 *
 * 工具卡里携带的是产物快照 URL，workspace catalog 里才是当前文件的版本化 URL。
 * 只要 catalog 命中，就以 catalog 为准；catalog 缺失时才保留 tab 的 fallback。
 */
export function mergeFileTabWithCatalog(
  tab: WorkspaceFileItem,
  catalogHit?: WorkspaceFileItem
): WorkspaceFileItem {
  if (!catalogHit) {
    return tab;
  }
  return {
    ...tab,
    name: catalogHit.name || tab.name,
    url: catalogHit.url || tab.url,
    previewUrl: catalogHit.previewUrl || catalogHit.url || tab.previewUrl,
    downloadUrl:
      catalogHit.downloadUrl || catalogHit.url || tab.downloadUrl,
    type: catalogHit.type || tab.type,
    size: catalogHit.size ?? tab.size,
    version: catalogHit.version ?? tab.version,
    modifiedAt: catalogHit.modifiedAt ?? tab.modifiedAt,
    mimeType: catalogHit.mimeType ?? tab.mimeType,
    resourceKey: catalogHit.resourceKey || tab.resourceKey,
    relativePath: catalogHit.relativePath || tab.relativePath,
    originFileName: catalogHit.originFileName || tab.originFileName,
    missing: catalogHit.missing ?? tab.missing,
    missingReason: catalogHit.missingReason || tab.missingReason,
    messageTime: catalogHit.messageTime || tab.messageTime,
    task: tab.task || catalogHit.task,
  };
}
