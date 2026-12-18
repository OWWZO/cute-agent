import { describe, expect, it } from "vitest";

import type { ConversationRow, HitlPayload } from "../protocol/rows";
import { toHitlCardModel } from "./hitlCardModel";

function row(
  payload: HitlPayload
): Extract<ConversationRow, { kind: "hitl" }> {
  return {
    protocolVersion: "1.0",
    rowId: "hitl:row-1",
    entityId: "hitl:row-1",
    sessionId: "session-1",
    runId: "run-1",
    turnId: "turn-1",
    kind: "hitl",
    status: "WAITING_INPUT",
    orderKey: 1,
    createdAt: "2026-12-11T00:00:00Z",
    updatedAt: "2026-12-11T00:00:00Z",
    payload,
  };
}

describe("hitlCardModel", () => {
  it("把 ask_user 行解析成问题、回答与状态", () => {
    const model = toHitlCardModel(
      row({
        interactionType: "ask_user_question",
        hitlStatus: "answered",
        resolved: true,
        questions: [
          { question: "选择方案", options: [{ label: "A" }, { label: "B" }] },
        ],
        answers: { 选择方案: "A" },
      })
    );

    expect(model).toMatchObject({ kind: "ask_user", status: "answered" });
    if (model.kind !== "ask_user") throw new Error("expected ask_user");
    expect(model.questions).toHaveLength(1);
    expect(model.output.recognized).toBe(true);
    expect(model.output.answers).toEqual({ 选择方案: "A" });
    expect(model.hasNoAnswer).toBe(false);
  });

  it("把 plan_approval 行解析成审批字段", () => {
    const model = toHitlCardModel(
      row({
        interactionType: "plan_approval",
        approvalId: "pa-1",
        planContent: "## Plan",
        editedPlanContent: "## Plan edited",
        planFilePath: ".cute/plan.md",
        hitlStatus: "pending",
        resolved: false,
        sessionId: "session-1",
      })
    );

    expect(model).toMatchObject({
      kind: "plan_approval",
      approvalId: "pa-1",
      planContent: "## Plan",
      editedPlanContent: "## Plan edited",
      planFilePath: ".cute/plan.md",
      status: "pending",
      isFinal: false,
    });
  });

  it("把 desktop_control 行解析成终态模型", () => {
    const model = toHitlCardModel(
      row({
        interactionType: "desktop_control",
        controlId: "ctrl-1",
        reason: "需要接管",
        streamUrl: "http://localhost/stream",
        hitlStatus: "completed",
        resolved: true,
      })
    );

    expect(model).toMatchObject({
      kind: "desktop_control",
      controlId: "ctrl-1",
      streamUrl: "http://localhost/stream",
      done: true,
    });
  });
});
