import { describe, expect, it } from "vitest";

import { TASK_STATUS } from "@/components/Dialogue/taskStatus";
import type { ConversationRow } from "@/conversation/protocol/rows";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";

import { resolveHitlDockFromRows } from "./hitlDockFromRows";

type HitlRow = Extract<ConversationRow, { kind: "hitl" }>;

function row(
  payload: HitlRow["payload"],
  overrides: Partial<HitlRow> = {}
): HitlRow {
  const rowId = overrides.rowId || "hitl:call-1";
  return {
    protocolVersion: "3.0",
    rowId,
    entityId: rowId,
    sessionId: "session-1",
    runId: "run-1",
    turnId: "turn-1",
    kind: "hitl",
    status: "WAITING_INPUT",
    orderKey: 1,
    createdAt: "2026-12-08T10:00:00Z",
    updatedAt: "2026-12-08T10:00:00Z",
    payload,
    ...overrides,
  };
}

function turn(rows: ConversationRow[], turnId = "turn-1"): TurnRenderUnit {
  return {
    key: turnId,
    turnId,
    runId: "run-1",
    rows,
    runStatus: "WAITING_INPUT",
    status: "WAITING_INPUT",
    outcome: "waiting_input",
  };
}

describe("hitlDockFromRows", () => {
  it("desktop control 优先于更晚出现的 ask", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row(
          {
            interactionType: "desktop_control",
            controlId: "ctrl-1",
            streamUrl: "http://localhost/stream",
            hitlStatus: "pending",
          },
          { rowId: "hitl:call-desktop" }
        ),
        row(
          {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "pending",
          },
          { rowId: "hitl:call-ask" }
        ),
      ]),
    ]);

    expect(dock.slot).toBe("desktop");
    expect(dock.desktopModel?.controlId).toBe("ctrl-1");
    expect(dock.askModel?.questionId).toBe("q-1");
    expect(dock.models).toHaveLength(2);
  });

  it("已解决的交互不再顶掉输入框", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row(
          {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "success",
            resolved: true,
          },
          { status: "COMPLETED" }
        ),
      ]),
    ]);

    expect(dock.slot).toBe("composer");
    expect(dock.askModel).toBeUndefined();
    // 行仍在 models 里，供计划条复用同一份事实。
    expect(dock.models).toHaveLength(1);
  });

  it("服务端 pending 行集合是唯一权威", () => {
    const turns = [
      turn([
        row(
          {
            interactionType: "ask_user_question",
            questionId: "q-stale",
            hitlStatus: "pending",
          },
          { rowId: "hitl:stale" }
        ),
      ]),
    ];

    const dock = resolveHitlDockFromRows(turns, new Set());
    expect(dock.slot).toBe("composer");
    expect(dock.askModel).toBeUndefined();
  });

  it("行自己说已结束、服务端仍说在等时，以服务端为准", () => {
    const turns = [
      turn([
        row(
          {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "answered",
            resolved: true,
          },
          { rowId: "hitl:q1" }
        ),
      ]),
    ];

    const dock = resolveHitlDockFromRows(turns, new Set(["hitl:q1"]));

    expect(dock.slot).toBe("ask");
    expect(dock.askModel?.status).toBe(TASK_STATUS.pending);
  });

  it("同一次交互被重复投影时保留最新那一行", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row({
          interactionType: "ask_user_question",
          questionId: "q-1",
          hitlStatus: "pending",
        }),
      ]),
      turn(
        [
          row(
            {
              interactionType: "ask_user_question",
              questionId: "q-1",
              hitlStatus: "answered",
              resolved: true,
            },
            { status: "WAITING_INPUT", runId: "run-2" }
          ),
        ],
        "turn-1"
      ),
    ]);

    expect(dock.slot).toBe("composer");
    expect(dock.models).toHaveLength(1);
  });

  it("计划审批行产出 plan_approval 卡片模型", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row(
          {
            interactionType: "plan_approval",
            approvalId: "approval-1",
            planContent: "## Plan",
            planFilePath: ".cute/plan.md",
            hitlStatus: "pending",
          },
          { rowId: "hitl:call-plan" }
        ),
      ]),
    ]);

    expect(dock.slot).toBe("approval");
    expect(dock.approvalModel).toMatchObject({
      kind: "plan_approval",
      approvalId: "approval-1",
      planContent: "## Plan",
      status: "pending",
    });
  });

  it("卡片没有显式状态时回落到行状态", () => {
    const pending = resolveHitlDockFromRows([
      turn([
        row({ interactionType: "ask_user_question", questionId: "q-1" }),
      ]),
    ]);
    const settled = resolveHitlDockFromRows([
      turn([
        row(
          { interactionType: "ask_user_question", questionId: "q-1" },
          { status: "COMPLETED" }
        ),
      ]),
    ]);

    expect(pending.askModel?.pending).toBe(true);
    expect(settled.askModel).toBeUndefined();
    expect(settled.slot).toBe("composer");
  });
});

describe("hitlDockFromRows pendingModels", () => {
  it("lists every pending interaction for count and switching", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row(
          {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "pending",
          },
          { rowId: "hitl:q1", createdAt: "2026-12-23T10:00:00Z" }
        ),
        row(
          {
            interactionType: "plan_approval",
            approvalId: "pa-1",
            planContent: "1. step",
            hitlStatus: "pending",
          },
          { rowId: "hitl:pa1", createdAt: "2026-12-23T10:01:00Z" }
        ),
        row(
          {
            interactionType: "ask_user_question",
            questionId: "q-done",
            hitlStatus: "answered",
            resolved: true,
          },
          { rowId: "hitl:done", status: "COMPLETED" }
        ),
      ]),
    ]);
    expect(dock.pendingModels.map((model) => model.kind)).toEqual([
      "ask_user",
      "plan_approval",
    ]);
    expect(dock.pendingModels[0].createdAt).toBe("2026-12-23T10:00:00Z");
  });
});
