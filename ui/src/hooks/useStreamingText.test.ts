import { describe, expect, it } from "vitest";
import {
  resolveStreamingChunkSize,
  shouldSnapStreamingText,
} from "./useStreamingText";

describe("resolveStreamingChunkSize", () => {
  it("never returns less than one character", () => {
    expect(resolveStreamingChunkSize(0)).toBe(1);
    expect(resolveStreamingChunkSize(6)).toBe(1);
  });

  it("scales with backlog", () => {
    expect(resolveStreamingChunkSize(7)).toBe(2);
    expect(resolveStreamingChunkSize(60)).toBe(10);
  });

  it("caps at the per-frame maximum", () => {
    expect(resolveStreamingChunkSize(240)).toBe(24);
    expect(resolveStreamingChunkSize(9999)).toBe(24);
  });

  it("is monotonically non-decreasing", () => {
    let previous = 0;
    for (let ready = 0; ready <= 400; ready += 1) {
      const chunk = resolveStreamingChunkSize(ready);
      expect(chunk).toBeGreaterThanOrEqual(previous);
      previous = chunk;
    }
  });
});

describe("shouldSnapStreamingText", () => {
  it("snaps when nothing is displayed yet or text was rewritten", () => {
    expect(shouldSnapStreamingText("", "全文")).toBe(true);
    expect(shouldSnapStreamingText("旧文本", "新文本")).toBe(true);
    expect(shouldSnapStreamingText("相同", "相同")).toBe(true);
  });

  it("catches up a small backlog instead of jumping", () => {
    expect(shouldSnapStreamingText("已经显示", "已经显示的后续")).toBe(false);
  });

  it("snaps a huge backlog", () => {
    expect(shouldSnapStreamingText("a", `a${"b".repeat(2001)}`)).toBe(true);
  });
});
