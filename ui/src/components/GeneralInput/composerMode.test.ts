import { describe, expect, it } from "vitest";

import { shouldShowPlanToggle } from "./composerMode";

describe("composer mode controls", () => {
  it("集群会话的欢迎页不显示本轮计划", () => {
    expect(
      shouldShowPlanToggle({
        showBtn: true,
        collaborationMode: "cluster",
      })
    ).toBe(false);
  });

  it("集群会话的对话页显示本轮计划", () => {
    expect(
      shouldShowPlanToggle({
        showBtn: false,
        collaborationMode: "cluster",
      })
    ).toBe(true);
  });

  it("普通模式不显示本轮计划", () => {
    expect(
      shouldShowPlanToggle({
        showBtn: false,
        collaborationMode: "normal",
      })
    ).toBe(false);
  });
});
