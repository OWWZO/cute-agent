import { describe, expect, it, vi } from "vitest";

import {
  anchoredScrollTop,
  deliverViewerReady,
  firstVisibleRowIndex,
  shouldPreserveScrollOnPrepend,
  virtualRowOffset,
} from "./VirtualizedTurnList";

describe("VirtualizedTurnList geometry", () => {
  it("positions rows relative to a list shifted by the header slot", () => {
    expect(virtualRowOffset(420, 120)).toBe(300);
    expect(virtualRowOffset(120, 0)).toBe(120);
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
