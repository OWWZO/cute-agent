import { describe, expect, it } from "vitest";

import { shouldShowPlanToggle } from "./composerMode";

describe("composer mode controls", () => {
  it("集群会话的欢迎页不显示本轮计划", () => {
    expect(
      shouldShowPlanToggle({
        showBtn: true,
        isDataAgent: false,
        collaborationMode: "cluster",
      })
    ).toBe(false);
  });

  it("集群会话的对话页显示本轮计划", () => {
    expect(
      shouldShowPlanToggle({
        showBtn: false,
        isDataAgent: false,
        collaborationMode: "cluster",
      })
    ).toBe(true);
  });

  it("普通模式和数据分析会话不显示本轮计划", () => {
    expect(
      shouldShowPlanToggle({
        showBtn: false,
        isDataAgent: false,
        collaborationMode: "normal",
      })
    ).toBe(false);
    expect(
      shouldShowPlanToggle({
        showBtn: false,
        isDataAgent: true,
        collaborationMode: "cluster",
      })
    ).toBe(false);
  });
});
