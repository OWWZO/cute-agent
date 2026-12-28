/**
 * 高度持久化缓存：智能界面块高与会话行高跨刷新/切会话保留。
 * 治切换屏闪根因——回访会话首帧就是真实高度，不再从估算值长到真实值顶版面。
 * 按内容键 + 宽度档存 localStorage；宽度档差超过一档视为失效（侧栏折叠/窗口大改后旧高不可信）。
 */
export function widthBucket(widthPx: number): number {
  if (!Number.isFinite(widthPx) || widthPx <= 0) return 0;
  return Math.round(widthPx / 80);
}

interface HeightEntry { h: number; w: number }

export class PersistentHeightCache {
  private readonly entries = new Map<string, HeightEntry>();
  private saveTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(
    private readonly storageKey: string,
    private readonly maxEntries: number = 600,
  ) {
    try {
      const raw = globalThis.localStorage?.getItem(storageKey);
      if (raw) {
        const parsed = JSON.parse(raw) as [string, HeightEntry][];
        for (const [key, entry] of parsed) {
          if (entry && Number.isFinite(entry.h) && entry.h > 0) {
            this.entries.set(key, entry);
          }
        }
      }
    } catch { /* 存储不可用时退化为内存缓存 */ }
  }

  get size(): number { return this.entries.size; }

  get(key: string, widthPx?: number): number | undefined {
    const entry = this.entries.get(key);
    if (!entry) return undefined;
    if (widthPx !== undefined && entry.w !== 0) {
      if (Math.abs(widthBucket(widthPx) - entry.w) > 1) return undefined;
    }
    return entry.h;
  }

  set(key: string, heightPx: number, widthPx?: number): void {
    if (!Number.isFinite(heightPx) || heightPx <= 0) return;
    this.entries.delete(key);
    this.entries.set(key, { h: Math.round(heightPx), w: widthBucket(widthPx ?? 0) });
    while (this.entries.size > this.maxEntries) {
      const oldest = this.entries.keys().next();
      if (oldest.done) break;
      this.entries.delete(oldest.value);
    }
    this.scheduleSave();
  }

  clear(): void {
    this.entries.clear();
    try { globalThis.localStorage?.removeItem(this.storageKey); } catch { /* ignore */ }
  }

  private scheduleSave(): void {
    if (this.saveTimer) return;
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      try {
        globalThis.localStorage?.setItem(
          this.storageKey,
          JSON.stringify([...this.entries]),
        );
      } catch { /* 配额满等情况静默退化 */ }
    }, 250);
  }
}

/**
 * 首次估高按组件类型：图表/表格/表单各有典型高，替代行数×6 封顶 560
 * （50 行看板估 300 真实常 800–1500，是屏闪主因）。仅兜底，持久化命中后不用。
 */
export function estimateCuteUiBlockHeight(code: string): number {
  const count = (pattern: RegExp) => (code.match(pattern) ?? []).length;
  let height = 120;
  height += Math.min(2, count(/Chart|GraphView|Heatmap|Funnel/g)) * 340;
  height += Math.min(2, count(/Table|DataGrid/g)) * 300;
  height += Math.min(2, count(/Form|TextInput|Select|DatePicker/g)) * 120;
  height += Math.min(4, count(/MetricCard|StatCard|Card/g)) * 90;
  height += Math.min(3, count(/List|Timeline|Steps/g)) * 140;
  if (height === 120) {
    height = Math.max(160, code.split("\n").length * 8);
  }
  return Math.min(1600, Math.max(160, height));
}
