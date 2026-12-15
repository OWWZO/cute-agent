import { describe, expect, it } from "vitest";

import { useConversationProjectionStore } from "../data/conversationProjectionStore";
import type { ConversationRow, ConversationSnapshot } from "../protocol/rows";
import {
  applyReplayEventToState,
  buildReplayProjectionView,
  createReplaySessionState,
} from "./replayProjection";
import { buildReplayTimeline } from "./replayScript";
import { normalizeTurnReplayBundle } from "./types";

function row(overrides: Record<string, unknown>): ConversationRow {
  return {
    protocolVersion: "3.0",
    rowId: "row",
    entityId: "row",
    sessionId: "session-replay",
    runId: "req-replay",
    turnId: "turn-replay",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-14T10:00:00.000Z",
    updatedAt: "2026-12-14T10:00:00.000Z",
    payload: {},
    ...overrides,
  } as unknown as ConversationRow;
}

function fixture() {
  const rows = [
    row({
      rowId: "turn:turn-replay:header",
      kind: "turnHeader",
      orderKey: 1,
      payload: {
        state: "COMPLETED",
        status: "COMPLETED",
        runOutcome: "success",
        closed: true,
        conclusionRowId: "llm:final",
        runIds: ["req-replay"],
        hasTrajectory: true,
      },
    }),
    row({
      rowId: "turn:turn-replay",
      kind: "userInput",
      orderKey: 2,
      payload: { text: "回放测试" },
    }),
    row({
      rowId: "tool:1",
      kind: "toolCall",
      orderKey: 3,
      payload: {
        toolName: "Bash",
        toolCallId: "tool-1",
        messageType: "tool_result",
        input: { command: "echo hi" },
        output: "hi",
      },
    }),
    row({
      rowId: "llm:final",
      kind: "assistantText",
      orderKey: 4,
      payload: { text: "回放结束", phase: "final" },
    }),
  ];
  const snapshot: ConversationSnapshot = {
    sessionId: "session-replay",
    logEpoch: "epoch",
    seq: 1,
    watermark: 1,
    status: "COMPLETED",
    state: null,
    rows,
    hasOlder: false,
    oldestCursor: null,
    latestRequestId: "req-replay",
  };
  const bundle = normalizeTurnReplayBundle({
    protocolVersion: "3.0",
    sessionId: "session-replay",
    turnId: "turn-replay",
    requestId: "req-replay",
    root: snapshot,
    subSessions: [],
    meta: {
      truncated: false,
      omittedSubSessionIds: [],
      missingSubSessionIds: [],
    },
  });
  if (!bundle) {
    throw new Error("fixture should normalize");
  }
  return { bundle, rows: bundle.root.rows };
}

describe("turn replay local projection", () => {
  it("播放中先进入运行态，最终严格收敛到后端原始行且不污染全局 store", () => {
    const { bundle, rows } = fixture();
    const timeline = buildReplayTimeline(bundle);
    const beforeSessions = useConversationProjectionStore.getState().sessions;
    let state = createReplaySessionState("session-replay", "instance-1");

    const toolFinishIndex = timeline.events.findIndex(
      (event) =>
        event.kind === "delta" &&
        event.delta.op === "upsertRow" &&
        event.delta.row &&
        event.delta.row.rowId === "tool:1" &&
        event.delta.row.status === "COMPLETED"
    );
    const finalIndex = timeline.events.findIndex(
      (event) => event.kind === "final"
    );
    expect(toolFinishIndex).toBeGreaterThan(0);
    expect(finalIndex).toBeGreaterThan(toolFinishIndex);

    for (const event of timeline.events.slice(0, toolFinishIndex)) {
      state = applyReplayEventToState(state, event);
    }
    expect(state.rowsById["tool:1"]?.status).toBe("RUNNING");
    expect(
      (state.rowsById["tool:1"]?.payload as { output?: unknown } | undefined)
        ?.output
    ).toBeUndefined();

    for (const event of timeline.events.slice(toolFinishIndex)) {
      state = applyReplayEventToState(state, event);
    }
    expect(Object.values(state.rowsById)).toEqual(rows);
    expect(useConversationProjectionStore.getState().sessions).toBe(
      beforeSessions
    );
    expect(
      useConversationProjectionStore.getState().sessions["session-replay"]
    ).toBeUndefined();

    const view = buildReplayProjectionView("session-replay", state);
    expect(view.ready).toBe(true);
    expect(view.hasRows).toBe(true);
    expect(view.streaming).toBe(false);
    expect(view.turns).toHaveLength(1);
    expect(view.turns[0]?.rows.map((item) => item.rowId)).toEqual([
      "tool:1",
      "llm:final",
    ]);
  });

  it("同一会话的回放状态彼此隔离", () => {
    const { bundle } = fixture();
    const timeline = buildReplayTimeline(bundle);
    const first = createReplaySessionState("session-replay", "instance-a");
    const second = createReplaySessionState("session-replay", "instance-b");

    const updatedFirst = timeline.events.reduce(
      (state, event) => applyReplayEventToState(state, event),
      first
    );

    expect(updatedFirst.rowsById["llm:final"]).toBeDefined();
    expect(second.rowsById).toEqual({});
    expect(updatedFirst.logEpoch).not.toBe(second.logEpoch);
  });
});
