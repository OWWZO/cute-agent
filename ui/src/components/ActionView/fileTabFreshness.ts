import type { WorkspaceFileItem } from "./workspaceFiles";

/**
 * catalog 命中是否构成「文件当前可读」的健康事实：明确没被标记
 * missing，且带可用 URL。catalog 条目来自文件树 / stat，健康条目
 * 不带 missing 字段（undefined），所以不能用 `?? tab.missing`
 * 回落——那会让 tab 快照里的旧失败态盖过当前事实，修复后首次
 * 打开仍显示缓存报错，只能手动刷新。反过来只有身份、没有 URL
 * 的条目不构成健康事实，tab 的失败态要保留作解释。
 */
export function isHealthyCatalogHit(
  catalogHit?: WorkspaceFileItem
): boolean {
  if (!catalogHit || catalogHit.missing) {
    return false;
  }
  return Boolean(
    catalogHit.previewUrl || catalogHit.url || catalogHit.downloadUrl
  );
}

/**
 * 文件 tab 只是身份和兜底；URL 必须由最新 workspace catalog 解析。
 *
 * 工具卡里携带的是产物快照 URL，workspace catalog 里才是当前文件的版本化 URL。
 * 只要 catalog 命中，就以 catalog 为准；catalog 缺失时才保留 tab 的 fallback。
 * 健康命中同时清掉 tab 的旧 missing 失败态：失败结果不长期缓存，
 * 当前事实说文件可读就直接按可读渲染，不等手动刷新。
 */
export function mergeFileTabWithCatalog(
  tab: WorkspaceFileItem,
  catalogHit?: WorkspaceFileItem
): WorkspaceFileItem {
  if (!catalogHit) {
    return tab;
  }
  const healthy = isHealthyCatalogHit(catalogHit);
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
    missing: healthy ? false : (catalogHit.missing ?? tab.missing),
    missingReason: healthy
      ? undefined
      : catalogHit.missingReason || tab.missingReason,
    messageTime: catalogHit.messageTime || tab.messageTime,
  };
}

/**
 * 预览取数失败后自动重验（stat 拿新票 URL）的防循环守卫：
 * 同一文件一次打开周期只自动重试一次——每次 stat 都可能签发
 * 新票 URL，按 URL 计次会让持续失败变成无限重试循环。用户显式
 * 重新打开文件时清掉记录，失败结果不跨打开长期缓存。
 */
export function claimPreviewFailureRetry(
  attempted: Set<string>,
  fileKey: string
): boolean {
  if (!fileKey || attempted.has(fileKey)) {
    return false;
  }
  attempted.add(fileKey);
  return true;
}

export function clearPreviewFailureRetries(
  attempted: Set<string>,
  fileKey: string
): void {
  attempted.delete(fileKey);
}

/**
 * 预览重载代次按文件隔离：A 的慢刷新完成时只重挂 A，
 * 不能用全局代次把正在看的 B 一起重挂（丢滚动 / 选区）。
 * 返回新 Map 供 React state 不可变更新。
 */
export function reloadGenerationFor(
  generations: ReadonlyMap<string, number>,
  fileKey: string
): number {
  return generations.get(fileKey) ?? 0;
}

export function bumpReloadGeneration(
  generations: ReadonlyMap<string, number>,
  fileKey: string
): Map<string, number> {
  const next = new Map(generations);
  if (fileKey) {
    next.set(fileKey, reloadGenerationFor(generations, fileKey) + 1);
  }
  return next;
}

/**
 * 同文件刷新 / 重验的请求门：后发请求淘汰先发请求，
 * 慢的旧 stat 结果回来时直接丢弃，不覆盖新结果。
 * 不同文件各记各的，A 慢不淘汰 B、B 快不淘汰 A。
 */
export function claimPreviewRequest(
  inFlight: Map<string, number>,
  fileKey: string
): number {
  const token = (inFlight.get(fileKey) ?? 0) + 1;
  inFlight.set(fileKey, token);
  return token;
}

export function isLatestPreviewRequest(
  inFlight: ReadonlyMap<string, number>,
  fileKey: string,
  token: number
): boolean {
  return inFlight.get(fileKey) === token;
}

/**
 * 入场许可只认文件身份：首次打开新文件可淡入，
 * 刷新同文件 / 版本变化只换内容键重建渲染器，不重播入场。
 * 源码 / 预览切换不进任何一把键，靠 forceSource prop 分派，
 * 滚动容器与文件列表不因切模式重挂。
 */
export function previewEntranceKey(fileKey: string): string {
  return fileKey;
}

export function previewContentKey(
  fileKey: string,
  version: string | number | undefined,
  reloadGeneration: number
): string {
  return `${fileKey}-${version || ""}-${reloadGeneration}`;
}
