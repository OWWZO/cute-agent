/**
 * 侧栏会话列表虚拟化的纯计算部分。
 *
 * 渲染接线在 ConversationSidebar 里（@tanstack/react-virtual，已有依赖）；
 * 这里只放可单测的窗口/估高/钉住行逻辑，避免为了测窗口计算去搭 DOM。
 */

/** 会话行高：行本身 h-8（32px）+ 行间距 gap-px（1px）。 */
export const SIDEBAR_ROW_HEIGHT_PX = 32;
export const SIDEBAR_ROW_GAP_PX = 1;
export const SIDEBAR_ROW_PITCH_PX = SIDEBAR_ROW_HEIGHT_PX + SIDEBAR_ROW_GAP_PX;

/** 子会话行高 h-8（32px），展开估高时按这个算。 */
export const SIDEBAR_CHILD_ROW_HEIGHT_PX = 32;

/**
 * 超过这个条数才虚拟化。阈值以下走原来的全量渲染：
 * 选中块的 layout 动画、Tab 顺序、滚动手感与改造前完全一致，
 * 典型会话量（几十条）不为虚拟化付出任何行为变化。
 */
export const SIDEBAR_VIRTUALIZE_THRESHOLD = 60;

/** 视口外预渲染行数，与 VirtualizedTurnList 的 ROW_OVERSCAN 一致。 */
export const SIDEBAR_ROW_OVERSCAN = 8;

export function shouldVirtualizeSidebarList(count: number): boolean {
  return count > SIDEBAR_VIRTUALIZE_THRESHOLD;
}

/**
 * 行高估计：折叠行是固定 pitch；展开子会话树时加上子行高度。
 * 子会话还没加载完（childCount=0）时按一行「加载中/无子会话」占位估，
 * 真实高度由 virtualizer 的 measureElement 动态修正，估偏只影响
 * 首次滚动条比例，不影响最终布局。
 */
export function estimateSidebarRowSize(options: {
  treeOpen: boolean;
  childCount: number;
}): number {
  if (!options.treeOpen) {
    return SIDEBAR_ROW_PITCH_PX;
  }
  const childRows = Math.max(1, options.childCount);
  return SIDEBAR_ROW_PITCH_PX + childRows * SIDEBAR_CHILD_ROW_HEIGHT_PX;
}

/**
 * 把必须常驻 DOM 的行（选中行、打开菜单的行、重命名中的行、
 * 当前聚焦的行）并入虚拟窗口：这些行滚出视口也不卸载，
 * 否则菜单/输入框会随滚动消失、焦点会丢、选中态无从渲染。
 * 返回去重、过滤越界、升序的 index 列表（DOM 顺序即列表顺序，
 * Tab 顺序不乱）。
 */
export function mergePinnedIndexes(
  windowIndexes: readonly number[],
  pinnedIndexes: readonly (number | null | undefined)[],
  count: number
): number[] {
  const merged = new Set<number>();
  for (const index of windowIndexes) {
    if (index >= 0 && index < count) {
      merged.add(index);
    }
  }
  for (const index of pinnedIndexes) {
    if (index != null && index >= 0 && index < count) {
      merged.add(index);
    }
  }
  return [...merged].sort((a, b) => a - b);
}

/** 按 sessionId 找行 index，找不到返回 null（钉住逻辑的输入）。 */
export function sessionIndexById(
  sessions: readonly { sessionId: string }[],
  sessionId: string | null | undefined
): number | null {
  if (!sessionId) {
    return null;
  }
  const index = sessions.findIndex((session) => session.sessionId === sessionId);
  return index >= 0 ? index : null;
}

/** 日期分组组头高：组间 16px 留白 + 11pt 组名 + 组名下 6px（P0 分组间距）。 */
export const SIDEBAR_GROUP_HEADER_HEIGHT_PX = 40;

export type SidebarSessionGroupKey = "pinned" | "today" | "yesterday" | "last7" | "earlier";

export const SIDEBAR_SESSION_GROUP_LABELS: Record<SidebarSessionGroupKey, string> = {
  pinned: "置顶",
  today: "今天",
  yesterday: "昨天",
  last7: "近 7 天",
  earlier: "更早",
};

export type SidebarListRow<T extends { sessionId: string }> =
  | {
      kind: "header";
      key: string;
      label: string;
      count: number;
      /** 分页还有未加载会话且本组可能继续增长：count 只是已加载数，
       *  渲染须带「+」，不能把首屏页大小（10）冒充组总数。 */
      countIncomplete: boolean;
    }
  | { kind: "session"; key: string; session: T };

/**
 * 按 lastActiveAt 的本地日历日分组。输入按活动时间倒序，置顶会话
 * 可能混在日期组中间，这里按组序稳定归拢、组内保持输入顺序，
 * 组头只出现一次；时间解析失败归入「更早」不丢行。
 */
export function groupSidebarSessions<
  T extends { sessionId: string; lastActiveAt?: string; pinnedAt?: string | null }
>(
  sessions: readonly T[],
  now: Date = new Date(),
  hasMore = false
): SidebarListRow<T>[] {
  const startOfDay = (d: Date) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
  const todayStart = startOfDay(now);
  const dayMs = 24 * 60 * 60 * 1000;
  const groupOf = (session: T): SidebarSessionGroupKey => {
    if (session.pinnedAt) return "pinned";
    const parsed = session.lastActiveAt ? Date.parse(session.lastActiveAt) : NaN;
    if (!Number.isFinite(parsed)) return "earlier";
    const diffDays = Math.round((todayStart - startOfDay(new Date(parsed))) / dayMs);
    if (diffDays <= 0) return "today";
    if (diffDays === 1) return "yesterday";
    if (diffDays <= 7) return "last7";
    return "earlier";
  };
  // 输入是活动时间序，置顶会话会混在日期组中间：按组序稳定归拢
  // （组内保持输入顺序），否则同一组头会重复出现（今天/置顶/今天）。
  // 同一 sessionId 重复出现只留第一行，组头计数随之去重。
  const groupOrder: SidebarSessionGroupKey[] = [
    "pinned",
    "today",
    "yesterday",
    "last7",
    "earlier",
  ];
  const seen = new Set<string>();
  const byGroup = new Map<SidebarSessionGroupKey, T[]>();
  for (const session of sessions) {
    if (!session.sessionId || seen.has(session.sessionId)) continue;
    seen.add(session.sessionId);
    const group = groupOf(session);
    const bucket = byGroup.get(group);
    if (bucket) bucket.push(session);
    else byGroup.set(group, [session]);
  }
  // 未加载的会话比已加载的都旧（活动时间倒序分页）：日期组里只有
  // 最后一个已出现的组可能继续增长，更早的组已被后一组封口、计数
  // 即总数；置顶组例外，更旧的置顶会话可能还没加载进来。
  const presentDateGroups = groupOrder.filter(
    (group) => group !== "pinned" && byGroup.get(group)?.length
  );
  const lastDateGroup = presentDateGroups[presentDateGroups.length - 1];
  const rows: SidebarListRow<T>[] = [];
  for (const group of groupOrder) {
    const bucket = byGroup.get(group);
    if (!bucket?.length) continue;
    rows.push({
      kind: "header",
      key: `group-${group}`,
      label: SIDEBAR_SESSION_GROUP_LABELS[group],
      count: bucket.length,
      countIncomplete:
        hasMore && (group === "pinned" || group === lastDateGroup),
    });
    for (const session of bucket) {
      rows.push({ kind: "session", key: session.sessionId, session });
    }
  }
  return rows;
}
