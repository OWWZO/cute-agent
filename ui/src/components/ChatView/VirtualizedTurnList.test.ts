import { describe, expect, it, vi } from "vitest";

import {
  anchoredScrollTop,
  deliverViewerReady,
  firstVisibleRowIndex,
  firstVisibleVirtualRow,
  partitionResidentTail,
  frozenBottomScrollTop,
  shouldAnchorBottomOnLayout,
  shouldConvergeSession,
  shouldPreserveScrollOnPrepend,
  stagedTailStartIndex,
  virtualRowOffset,
} from "./VirtualizedTurnList";

describe("VirtualizedTurnList geometry", () => {
  it("positions rows relative to a list shifted by the header slot", () => {
    expect(virtualRowOffset(420, 120)).toBe(300);
    expect(virtualRowOffset(120, 0)).toBe(120);
  });
});

describe("resident timeline tail", () => {
  it("keeps the newest turn out of the virtual list before and after completion", () => {
    const running = [{ key: "turn-1", status: "RUNNING" }];
    const completed = [{ key: "turn-1", status: "COMPLETED" }];

    expect(partitionResidentTail(running)).toEqual({
      virtualTurns: [],
      residentTurns: running,
    });
    expect(partitionResidentTail(completed)).toEqual({
      virtualTurns: [],
      residentTurns: completed,
    });
  });

  it("keeps older turns virtualized", () => {
    const turns = [{ key: "turn-1" }, { key: "turn-2" }, { key: "turn-3" }];

    expect(partitionResidentTail(turns)).toEqual({
      virtualTurns: [turns[0]],
      residentTurns: [turns[1], turns[2]],
    });
  });

  it("sending a new turn does not move the previous turn into the virtual list", () => {
    const before = [{ key: "turn-1" }, { key: "turn-2" }];
    const after = [...before, { key: "turn-3" }];

    // turn-2 发送前后都在常驻区，父节点不变，智能界面不重挂。
    expect(partitionResidentTail(before).residentTurns).toContain(before[1]);
    expect(partitionResidentTail(after).residentTurns).toContain(before[1]);
    expect(partitionResidentTail(after).virtualTurns).not.toContain(before[1]);
  });
});

describe("VirtualizedTurnList ready callback", () => {
  it("delivers the handle when onReady arrives after mount", () => {
    const scrollToIndex = vi.fn();
    const onReady = vi.fn();

    expect(deliverViewerReady(undefined, scrollToIndex)).toBe(false);
    expect(deliverViewerReady(onReady, scrollToIndex)).toBe(true);
    expect(onReady).toHaveBeenCalledWith({ scrollToIndex });
  });
});

describe("load older scroll anchor", () => {
  it("detects a prepend and compensates the new content height", () => {
    expect(shouldPreserveScrollOnPrepend("turn-3", "turn-1", 12, 20, true)).toBe(true);
    expect(anchoredScrollTop(100, 1000, 1600)).toBe(700);
  });

  it("does not move the viewport when rows are appended", () => {
    expect(shouldPreserveScrollOnPrepend("turn-1", "turn-1", 12, 13, true)).toBe(false);
    expect(shouldPreserveScrollOnPrepend("turn-1", "turn-2", 12, 11, true)).toBe(false);
    expect(shouldPreserveScrollOnPrepend("turn-1", "turn-2", 12, 13, false)).toBe(false);
  });

  it("anchors on the first row that is actually visible, not the overscan row", () => {
    // overscan 行在视口上方，锚点必须是底部越过视口顶部的第一行。
    const mounted = [
      { index: 4, bottom: -3200 },
      { index: 5, bottom: -2900 },
      { index: 12, bottom: 60 },
      { index: 13, bottom: 543 },
    ];
    expect(firstVisibleRowIndex(mounted, 0)).toBe(12);
    expect(firstVisibleRowIndex([{ index: 3, bottom: -1 }], 0)).toBeNull();
  });
});

describe("scroll stability", () => {
  it("finds first visible row from virtual positions without DOM", () => {
    const rows = [
      { index: 4, start: 0, size: 300 },
      { index: 5, start: 300, size: 300 },
      { index: 6, start: 600, size: 400 },
    ];
    // start 已含 header margin：scrollTop 650 落在第 6 行内 50px。
    expect(firstVisibleVirtualRow(rows, 650, 100)).toEqual({
      index: 6,
      top: -50,
    });
    expect(firstVisibleVirtualRow(rows, 0, 0)).toEqual({ index: 4, top: 0 });
    expect(firstVisibleVirtualRow(rows, 2000, 0)).toBeNull();
    expect(firstVisibleVirtualRow([], 0, 0)).toBeNull();
  });
});

describe("staged tail rendering on session switch", () => {
  it("only mounts the last few virtual rows first", () => {
    expect(stagedTailStartIndex(0)).toBe(0);
    expect(stagedTailStartIndex(3)).toBe(0);
    expect(stagedTailStartIndex(4)).toBe(0);
    expect(stagedTailStartIndex(20)).toBe(16);
  });
});

describe("session switch convergence (freeze anchor)", () => {
  it("engages for <=2-turn sessions where virtual items are empty", () => {
    expect(shouldConvergeSession(null, "b:rows", 1)).toBe(true);
    expect(shouldConvergeSession("a:rows", "b:rows", 2)).toBe(true);
    expect(shouldConvergeSession("a:rows", "b:rows", 12)).toBe(true);
  });
  it("does not converge same-session remount or empty session", () => {
    expect(shouldConvergeSession("b:rows", "b:rows", 2)).toBe(false);
    expect(shouldConvergeSession("a:rows", "b:rows", 0)).toBe(false);
  });
  it("freezes at first-frame bottom and lands at bottom", () => {
    expect(frozenBottomScrollTop(3000, 800)).toBe(2200);
    expect(frozenBottomScrollTop(500, 800)).toBe(0);
  });
  it("anchors pure-text sessions on layout, never chases compiling placeholders", () => {
    // 纯文本/缓存视图全就绪：绘制前锚底，首帧即底部不延迟跳底。
    expect(shouldAnchorBottomOnLayout({ converging: true, revealed: false, placeholderCount: 0 })).toBe(true);
    // 界面编译占位中：不追底，走冻结锚点防顶走上方回复。
    expect(shouldAnchorBottomOnLayout({ converging: true, revealed: false, placeholderCount: 2 })).toBe(false);
    // 已揭示/用户接管或非收敛：不抢滚动位置。
    expect(shouldAnchorBottomOnLayout({ converging: true, revealed: true, placeholderCount: 0 })).toBe(false);
    expect(shouldAnchorBottomOnLayout({ converging: false, revealed: false, placeholderCount: 0 })).toBe(false);
  });
});
