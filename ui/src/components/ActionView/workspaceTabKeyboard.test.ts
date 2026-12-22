import { describe, expect, it } from "vitest";

import { resolveWorkspaceTabKeyboardIndex } from "./workspaceTabKeyboard";

describe("resolveWorkspaceTabKeyboardIndex", () => {
  it("左右方向键循环切换", () => {
    expect(resolveWorkspaceTabKeyboardIndex("ArrowRight", 0, 3)).toBe(1);
    expect(resolveWorkspaceTabKeyboardIndex("ArrowRight", 2, 3)).toBe(0);
    expect(resolveWorkspaceTabKeyboardIndex("ArrowLeft", 0, 3)).toBe(2);
    expect(resolveWorkspaceTabKeyboardIndex("ArrowLeft", 2, 3)).toBe(1);
  });

  it("Home/End 跳首尾", () => {
    expect(resolveWorkspaceTabKeyboardIndex("Home", 2, 3)).toBe(0);
    expect(resolveWorkspaceTabKeyboardIndex("End", 0, 3)).toBe(2);
  });

  it("无关按键与越界不拦截", () => {
    expect(resolveWorkspaceTabKeyboardIndex("Tab", 0, 3)).toBeNull();
    expect(resolveWorkspaceTabKeyboardIndex("ArrowRight", 0, 0)).toBeNull();
    expect(resolveWorkspaceTabKeyboardIndex("ArrowRight", 3, 3)).toBeNull();
    expect(resolveWorkspaceTabKeyboardIndex("ArrowRight", -1, 3)).toBeNull();
  });
});
