import { beforeEach, describe, expect, it, vi } from "vitest";

import type { ConversationFrame } from "../protocol/delta";
import type { ConversationRow, ConversationSnapshot } from "../protocol/rows";

const syncMocks = vi.hoisted(() => ({
  publishConversationProgress: vi.fn(),
}));

vi.mock("./conversationProjectionSync", () => ({
  publishConversationProgress: syncMocks.publishConversationProgress,
}));

import {
  MAX_INACTIVE_SESSION_PROJECTIONS,
  createEmptySessionProjection,
  useConversationProjectionStore,
} from "./conversationProjectionStore";

const SESSION = "session-1";

function row(overrides: Record<string, unknown> = {}): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "llm:1",
    entityId: "llm:1",
    sessionId: SESSION,
    runId: "run-1",
    turnId: "turn-1",
    kind: "assistantText",
    status: "RUNNING",
    orderKey: 10,
    createdAt: "2026-12-08T10:00:00.000Z",
    updatedAt: "2026-12-08T10:00:00.000Z",
    payload: { text: "hello", phase: "intermediate" },
    ...overrides,
  } as unknown as ConversationRow;
}

function rowText(row?: ConversationRow): string | undefined {
  return row?.kind === "assistantText" ? row.payload.text : undefined;
}

function snapshot(overrides: Partial<ConversationSnapshot> = {}): ConversationSnapshot {
  return {
    sessionId: SESSION,
    logEpoch: "epoch-1",
    seq: 2,
    watermark: 2,
    status: "RUNNING",
    rows: [row()],
    hasOlder: false,
    latestRequestId: "run-1",
    ...overrides,
  };
}

function frame(
  seq: number,
  overrides: Record<string, unknown> = {}
): ConversationFrame {
  return {
    protocolVersion: "1.0",
    frameType: "delta",
    topic: "conversation",
    sessionId: SESSION,
    logEpoch: "epoch-1",
    seq,
    sentAt: "2026-12-08T10:00:01.000Z",
    payload: { op: "removeRow", rowId: "row-1" },
    ...overrides,
  } as unknown as ConversationFrame;
}

function state() {
  return useConversationProjectionStore.getState().sessions[SESSION];
}

