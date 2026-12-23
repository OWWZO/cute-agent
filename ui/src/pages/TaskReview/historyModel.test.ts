import { describe, expect, it } from "vitest";
import { reviewHistoryScore, reviewStatusLabel } from "./index";

describe("task review history model", () => {
  it("状态中文语义", () => {
    expect(reviewStatusLabel("completed")).toBe("已完成");
    expect(reviewStatusLabel("partial")).toBe("部分完成");
    expect(reviewStatusLabel("failed")).toBe("失败");
    expect(reviewStatusLabel("deep_running")).toBe("深度复盘中");
  });

  it("分数防御读取，缺失不编造", () => {
    expect(reviewHistoryScore({ score: 86.4 })).toBe(86);
    expect(reviewHistoryScore({ weightedScore: 0.72 })).toBe(72);
    expect(reviewHistoryScore({ fast: { metrics: { riskScore: 12 } } })).toBe(12);
    expect(reviewHistoryScore({})).toBeNull();
  });
});
