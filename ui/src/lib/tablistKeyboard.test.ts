import { describe, expect, it, vi } from "vitest";

import { handleTablistKeyDown, nextTabIndex } from "./tablistKeyboard";

describe("nextTabIndex", () => {
  it("左右方向键环绕，Home/End 跳首尾", () => {
    expect(nextTabIndex({ currentIndex: 0, key: "ArrowRight", tabCount: 3 })).toBe(1);
    expect(nextTabIndex({ currentIndex: 2, key: "ArrowRight", tabCount: 3 })).toBe(0);
    expect(nextTabIndex({ currentIndex: 0, key: "ArrowLeft", tabCount: 3 })).toBe(2);
    expect(nextTabIndex({ currentIndex: 1, key: "Home", tabCount: 3 })).toBe(0);
    expect(nextTabIndex({ currentIndex: 1, key: "End", tabCount: 3 })).toBe(2);
  });

  it("非导航键与越界下标不处理", () => {
    expect(nextTabIndex({ currentIndex: 0, key: "Enter", tabCount: 3 })).toBeNull();
    expect(nextTabIndex({ currentIndex: 0, key: "Tab", tabCount: 3 })).toBeNull();
    expect(nextTabIndex({ currentIndex: 3, key: "ArrowRight", tabCount: 3 })).toBeNull();
    expect(nextTabIndex({ currentIndex: 0, key: "ArrowRight", tabCount: 0 })).toBeNull();
  });
});

describe("handleTablistKeyDown", () => {
  it("命中导航键时选中并聚焦目标 tab", () => {
    const focus = vi.fn();
    const tabs = [{ focus: vi.fn() }, { focus }, { focus: vi.fn() }];
    const currentTarget = {
      closest: () => ({
        querySelectorAll: () => tabs,
      }),
    } as unknown as HTMLElement;
    const onSelect = vi.fn();
    const preventDefault = vi.fn();

    const handled = handleTablistKeyDown(
      { key: "ArrowRight", preventDefault, currentTarget },
      { currentIndex: 0, tabCount: 3, onSelect }
    );

    expect(handled).toBe(true);
    expect(preventDefault).toHaveBeenCalledOnce();
    expect(onSelect).toHaveBeenCalledWith(1);
    expect(focus).toHaveBeenCalledOnce();
  });
});
