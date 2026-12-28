/**
 * 会话时间线的行高缓存。
 *
 * 移植自 ZCode `v4/timelineRowHeightCache.ts`（纯数据结构，无 DOM / React 依赖）。
 *
 * 为什么需要它：`@tanstack/react-virtual` 自身的测量缓存按 itemKey 存，行卸载重挂
 * 不会丢；但 virtualizer 重建（rows 数组整体替换、组件重挂、错误态切换）会把缓存
 * 清回 `estimateSize` 的固定值，长会话里表现为滚动条跳动与吸底抖动。
 * 这里以 turn 的稳定 key 为索引再存一层，保证「行卸载重挂仍保留真实高度」。
 */

import { PersistentHeightCache } from "./heightCache";

/** 未测量行的兜底估计高度。 */
export const DEFAULT_ROW_HEIGHT_ESTIMATE_PX = 120;

/** 缓存上限：超长会话防内存膨胀；淘汰最久未写入的行。 */
const MAX_ROW_HEIGHT_CACHE_ENTRIES = 4000;

/** Callers must use one key type consistently; `Map` treats `1` and `"1"` as distinct keys. */
export type TimelineRowHeightCacheKey = string | number;

export class TimelineRowHeightCache {
  private readonly sizes = new Map<TimelineRowHeightCacheKey, number>();
  private readonly persistent: PersistentHeightCache | null;

  constructor(
    private readonly maxEntries: number = MAX_ROW_HEIGHT_CACHE_ENTRIES,
    persistentStorageKey?: string
  ) {
    // 持久化后刷新/切回会话首帧即真实行高，不再估算长高顶版面（屏闪根治）。
    this.persistent = persistentStorageKey
      ? new PersistentHeightCache(persistentStorageKey, maxEntries)
      : null;
  }

  get size(): number {
    return this.sizes.size;
  }

  /** 记录一次真实测量。重复写入会刷新淘汰顺序（活跃行不被淘汰）。 */
  set(key: TimelineRowHeightCacheKey, heightPx: number): void {
    // 非法高度不覆盖该 key 上一次的有效测量，避免折叠/不可见时的 0 污染缓存。
    if (!Number.isFinite(heightPx) || heightPx <= 0) {
      return;
    }
    // Map 迭代序 = 插入序；先删再插把该行移到「最新」端。
    this.sizes.delete(key);
    this.sizes.set(key, heightPx);
    if (typeof key === "string") {
      this.persistent?.set(key, heightPx, globalThis.innerWidth);
    }
    while (this.sizes.size > this.maxEntries) {
      const oldest = this.sizes.keys().next();
      if (oldest.done) break;
      this.sizes.delete(oldest.value);
    }
  }

  get(key: TimelineRowHeightCacheKey): number | undefined {
    return (
      this.sizes.get(key) ??
      (typeof key === "string"
        ? this.persistent?.get(key, globalThis.innerWidth)
        : undefined)
    );
  }

  /** `estimateSize` 入口：有测量用测量，无测量回落估计值。 */
  estimate(
    key: TimelineRowHeightCacheKey | undefined,
    fallbackPx: number = DEFAULT_ROW_HEIGHT_ESTIMATE_PX
  ): number {
    if (key === undefined) return fallbackPx;
    return this.get(key) ?? fallbackPx;
  }

  /** 仅显式重置时清空；切会话不清——key 已带 session 前缀，清了是屏闪自伤。 */
  clear(): void {
    this.sizes.clear();
    this.persistent?.clear();
  }
}
