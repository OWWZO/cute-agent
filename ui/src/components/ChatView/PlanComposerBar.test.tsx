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
    createdAt: "2026-12-23T10:00:00Z",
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
  it("renders the elicitation prompt with an embedded plan summary", () => {
    const html = renderToStaticMarkup(
      <PlanComposerBar approval={approvalModel()} />
    );

    expect(html).toContain("需要权限");
    expect(html).toContain("实施计划");
    expect(html).toContain("批准");
    expect(html).toContain("退出计划模式并开始实施。");
    expect(html).toContain("输入你的回答...");
    expect(html).toContain("拒绝并退出");
    expect(html).not.toContain(">忽略<");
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

    // dock 高度容器常驻（进出高度过渡的前提），但审批 UI 必须消失。
    expect(html).not.toContain("需要权限");
    expect(html).not.toContain("批准");
    expect(html).toContain('data-content-key="empty"');
  });
});

describe("PlanComposerBar embedded summary", () => {
  it("shows step/file counts and first steps inside the approval bar", () => {
    const html = renderToStaticMarkup(
      <PlanComposerBar
        approval={approvalModel({
          planContent: [
            "## 计划",
            "1. 修改 src/components/ChatView/index.tsx",
            "2. 更新 ui/src/lib/motion.ts",
            "- 跑单测",
            "- 验收",
          ].join("\n"),
        })}
      />
    );
    expect(html).toContain("共 4 步");
    expect(html).toContain("涉及 3 个文件");
    expect(html).toContain("修改 src/components/ChatView/index.tsx");
    expect(html).toContain("展开全部 4 步");
    expect(html).toContain("Esc 只收起，不会拒绝");
  });
});
