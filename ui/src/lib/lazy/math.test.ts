import { describe, expect, it } from "vitest";

import { containsMath, containsMathIncremental } from "./math";

describe("containsMathIncremental", () => {
  it("matches containsMath on streaming appends", () => {
    const frames = [
      "先说结论",
      "先说结论，价格是 $100",
      "先说结论，价格是 $100 到 $200",
      "先说结论，公式 $x^2$ 在这里",
      "先说结论，公式 $x^2$ 在这里，继续补充说明文字",
    ];
    let previous: { content: string; hasMath: boolean } | null = null;
    for (const frame of frames) {
      const result = containsMathIncremental(previous, frame);
      expect(result).toBe(containsMath(frame));
      previous = { content: frame, hasMath: result };
    }
  });

  it("detects math that only appears in the appended tail", () => {
    const previous = { content: "没有公式的一段", hasMath: false };
    expect(
      containsMathIncremental(previous, "没有公式的一段，然后 $a+b$ 出现")
    ).toBe(true);
  });

  it("falls back to a full scan when the prefix was rewritten", () => {
    const previous = { content: "旧内容 $x$", hasMath: true };
    expect(containsMathIncremental(previous, "完全不同的新内容")).toBe(false);
  });
});
