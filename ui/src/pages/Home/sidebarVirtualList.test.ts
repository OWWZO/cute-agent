import { describe, expect, it } from "vitest";

import {
  estimateSidebarRowSize,
  groupSidebarSessions,
  mergePinnedIndexes,
  sessionIndexById,
  shouldVirtualizeSidebarList,
  SIDEBAR_CHILD_ROW_HEIGHT_PX,
  SIDEBAR_GROUP_HEADER_HEIGHT_PX,
  SIDEBAR_ROW_PITCH_PX,
  SIDEBAR_VIRTUALIZE_THRESHOLD,
} from "./sidebarVirtualList";

describe("shouldVirtualizeSidebarList", () => {
  it("阈值及以下全量渲染（行为与改造前一致），超过才虚拟化", () => {
    expect(shouldVirtualizeSidebarList(0)).toBe(false);
    expect(shouldVirtualizeSidebarList(1)).toBe(false);
    expect(shouldVirtualizeSidebarList(SIDEBAR_VIRTUALIZE_THRESHOLD)).toBe(
      false
    );
    expect(
      shouldVirtualizeSidebarList(SIDEBAR_VIRTUALIZE_THRESHOLD + 1)
    ).toBe(true);
    expect(shouldVirtualizeSidebarList(500)).toBe(true);
  });
});

describe("estimateSidebarRowSize", () => {
  it("折叠行是固定 pitch（行高 + 行间距）", () => {
    expect(estimateSidebarRowSize({ treeOpen: false, childCount: 0 })).toBe(
      SIDEBAR_ROW_PITCH_PX
    );
    // 没展开时子会话数量不影响估高
    expect(estimateSidebarRowSize({ treeOpen: false, childCount: 5 })).toBe(
      SIDEBAR_ROW_PITCH_PX
    );
  });

  it("展开行按子行数加高，未加载完按一行占位", () => {
    expect(estimateSidebarRowSize({ treeOpen: true, childCount: 0 })).toBe(
      SIDEBAR_ROW_PITCH_PX + SIDEBAR_CHILD_ROW_HEIGHT_PX
    );
    expect(estimateSidebarRowSize({ treeOpen: true, childCount: 3 })).toBe(
      SIDEBAR_ROW_PITCH_PX + 3 * SIDEBAR_CHILD_ROW_HEIGHT_PX
    );
  });
});

describe("mergePinnedIndexes", () => {
  it("窗口外钉住行并入结果，升序去重", () => {
    expect(mergePinnedIndexes([10, 11, 12], [0, 12, 99], 100)).toEqual([
      0, 10, 11, 12, 99,
    ]);
  });

  it("null/undefined 与越界 index 被过滤", () => {
    expect(
      mergePinnedIndexes([0, 1], [null, undefined, -1, 2, 100], 2)
    ).toEqual([0, 1]);
    expect(mergePinnedIndexes([], [null], 0)).toEqual([]);
  });

  it("没有钉住行时原样返回窗口", () => {
    expect(mergePinnedIndexes([3, 4, 5], [], 10)).toEqual([3, 4, 5]);
  });
});

describe("sessionIndexById", () => {
  const sessions = [
    { sessionId: "a" },
    { sessionId: "b" },
    { sessionId: "c" },
  ];

  it("找到返回 index，找不到/空 id 返回 null", () => {
    expect(sessionIndexById(sessions, "b")).toBe(1);
    expect(sessionIndexById(sessions, "missing")).toBeNull();
    expect(sessionIndexById(sessions, null)).toBeNull();
    expect(sessionIndexById(sessions, undefined)).toBeNull();
    expect(sessionIndexById([], "a")).toBeNull();
  });
});

