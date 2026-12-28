import { describe, expect, it } from "vitest";
import { shouldAnimateHeight } from "./SmoothHeight";

describe("shouldAnimateHeight", () => {
  it("首次挂载不播过渡，直接落定", () => {
    expect(shouldAnimateHeight(null, 320, false)).toBe(false);
  });

  it("流式小步增长播高度过渡", () => {
    expect(shouldAnimateHeight(320, 368, false)).toBe(true);
    expect(shouldAnimateHeight(368, 320, false)).toBe(true);
  });

  it("无变化与超大跳变不播过渡", () => {
    expect(shouldAnimateHeight(320, 321, false)).toBe(false);
    expect(shouldAnimateHeight(120, 1200, false)).toBe(false);
  });

  it("reduced-motion 时瞬时落定", () => {
    expect(shouldAnimateHeight(320, 368, true)).toBe(false);
  });
});
