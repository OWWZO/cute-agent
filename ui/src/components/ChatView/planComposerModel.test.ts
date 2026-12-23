import { describe, expect, it } from "vitest";

import { summarizePlanContent } from "./planComposerModel";

describe("summarizePlanContent", () => {
  it("counts real step lines and file paths only", () => {
    const summary = summarizePlanContent(
      [
        "## 计划",
        "先看 src/a/b.ts 的现状",
        "1. 改 src/a/b.ts",
        "2. 改 src/c/d.tsx",
        "- [ ] 跑测试",
        "普通段落不算步骤",
      ].join("\n"),
      ".cute/plan.md"
    );
    expect(summary.stepCount).toBe(3);
    expect(summary.fileCount).toBe(3);
    expect(summary.previewSteps).toHaveLength(3);
  });

  it("returns zeros for prose without a list", () => {
    const summary = summarizePlanContent("只有一段说明，没有步骤。");
    expect(summary.stepCount).toBe(0);
    expect(summary.previewSteps).toEqual([]);
  });
});
