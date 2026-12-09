import { describe, expect, it } from "vitest";

import type { ConversationRow } from "../protocol/rows";
import {
  buildTurnRenderUnits,
  isTurnRunSettled,
} from "./buildTurnRenderUnits";

function row(overrides: Partial<ConversationRow> = {}): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "row",
    entityId: "row",
    sessionId: "session-1",
    runId: "run-1",
    turnId: "turn-1",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 10,
    createdAt: "2026-12-08T10:00:00.000Z",
    updatedAt: "2026-12-08T10:00:00.000Z",
    payload: {},
    ...overrides,
  };
}

describe("buildTurnRenderUnits", () => {
  it("groups only by turnId and keeps the server order", () => {
    const turns = buildTurnRenderUnits([
      row({
        rowId: "turn:1",
        kind: "userInput",
        orderKey: 1,
        payload: { text: "first question" },
      }),
      row({ rowId: "llm:1", orderKey: 2 }),
      row({
        rowId: "turn:2",
        kind: "userInput",
        orderKey: 100,
        turnId: "turn-2",
        runId: "run-2",
        payload: { text: "second question" },
      }),
      row({ rowId: "llm:2", orderKey: 101, turnId: "turn-2", runId: "run-2" }),
    ]);

    expect(turns.map((turn) => turn.turnId)).toEqual(["turn-1", "turn-2"]);
    expect(turns[0].userInput?.rowId).toBe("turn:1");
    expect(turns[0].rows.map((item) => item.rowId)).toEqual(["llm:1"]);
    expect(turns[1].userInput?.payload.text).toBe("second question");
  });

  it("treats a continuation run as the same turn", () => {
    const turns = buildTurnRenderUnits([
      row({ rowId: "llm:1", orderKey: 2 }),
      row({ rowId: "llm:resume", orderKey: 3, runId: "resume_1" }),
    ]);
    expect(turns).toHaveLength(1);
    expect(turns[0].rows.map((item) => item.rowId)).toEqual([
      "llm:1",
      "llm:resume",
    ]);
  });

  it("keeps the run running while all rows of a tool round are complete", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "RUNNING",
        orderKey: 1,
        payload: { title: "写文件", startedAt: "2026-12-09T10:00:00.000Z" },
      }),
      row({ rowId: "llm:1", status: "COMPLETED", orderKey: 2 }),
    ]);

    // 展示态是“当前行都完成了”，但 run 还没结束。
    expect(turn.status).toBe("COMPLETED");
    expect(turn.runStatus).toBe("RUNNING");
    expect(isTurnRunSettled(turn)).toBe(false);
  });

  it("settles only when the ledger run status is terminal too", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: { title: "写文件", startedAt: "2026-12-09T10:00:00.000Z" },
      }),
      row({ rowId: "llm:1", status: "COMPLETED", orderKey: 2 }),
    ]);

    expect(turn.runStatus).toBe("COMPLETED");
    expect(isTurnRunSettled(turn)).toBe(true);
  });

  it("does not settle a stale turn header while a continuation run is live", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: { title: "续跑", startedAt: "2026-12-09T10:00:00.000Z" },
      }),
      row({ rowId: "llm:1", status: "COMPLETED", orderKey: 2 }),
      row({
        rowId: "llm:resume",
        runId: "resume_1",
        status: "RUNNING",
        orderKey: 3,
      }),
    ]);

    expect(turn.runStatus).toBe("COMPLETED");
    expect(turn.status).toBe("RUNNING");
    expect(isTurnRunSettled(turn)).toBe(false);
  });

  it("keeps a turn running while any row is running", () => {
    const turns = buildTurnRenderUnits([
      row({ rowId: "tool:1", kind: "toolCall", orderKey: 2, status: "COMPLETED" }),
      row({ rowId: "tool:2", kind: "toolCall", orderKey: 3, status: "RUNNING" }),
    ]);
    expect(turns[0].status).toBe("RUNNING");
  });

  it("ignores a stale running header once every body row is terminal", () => {
    const turns = buildTurnRenderUnits([
      row({
        rowId: "turn:1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "RUNNING",
        payload: { title: "第一轮" },
      }),
      row({ rowId: "llm:1", orderKey: 2, status: "COMPLETED" }),
      row({ rowId: "tool:1", kind: "toolCall", orderKey: 3, status: "COMPLETED" }),
    ]);

    expect(turns[0].status).toBe("COMPLETED");
  });
});