describe("groupSidebarSessions", () => {
  it("按本地日历日切今天/昨天/近7天/更早，组头作行、顺序不重排", () => {
    const now = new Date(2026, 11, 21, 23, 0);
    const rows = groupSidebarSessions(
      [
        { sessionId: "a", lastActiveAt: new Date(2026, 11, 21, 1).toISOString() },
        { sessionId: "b", lastActiveAt: new Date(2026, 11, 20, 23).toISOString() },
        { sessionId: "c", lastActiveAt: new Date(2026, 11, 15, 12).toISOString() },
        { sessionId: "d", lastActiveAt: new Date(2026, 10, 1, 12).toISOString() },
        { sessionId: "e", lastActiveAt: "not-a-date" },
      ],
      now
    );
    expect(rows.map((r) => (r.kind === "header" ? r.label : r.session.sessionId))).toEqual([
      "今天", "a", "昨天", "b", "近 7 天", "c", "更早", "d", "e",
    ]);
  });

  it("置顶会话进「置顶」组且在日期组之前", () => {
    const now = new Date(2026, 11, 21, 23, 0);
    const rows = groupSidebarSessions(
      [
        {
          sessionId: "pinned-old",
          lastActiveAt: new Date(2026, 10, 1, 12).toISOString(),
          pinnedAt: new Date(2026, 11, 21, 22).toISOString(),
        },
        { sessionId: "today", lastActiveAt: new Date(2026, 11, 21, 1).toISOString() },
      ],
      now
    );
    expect(rows.map((r) => (r.kind === "header" ? r.label : r.session.sessionId))).toEqual([
      "置顶", "pinned-old", "今天", "today",
    ]);
  });
});

describe("groupSidebarSessions 重复标签", () => {
  it("置顶会话混在活动序里时组头不重复，置顶组仍在最前", () => {
    const now = new Date(2026, 11, 21, 23, 0);
    const rows = groupSidebarSessions(
      [
        { sessionId: "today-a", lastActiveAt: new Date(2026, 11, 21, 10).toISOString() },
        {
          sessionId: "pinned",
          lastActiveAt: new Date(2026, 11, 21, 9).toISOString(),
          pinnedAt: new Date(2026, 11, 21, 9).toISOString(),
        },
        { sessionId: "today-b", lastActiveAt: new Date(2026, 11, 21, 8).toISOString() },
        { sessionId: "old", lastActiveAt: new Date(2026, 10, 1, 8).toISOString() },
      ],
      now
    );
    expect(rows.map((r) => (r.kind === "header" ? r.label : r.session.sessionId))).toEqual([
      "置顶", "pinned", "今天", "today-a", "today-b", "更早", "old",
    ]);
  });

  it("同一会话重复出现时只保留一行", () => {
    const now = new Date(2026, 11, 21, 23, 0);
    const rows = groupSidebarSessions(
      [
        { sessionId: "a", lastActiveAt: new Date(2026, 11, 21, 10).toISOString() },
        { sessionId: "a", lastActiveAt: new Date(2026, 11, 21, 9).toISOString() },
      ],
      now
    );
    expect(rows.filter((r) => r.kind === "session")).toHaveLength(1);
    expect(rows[0]).toMatchObject({ kind: "header", count: 1 });
  });
});

describe("group header count", () => {
  it("组头带数量且分组高度 40", () => {
    const now = new Date(2026, 11, 23, 12);
    const rows = groupSidebarSessions(
      [
        { sessionId: "a", lastActiveAt: new Date(2026, 11, 23, 9).toISOString() },
        { sessionId: "b", lastActiveAt: new Date(2026, 11, 23, 8).toISOString() },
      ],
      now
    );
    expect(rows[0]).toMatchObject({ kind: "header", count: 2 });
    expect(SIDEBAR_GROUP_HEADER_HEIGHT_PX).toBe(40);
  });
});

describe("侧栏计数停在首屏页大小回归", () => {
  it("hasMore 时可能继续增长的组头标记 countIncomplete，已封口组不标", () => {
    const now = new Date(2026, 11, 23, 12);
    const rows = groupSidebarSessions(
      [
        { sessionId: "p", pinnedAt: new Date(2026, 11, 20).toISOString(), lastActiveAt: new Date(2026, 11, 20).toISOString() },
        { sessionId: "a", lastActiveAt: new Date(2026, 11, 23, 9).toISOString() },
        { sessionId: "b", lastActiveAt: new Date(2026, 11, 22, 9).toISOString() },
      ],
      now,
      true
    );
    const headers = rows.filter((r) => r.kind === "header");
    // 置顶可能有更旧的未加载；今天已被昨天封口；昨天是末组可能继续增长
    expect(headers.map((h) => [h.label, h.countIncomplete])).toEqual([
      ["置顶", true],
      ["今天", false],
      ["昨天", true],
    ]);
  });
  it("无 hasMore 时计数即总数，不标 incomplete", () => {
    const now = new Date(2026, 11, 23, 12);
    const rows = groupSidebarSessions(
      [{ sessionId: "a", lastActiveAt: new Date(2026, 11, 23, 9).toISOString() }],
      now
    );
    expect(rows[0]).toMatchObject({ kind: "header", count: 1, countIncomplete: false });
  });
});
