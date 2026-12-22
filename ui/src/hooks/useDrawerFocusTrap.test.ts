import { describe, expect, it } from "vitest";

import { nextTrapIndex } from "./useDrawerFocusTrap";

describe("nextTrapIndex", () => {
  it("Tab 在末尾环绕到首个，Shift+Tab 在首个环绕到末尾", () => {
    expect(nextTrapIndex({ currentIndex: 2, count: 3, shiftKey: false })).toBe(0);
    expect(nextTrapIndex({ currentIndex: 0, count: 3, shiftKey: true })).toBe(2);
    expect(nextTrapIndex({ currentIndex: 0, count: 3, shiftKey: false })).toBe(1);
  });

  it("焦点不在容器内时按方向落到首/尾，空容器返回 null", () => {
    expect(nextTrapIndex({ currentIndex: -1, count: 3, shiftKey: false })).toBe(0);
    expect(nextTrapIndex({ currentIndex: -1, count: 3, shiftKey: true })).toBe(2);
    expect(nextTrapIndex({ currentIndex: 0, count: 0, shiftKey: false })).toBeNull();
  });
});