describe("conversation projection store", () => {
  beforeEach(() => {
    syncMocks.publishConversationProgress.mockReset();
    useConversationProjectionStore.setState({
      sessions: { [SESSION]: createEmptySessionProjection(SESSION) },
    });
  });

  it("publishes the new watermark after applying a snapshot", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());

    expect(syncMocks.publishConversationProgress).toHaveBeenCalledWith(
      SESSION,
      "epoch-1",
      2
    );
  });

  it("publishes the frame watermark after applying a delta", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    syncMocks.publishConversationProgress.mockReset();

    useConversationProjectionStore.getState().applyDelta(SESSION, frame(3), {
      op: "updateStatus",
      rowId: "llm:1",
      status: "COMPLETED",
    });

    expect(syncMocks.publishConversationProgress).toHaveBeenCalledWith(
      SESSION,
      "epoch-1",
      3
    );
  });

  it("does not publish a rejected stale snapshot", () => {
    useConversationProjectionStore
      .getState()
      .applySnapshot(SESSION, snapshot({ seq: 5 }));
    syncMocks.publishConversationProgress.mockReset();

    useConversationProjectionStore
      .getState()
      .applySnapshot(SESSION, snapshot({ seq: 4 }));

    expect(syncMocks.publishConversationProgress).not.toHaveBeenCalled();
  });

  it("does not publish when only prepending older rows", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    syncMocks.publishConversationProgress.mockReset();

    useConversationProjectionStore.getState().prependOlderRows(
      SESSION,
      snapshot({
        seq: 99,
        hasOlder: false,
        rows: [row({ rowId: "llm:older", orderKey: 1 })],
      })
    );

    expect(syncMocks.publishConversationProgress).not.toHaveBeenCalled();
  });

  it("merges per-turn full rows without changing the live watermark", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    const seq = state()?.seq;

    useConversationProjectionStore.getState().mergeRows(SESSION, [
      row({ rowId: "tool:1", kind: "toolCall", orderKey: 20 }),
      row({
        rowId: "llm:1",
        status: "COMPLETED",
        payload: { text: "hello", phase: "final" },
      }),
    ]);

    expect(state()?.seq).toBe(seq);
    expect(state()?.rowsById["tool:1"]?.kind).toBe("toolCall");
    expect(state()?.rowsById["llm:1"]?.status).toBe("COMPLETED");
  });

  it("replaces the whole row set on snapshot", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    expect(state()?.seq).toBe(2);
    expect(rowText(state()?.rowsById["llm:1"])).toBe("hello");
  });

  it("restores session state from snapshot and replaces it wholesale", () => {
    const runningState = {
      control: {
        phase: "running" as const,
        canStop: true,
        stopState: "stoppable" as const,
        lastError: null,
      },
      queue: { items: [], autoDrain: true, pauseReason: null },
      pendingInteractions: [
        {
          rowId: "hitl:1",
          interactionType: "ask_user_question",
          runId: "run-1",
          turnId: "turn-1",
          createdAt: "2026-12-08T10:00:00.000Z",
        },
      ],
      subagents: { childSessionIds: [], running: [], endedTotal: 0 },
      plan: null,
      contextUsage: null,
    };
    useConversationProjectionStore
      .getState()
      .applySnapshot(SESSION, snapshot({ state: runningState }));

    expect(state()?.state).toEqual(runningState);

    useConversationProjectionStore.getState().applyDelta(
      SESSION,
      frame(3),
      {
        op: "updateState",
        state: {
          ...runningState,
          control: {
            phase: "completed",
            canStop: false,
            stopState: "idle",
            lastError: null,
          },
          pendingInteractions: [],
        },
      }
    );

    expect(state()?.state?.control.phase).toBe("completed");
    expect(state()?.state?.pendingInteractions).toEqual([]);
    // state 更新不触碰行集合。
    expect(rowText(state()?.rowsById["llm:1"])).toBe("hello");
  });

  it("keeps state null for snapshots from an older server", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    expect(state()?.state).toBeNull();
  });

  it("ignores a stale snapshot from the same epoch", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    useConversationProjectionStore
      .getState()
      .applySnapshot(
        SESSION,
        snapshot({ seq: 1, rows: [row({ rowId: "older", payload: { text: "old" } })] })
      );
    expect(Object.keys(state()?.rowsById ?? {})).toEqual(["llm:1"]);
    expect(state()?.seq).toBe(2);
  });

  it("applies only the next sequence number", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    const store = useConversationProjectionStore.getState();
    expect(
      store.applyDelta(SESSION, frame(4), {
        op: "appendText",
        rowId: "llm:1",
        text: "!",
      })
    ).toBe(false);
    expect(state()?.seq).toBe(2);
    expect(
      store.applyDelta(SESSION, frame(3), {
        op: "appendText",
        rowId: "llm:1",
        text: "!",
      })
    ).toBe(true);
    expect(rowText(state()?.rowsById["llm:1"])).toBe("hello!");
    expect(state()?.seq).toBe(3);
  });

  it("rejects a delta from another log epoch", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    const ok = useConversationProjectionStore.getState().applyDelta(
      SESSION,
      frame(3, { logEpoch: "epoch-2" }),
      { op: "appendText", rowId: "llm:1", text: "!" }
    );
    expect(ok).toBe(false);
  });

  it("never reopens a terminal row", () => {
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({ rows: [row({ status: "COMPLETED" })] })
    );
    useConversationProjectionStore.getState().applyDelta(
      SESSION,
      frame(3),
      { op: "updateStatus", rowId: "llm:1", status: "RUNNING" }
    );
    expect(state()?.rowsById["llm:1"]?.status).toBe("COMPLETED");
  });

  it("removes rows by id", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    useConversationProjectionStore.getState().applyDelta(
      SESSION,
      frame(3),
      { op: "removeRow", rowId: "llm:1" }
    );
    expect(state()?.rowsById["llm:1"]).toBeUndefined();
  });

  it("merges an older page without rewinding live state", () => {
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        seq: 5,
        hasOlder: true,
        oldestCursor: "tail-cursor",
        rows: [row({ rowId: "llm:new", orderKey: 20, payload: { text: "hello" } })],
      })
    );

    useConversationProjectionStore.getState().prependOlderRows(SESSION, {
      ...snapshot(),
      seq: 0,
      hasOlder: false,
      oldestCursor: null,
      rows: [
        row({ rowId: "llm:old", orderKey: 5, payload: { text: "older" } }),
        row({ rowId: "llm:new", orderKey: 20, payload: { text: "stale" } }),
      ],
    });

    expect(state()?.seq).toBe(5);
    expect(state()?.logEpoch).toBe("epoch-1");
    expect(rowText(state()?.rowsById["llm:old"])).toBe("older");
    expect(rowText(state()?.rowsById["llm:new"])).toBe("hello");
    expect(state()?.hasOlder).toBe(false);
    expect(state()?.oldestCursor).toBeNull();
  });

  it("keeps already loaded older rows when a tail snapshot reconnects", () => {
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        seq: 2,
        hasOlder: true,
        oldestCursor: "tail-cursor",
        rows: [row({ rowId: "llm:new", orderKey: 20 })],
      })
    );
    useConversationProjectionStore.getState().prependOlderRows(SESSION, {
      ...snapshot(),
      seq: 0,
      hasOlder: true,
      oldestCursor: "older-cursor",
      rows: [row({ rowId: "llm:old", orderKey: 5 })],
    });

    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        seq: 3,
        hasOlder: true,
        oldestCursor: "tail-cursor-2",
        rows: [row({ rowId: "llm:new", orderKey: 20 })],
      })
    );

    expect(state()?.rowsById["llm:old"]?.rowId).toBe("llm:old");
    expect(state()?.oldestCursor).toBe("older-cursor");

    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        seq: 4,
        hasOlder: false,
        oldestCursor: null,
        rows: [row({ rowId: "llm:new", orderKey: 20 })],
      })
    );

    expect(state()?.rowsById["llm:old"]).toBeUndefined();
    expect(state()?.oldestCursor).toBeNull();
  });

  it("evicts the oldest inactive sessions beyond the cap", () => {
    const store = useConversationProjectionStore.getState();
    for (let index = 0; index < 12; index += 1) {
      const sessionId = `session-${index}`;
      store.setSessionActive(sessionId, true);
      store.applySnapshot(
        sessionId,
        snapshot({
          sessionId,
          rows: [row({ sessionId, rowId: `llm:${index}` })],
        })
      );
      store.setSessionActive(sessionId, false);
    }

    const sessions = useConversationProjectionStore.getState().sessions;
    const inactiveIds = Object.keys(sessions).filter((id) => id !== SESSION);
    expect(inactiveIds).toHaveLength(MAX_INACTIVE_SESSION_PROJECTIONS);
    expect(inactiveIds).toContain("session-11");
    expect(inactiveIds).not.toContain("session-0");
  });

  it("never evicts a session that still has active consumers", () => {
    const store = useConversationProjectionStore.getState();
    store.setSessionActive("active-session", true);
    store.applySnapshot(
      "active-session",
      snapshot({
        sessionId: "active-session",
        rows: [row({ sessionId: "active-session", rowId: "llm:active" })],
      })
    );

    for (let index = 0; index < 12; index += 1) {
      const sessionId = `inactive-${index}`;
      store.setSessionActive(sessionId, true);
      store.applySnapshot(
        sessionId,
        snapshot({
          sessionId,
          rows: [row({ sessionId, rowId: `llm:inactive-${index}` })],
        })
      );
      store.setSessionActive(sessionId, false);
    }

    const sessions = useConversationProjectionStore.getState().sessions;
    expect(sessions["active-session"]?.activeConsumers).toBe(1);
    expect(
      Object.keys(sessions).filter((id) => id.startsWith("inactive-"))
    ).toHaveLength(MAX_INACTIVE_SESSION_PROJECTIONS);
  });

  it("can reload a session after it was evicted", () => {
    const store = useConversationProjectionStore.getState();
    for (let index = 0; index < 12; index += 1) {
      const sessionId = `session-${index}`;
      store.setSessionActive(sessionId, true);
      store.applySnapshot(
        sessionId,
        snapshot({
          sessionId,
          rows: [row({ sessionId, rowId: `llm:${index}` })],
        })
      );
      store.setSessionActive(sessionId, false);
    }
    expect(
      useConversationProjectionStore.getState().sessions["session-0"]
    ).toBeUndefined();

    store.setSessionActive("session-0", true);
    store.applySnapshot(
      "session-0",
      snapshot({
        sessionId: "session-0",
        rows: [row({ sessionId: "session-0", rowId: "llm:reloaded" })],
      })
    );

    expect(
      useConversationProjectionStore.getState().sessions["session-0"]?.rowsById[
        "llm:reloaded"
      ]
    ).toBeDefined();
  });

  it("reuses unchanged row objects when a snapshot repeats the same content", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    const firstRow = state()?.rowsById["llm:1"];
    const firstRevision = state()?.turnRevisions["turn-1"];

    useConversationProjectionStore
      .getState()
      .applySnapshot(SESSION, snapshot({ seq: 3, watermark: 3 }));

    expect(state()?.rowsById["llm:1"]).toBe(firstRow);
    expect(state()?.turnRevisions["turn-1"]).toBe(firstRevision);
  });

  it("applies a batch of deltas in one commit and bumps only touched turns", () => {
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row(),
          row({
            rowId: "llm:2",
            turnId: "turn-2",
            runId: "run-2",
            orderKey: 20,
            payload: { text: "second" },
          }),
        ],
      })
    );
    const untouchedRow = state()?.rowsById["llm:2"];
    const untouchedRevision = state()?.turnRevisions["turn-2"];
    syncMocks.publishConversationProgress.mockReset();

    const applied = useConversationProjectionStore.getState().applyDeltas(
      SESSION,
      [
        {
          frame: frame(3),
          delta: { op: "appendText", rowId: "llm:1", text: "a" },
        },
        {
          frame: frame(4),
          delta: { op: "appendText", rowId: "llm:1", text: "b" },
        },
      ]
    );

    expect(applied).toBe(true);
    expect(state()?.seq).toBe(4);
    expect(rowText(state()?.rowsById["llm:1"])).toBe("helloab");
    expect(state()?.rowsById["llm:2"]).toBe(untouchedRow);
    expect(state()?.turnRevisions["turn-2"]).toBe(untouchedRevision);
    expect(syncMocks.publishConversationProgress).toHaveBeenCalledTimes(1);
    expect(syncMocks.publishConversationProgress).toHaveBeenCalledWith(
      SESSION,
      "epoch-1",
      4
    );
  });

  it("rejects a batch whose first frame is out of sequence", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());

    const applied = useConversationProjectionStore.getState().applyDeltas(
      SESSION,
      [
        {
          frame: frame(5),
          delta: { op: "appendText", rowId: "llm:1", text: "x" },
        },
      ]
    );

    expect(applied).toBe(false);
    expect(state()?.seq).toBe(2);
    expect(rowText(state()?.rowsById["llm:1"])).toBe("hello");
  });
});
