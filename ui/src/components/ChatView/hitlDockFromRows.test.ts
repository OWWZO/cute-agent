import { describe, expect, it } from "vitest";

import { TASK_STATUS } from "@/components/Dialogue/taskStatus";
import type { ConversationRow } from "@/conversation/protocol/rows";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";

import {
  conversationRowToHitlTask,
  resolveHitlDockFromRows,
} from "./hitlDockFromRows";

function row(
  overrides: Record<string, unknown> & {
    payload?: Record<string, unknown>;
  }
): ConversationRow {
  const rowId = overrides.rowId || "hitl:call-1";
  return {
    protocolVersion: "1.0",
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
    payload: {},
    ...overrides,
  } as unknown as ConversationRow;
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
  it("lets desktop control win over a newer ask even when ask comes later", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row({
          rowId: "hitl:call-desktop",
          payload: {
            interactionType: "desktop_control",
            controlId: "ctrl-1",
            streamUrl: "http://localhost/stream",
            hitlStatus: "pending",
          },
        }),
        row({
          rowId: "hitl:call-ask",
          payload: {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "pending",
          },
        }),
      ]),
    ]);

    expect(dock.slot).toBe("desktop");
    expect(dock.desktopTool?.messageId).toBe("call-desktop");
    expect(dock.askTool?.messageId).toBe("call-ask");
    expect(dock.desktopModel?.controlId).toBe("ctrl-1");
    expect(dock.askModel?.questionId).toBe("q-1");
    expect(dock.models).toHaveLength(2);
  });

  it("does not show a resolved interaction", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row({
          status: "COMPLETED",
          payload: {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "success",
            resolved: true,
          },
        }),
      ]),
    ]);

    expect(dock.slot).toBe("composer");
    expect(dock.askModel).toBeUndefined();
    expect(dock.models).toHaveLength(1);
    expect(dock.askTool).toBeUndefined();
  });

  it("uses server pending row ids as the authority", () => {
    const turns = [
      turn([
        row({
          rowId: "hitl:stale",
          payload: {
            interactionType: "ask_user_question",
            questionId: "q-stale",
            hitlStatus: "pending",
          },
        }),
      ]),
    ];

    expect(resolveHitlDockFromRows(turns, new Set()).slot).toBe("composer");
    expect(resolveHitlDockFromRows(turns, new Set()).askTool).toBeUndefined();
  });

  it("keeps a card pending when state says it is still waiting", () => {
    const turns = [
      turn([
        row({
          rowId: "hitl:q1",
          payload: {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "answered",
            resolved: true,
          },
        }),
      ]),
    ];

    const dock = resolveHitlDockFromRows(turns, new Set(["hitl:q1"]));

    expect(dock.slot).toBe("ask");
    expect(dock.askTool?.status).toBe(TASK_STATUS.pending);
  });

  it("keeps the latest row when the same interaction is projected again", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row({
          payload: {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "pending",
          },
        }),
      ]),
      turn(
        [
          row({
            status: "WAITING_INPUT",
            runId: "run-2",
            payload: {
              interactionType: "ask_user_question",
              questionId: "q-1",
              hitlStatus: "answered",
              resolved: true,
            },
          }),
        ],
        "turn-1"
      ),
    ]);

    expect(dock.slot).toBe("composer");
    expect(dock.tasks).toHaveLength(1);
  });

  it("passes every row payload field through to the card task", () => {
    const task = conversationRowToHitlTask(
      row({
        rowId: "hitl:call-plan",
        payload: {
          interactionType: "plan_approval",
          approvalId: "approval-1",
          planContent: "## Plan",
          planFilePath: ".cute/plan.md",
          hitlStatus: "pending",
        },
      })
    );

    expect(task?.messageType).toBe("plan_approval");
    expect(task).toMatchObject({
      approvalId: "approval-1",
      planContent: "## Plan",
      planFilePath: ".cute/plan.md",
      status: "pending",
    });
  });

  it("falls back to row status when the card carries no status", () => {
    const pending = conversationRowToHitlTask(
      row({
        payload: { interactionType: "ask_user_question", questionId: "q-1" },
      })
    );
    const settled = conversationRowToHitlTask(
      row({
        status: "COMPLETED",
        payload: { interactionType: "ask_user_question", questionId: "q-1" },
      })
    );

    expect(pending?.status).toBe("pending");
    expect(settled?.status).toBe("answered");
  });

  it("translates a settled plan approval into a decided card status", () => {
    const task = conversationRowToHitlTask(
      row({
        status: "COMPLETED",
        payload: {
          interactionType: "plan_approval",
          approvalId: "approval-1",
          hitlStatus: "success",
        },
      })
    );

    expect(task?.status).toBe("decided");
    expect(task?.isFinal).toBe(true);
  });

  it("settles the dock from the row status alone", () => {
    const dock = resolveHitlDockFromRows([
      turn([
        row({
          status: "COMPLETED",
          payload: {
            interactionType: "ask_user_question",
            questionId: "q-1",
            hitlStatus: "answered",
            resolved: true,
          },
        }),
      ]),
    ]);

    expect(dock.slot).toBe("composer");
  });
});
