import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import type { PlanApprovalHitlCardModel } from "@/conversation/render/hitlCardModel";
import PlanComposerBar, { hasApprovablePlan } from "./PlanComposerBar";

function approvalModel(
  overrides: Partial<PlanApprovalHitlCardModel> = {}
): PlanApprovalHitlCardModel {
  return {
    kind: "plan_approval",
    rowId: "hitl:pa-1",
    identity: "plan_approval:pa-1",
    pending: true,
    settled: false,
    approvalId: "pa-1",
    planContent: "## 计划正文",
    planFilePath: ".cute/plan.md",
    status: "pending",
    feedback: "",
    editedPlanContent: "## 计划正文",
    sessionId: "session-1",
    isFinal: false,
    ...overrides,
  };
}

describe("PlanComposerBar approval guard", () => {
  it("requires the plan itself to contain non-whitespace content", () => {
    expect(hasApprovablePlan("## Plan")).toBe(true);
    expect(hasApprovablePlan("")).toBe(false);
    expect(hasApprovablePlan("   \n\t")).toBe(false);
  });
});

describe("PlanComposerBar ZCode approval dialog", () => {
  it("renders the ZCode elicitation prompt without duplicating plan body", () => {
    const html = renderToStaticMarkup(
      <PlanComposerBar approval={approvalModel()} />
    );

    expect(html).toContain("需要权限");
    expect(html).toContain("实施计划");
    expect(html).toContain("批准");
    expect(html).toContain("退出计划模式并开始实施。");
    expect(html).toContain("输入你的回答...");
    expect(html).toContain("忽略");
    expect(html).toContain("提交");
    expect(html).not.toContain("计划正文");
  });

  it("hides itself once the approval has been decided", () => {
    const html = renderToStaticMarkup(
      <PlanComposerBar
        approval={approvalModel({
          pending: false,
          settled: true,
          status: "decided",
          approved: true,
          isFinal: true,
        })}
      />
    );

    expect(html).toBe("");
  });
});
