import { beforeEach, describe, expect, it, vi } from "vitest";

import type { ConversationFrame } from "../protocol/delta";
import type { ConversationRow, ConversationSnapshot } from "../protocol/rows";

const syncMocks = vi.hoisted(() => ({
  publishConversationProgress: vi.fn(),
  publishSessionsIndexChanged: vi.fn(),
}));

vi.mock("./conversationProjectionSync", () => ({
  publishConversationProgress: syncMocks.publishConversationProgress,
  publishSessionsIndexChanged: syncMocks.publishSessionsIndexChanged,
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
      optimistic: {},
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

  it("keeps cold-loaded reasoning before the live final answer", () => {
    // 实时终答是小号，后一轮也已入仓；展开轨迹补回的思考行带冷号
    // （runId×10⁶ 量级）。补载后思考必须在终答前，且这一轮不能
    // 跳到后一轮之后。
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row({
            rowId: "run:run-1:final",
            orderKey: 30,
            status: "COMPLETED",
            payload: { text: "final", phase: "final" },
          }),
          row({
            rowId: "turn:turn-2:header",
            kind: "turnHeader",
            turnId: "turn-2",
            runId: "run-2",
            orderKey: 40,
            payload: { title: "next" },
          }),
        ],
      })
    );

    useConversationProjectionStore.getState().mergeRows(SESSION, [
      row({
        rowId: "llm:1:reasoning",
        kind: "reasoning",
        orderKey: 5_000_005,
        status: "COMPLETED",
        payload: { text: "thinking" },
      }),
      row({
        rowId: "run:run-1:final",
        orderKey: 5_000_010,
        status: "COMPLETED",
        payload: { text: "final", phase: "final" },
      }),
    ]);

    expect(state()?.sortedRows.map((item) => item.rowId)).toEqual([
      "llm:1:reasoning",
      "run:run-1:final",
      "turn:turn-2:header",
    ]);
  });

  it("lets an authoritative snapshot correct live order keys", () => {
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row({
            rowId: "run:run-1:final",
            orderKey: 30,
            status: "COMPLETED",
            payload: { text: "final", phase: "final" },
          }),
        ],
      })
    );

    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        logEpoch: "epoch-2",
        seq: 2,
        watermark: 2,
        rows: [
          row({
            rowId: "llm:1:reasoning",
            kind: "reasoning",
            orderKey: 5_000_005,
            status: "COMPLETED",
            payload: { text: "thinking" },
          }),
          row({
            rowId: "run:run-1:final",
            orderKey: 5_000_010,
            status: "COMPLETED",
            payload: { text: "final", phase: "final" },
          }),
        ],
      })
    );

    expect(state()?.rowsById["run:run-1:final"]?.orderKey).toBe(5_000_010);
    expect(state()?.sortedRows.map((item) => item.rowId)).toEqual([
      "llm:1:reasoning",
      "run:run-1:final",
    ]);
  });

  it("does not let a new turn jump above cold snapshot rows", () => {
    // 快照已换成冷号标尺后，新轮实时增量仍可能是小号：
    // 整轮平移到现有最大值之后，而不是排到旧轮上面。
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row({
            rowId: "run:run-1:final",
            orderKey: 5_000_010,
            status: "COMPLETED",
            payload: { text: "final", phase: "final" },
          }),
        ],
      })
    );

    const store = useConversationProjectionStore.getState();
    expect(
      store.applyDelta(SESSION, frame(3), {
        op: "upsertRow",
        row: row({
          rowId: "turn:turn-2:header",
          kind: "turnHeader",
          turnId: "turn-2",
          runId: "run-2",
          orderKey: 5,
          payload: { title: "next" },
        }),
      })
    ).toBe(true);
    expect(
      store.applyDelta(SESSION, frame(4), {
        op: "upsertRow",
        row: row({
          rowId: "llm:2",
          turnId: "turn-2",
          runId: "run-2",
          orderKey: 6,
          payload: { text: "next answer" },
        }),
      })
    ).toBe(true);

    expect(state()?.sortedRows.map((item) => item.rowId)).toEqual([
      "run:run-1:final",
      "turn:turn-2:header",
      "llm:2",
    ]);
  });

  it("accepts a live rekey when the order key crosses a run range", () => {
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row({
            rowId: "run:run-1:final",
            orderKey: 30,
            status: "COMPLETED",
            payload: { text: "final", phase: "final" },
          }),
        ],
      })
    );

    useConversationProjectionStore.getState().applyDelta(SESSION, frame(3), {
      op: "upsertRow",
      row: row({
        rowId: "run:run-1:final",
        orderKey: 5_000_010,
        status: "COMPLETED",
        payload: { text: "final", phase: "final" },
      }),
    });

    expect(state()?.rowsById["run:run-1:final"]?.orderKey).toBe(5_000_010);
  });

  it("keeps roster and background works when merging or prepending rows", () => {
    const sessionState = {
      subagents: {
        revision: 1,
        childSessionIds: ["sub_1"],
        running: [],
        endedTotal: 0,
        degraded: false,
      },
      backgroundWorks: [
        {
          workId: "task-1",
          kind: "subagent",
          title: "后台任务",
          status: "running",
        },
      ],
    } as never;
    useConversationProjectionStore
      .getState()
      .applySnapshot(SESSION, snapshot({ state: sessionState }));

    useConversationProjectionStore.getState().mergeRows(SESSION, [
      row({ rowId: "tool:1", kind: "toolCall", orderKey: 20 }),
    ]);
    useConversationProjectionStore.getState().prependOlderRows(
      SESSION,
      snapshot({
        seq: 0,
        rows: [row({ rowId: "llm:old", orderKey: 1 })],
      })
    );

    expect(state()?.state?.subagents.childSessionIds).toEqual(["sub_1"]);
    expect(state()?.state?.backgroundWorks).toHaveLength(1);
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
      subagents: {
        revision: 0,
        childSessionIds: [],
        running: [],
        endedTotal: 0,
        degraded: false,
      },
      backgroundWorks: [],
      plan: null,
      contextUsage: null,
      inputRouting: null,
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

  it("stale RUNNING header does not overwrite a terminal header payload", () => {
    const headerId = "turn:turn-1:header";
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        status: "FAILED",
        rows: [
          row({
            rowId: headerId,
            entityId: headerId,
            kind: "turnHeader",
            status: "FAILED",
            payload: {
              state: "FAILED",
              status: "FAILED",
              runOutcome: "failed",
              closed: true,
              runIds: ["run-1"],
              hasToolFailure: true,
              workSegments: [{ runId: "run-1", state: "FAILED" }],
            },
          }),
        ],
      })
    );

    useConversationProjectionStore.getState().mergeRows(SESSION, [
      row({
        rowId: headerId,
        entityId: headerId,
        kind: "turnHeader",
        status: "RUNNING",
        payload: {
          state: "RUNNING",
          status: "RUNNING",
          runOutcome: "running",
          closed: false,
          runIds: ["run-1"],
          workSegments: [{ runId: "run-1", state: "RUNNING" }],
        },
      }),
    ]);

    const header = state()?.rowsById[headerId];
    expect(header?.status).toBe("FAILED");
    expect(header?.kind).toBe("turnHeader");
    if (header?.kind === "turnHeader") {
      expect(header.payload.state).toBe("FAILED");
      expect(header.payload.runOutcome).toBe("failed");
      expect(header.payload.closed).toBe(true);
      expect(header.payload.hasToolFailure).toBe(true);
    }
  });

  it("continuation reopen with a new segment run id may return to RUNNING", () => {
    const headerId = "turn:turn-1:header";
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        status: "COMPLETED",
        rows: [
          row({
            rowId: headerId,
            entityId: headerId,
            kind: "turnHeader",
            status: "COMPLETED",
            payload: {
              state: "COMPLETED",
              status: "COMPLETED",
              runOutcome: "success",
              closed: true,
              runIds: ["run-1"],
              workSegments: [{ runId: "run-1", state: "COMPLETED" }],
            },
          }),
        ],
      })
    );

    useConversationProjectionStore.getState().mergeRows(SESSION, [
      row({
        rowId: headerId,
        entityId: headerId,
        kind: "turnHeader",
        status: "RUNNING",
        runId: "resume_1",
        payload: {
          state: "RUNNING",
          status: "RUNNING",
          runOutcome: "running",
          closed: false,
          runIds: ["run-1", "resume_1"],
          workSegments: [
            { runId: "run-1", state: "COMPLETED" },
            { runId: "resume_1", state: "RUNNING" },
          ],
        },
      }),
    ]);

    const header = state()?.rowsById[headerId];
    expect(header?.kind).toBe("turnHeader");
    if (header?.kind === "turnHeader") {
      expect(header.payload.state).toBe("RUNNING");
      expect(header.payload.closed).toBe(false);
    }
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

  it("applies an interval frame covering filtered seqs", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());

    const applied = useConversationProjectionStore.getState().applyDeltas(
      SESSION,
      [
        {
          // replayable 过滤掉 3..5，下一帧区间 (2, 6] 覆盖空洞。
          frame: { ...frame(6), fromSeq: 2, toSeq: 6 },
          delta: { op: "appendText", rowId: "llm:1", text: "x" },
        },
      ]
    );

    expect(applied).toBe(true);
    expect(state()?.seq).toBe(6);
    expect(rowText(state()?.rowsById["llm:1"])).toBe("hellox");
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

  it("keeps original createdAt for optimistic commands added or hydrated", () => {
    const store = useConversationProjectionStore.getState();
    store.addOptimisticCommand({
      commandId: "cmd-add",
      requestId: "req-add",
      sessionId: SESSION,
      text: "新增命令",
      createdAt: 12345,
    });
    store.hydrateOptimisticCommands(SESSION, [
      {
        commandId: "cmd-hydrate",
        requestId: "req-hydrate",
        text: "水合命令",
        createdAt: 67890,
      },
    ]);

    expect(
      useConversationProjectionStore.getState().optimistic["cmd-add"].createdAt
    ).toBe(12345);
    expect(
      useConversationProjectionStore.getState().optimistic["cmd-hydrate"]
        .createdAt
    ).toBe(67890);
  });

  it("broadcasts session index only when a delta changes session status", () => {
    useConversationProjectionStore.getState().applySnapshot(
      SESSION,
      snapshot({
        status: "RUNNING",
        rows: [
          row(),
          row({
            rowId: "turn:turn-1:header",
            entityId: "turn:turn-1:header",
            kind: "turnHeader",
            status: "RUNNING",
            payload: { title: "进行中", startedAt: "2026-12-08T10:00:00.000Z" },
          }),
        ],
      })
    );
    syncMocks.publishSessionsIndexChanged.mockReset();

    useConversationProjectionStore.getState().applyDelta(
      SESSION,
      frame(3),
      { op: "updateStatus", rowId: "turn:turn-1:header", status: "COMPLETED" }
    );
    expect(syncMocks.publishSessionsIndexChanged).toHaveBeenCalledTimes(1);

    syncMocks.publishSessionsIndexChanged.mockReset();
    useConversationProjectionStore.getState().applyDelta(
      SESSION,
      frame(4),
      { op: "appendText", rowId: "llm:1", text: "!" }
    );
    expect(syncMocks.publishSessionsIndexChanged).not.toHaveBeenCalled();
  });

  it("prunes optimistic commands when their inactive session is evicted", () => {
    const store = useConversationProjectionStore.getState();
    store.setSessionActive("active-session", true);
    store.addOptimisticCommand({
      commandId: "cmd-active",
      requestId: "req-active",
      sessionId: "active-session",
      text: "活动会话命令",
    });

    for (let index = 0; index < 12; index += 1) {
      const sessionId = `session-${index}`;
      store.setSessionActive(sessionId, true);
      if (index === 0 || index === 11) {
        store.addOptimisticCommand({
          commandId: `cmd-${index}`,
          requestId: `req-${index}`,
          sessionId,
          text: `消息 ${index}`,
        });
      }
      store.applySnapshot(
        sessionId,
        snapshot({
          sessionId,
          rows: [row({ sessionId, rowId: `llm:${index}` })],
        })
      );
      store.setSessionActive(sessionId, false);
    }

    const current = useConversationProjectionStore.getState();
    expect(current.sessions["session-0"]).toBeUndefined();
    expect(current.optimistic["cmd-0"]).toBeUndefined();
    expect(current.optimistic["cmd-11"]).toBeDefined();
    expect(current.optimistic["cmd-active"]).toBeDefined();
  });

  it("appends tool input fragments and counts, discards unknown field", () => {
    const store = useConversationProjectionStore.getState();
    store.applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row({
            rowId: "tool:1",
            entityId: "tool:1",
            kind: "toolCall",
            payload: {
              toolName: "Write",
              inputText: "window-1",
              inputTruncated: false,
              inputLength: 100,
              inputBodyLength: 90,
              inputLineCount: 5,
            },
          }),
        ],
      })
    );
    expect(
      store.applyDelta(SESSION, frame(3), {
        op: "appendText",
        rowId: "tool:1",
        field: "inputText",
        text: "frag-a",
        inputLength: 160,
        inputLineCount: 8,
      })
    ).toBe(true);
    let payload = state()?.rowsById["tool:1"].payload as Record<
      string,
      unknown
    >;
    expect(payload.inputText).toBe("window-1frag-a");
    expect(payload.inputLength).toBe(160);
    expect(payload.inputLineCount).toBe(8);
    // 空片段只更新计数（敏感值被脱敏扣住时 chip 仍跳动）。
    store.applyDelta(SESSION, frame(4), {
      op: "appendText",
      rowId: "tool:1",
      field: "inputText",
      text: "",
      inputLength: 220,
      inputLineCount: 11,
    });
    payload = state()?.rowsById["tool:1"].payload as Record<string, unknown>;
    expect(payload.inputText).toBe("window-1frag-a");
    expect(payload.inputLineCount).toBe(11);
    // 未知 field 丢弃不炸，水位照常推进。
    expect(
      store.applyDelta(SESSION, frame(5), {
        op: "appendText",
        rowId: "tool:1",
        field: "futureField",
        text: "nope",
      })
    ).toBe(true);
    expect(state()?.seq).toBe(5);
    payload = state()?.rowsById["tool:1"].payload as Record<string, unknown>;
    expect(payload.inputText).toBe("window-1frag-a");
    // 终态 upsert 整行收口回窗口口径。
    store.applyDelta(SESSION, frame(6), {
      op: "upsertRow",
      row: row({
        rowId: "tool:1",
        entityId: "tool:1",
        kind: "toolCall",
        status: "COMPLETED",
        payload: {
          toolName: "Write",
          inputText: "window-final",
          inputTruncated: true,
          inputLength: 5000,
          inputLineCount: 200,
        },
      }),
    });
    payload = state()?.rowsById["tool:1"].payload as Record<string, unknown>;
    expect(payload.inputText).toBe("window-final");
    expect(payload.inputLineCount).toBe(200);
  });

  it("batch merges input fragments with latest counts only same field", () => {
    const store = useConversationProjectionStore.getState();
    store.applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row({
            rowId: "tool:1",
            entityId: "tool:1",
            kind: "toolCall",
            payload: { toolName: "Write", inputText: "w", inputLineCount: 1 },
          }),
        ],
      })
    );
    const applied = store.applyDeltas(SESSION, [
      {
        frame: frame(3),
        delta: {
          op: "appendText",
          rowId: "tool:1",
          field: "inputText",
          text: "a",
          inputLineCount: 2,
        },
      },
      {
        frame: frame(4),
        delta: {
          op: "appendText",
          rowId: "tool:1",
          field: "inputText",
          text: "b",
          inputLineCount: 3,
        },
      },
    ]);
    expect(applied).toBe(true);
    const payload = state()?.rowsById["tool:1"].payload as Record<
      string,
      unknown
    >;
    expect(payload.inputText).toBe("wab");
    expect(payload.inputLineCount).toBe(3);
    expect(state()?.seq).toBe(4);
  });


  it("caps accumulated tool input text keeping head and tail", () => {
    const store = useConversationProjectionStore.getState();
    store.applySnapshot(
      SESSION,
      snapshot({
        rows: [
          row({
            rowId: "tool:1",
            entityId: "tool:1",
            kind: "toolCall",
            payload: {
              toolName: "Write",
              inputText: '{"file_path":"big.ts","content":"',
              inputLineCount: 1,
            },
          }),
        ],
      })
    );
    store.applyDelta(SESSION, frame(3), {
      op: "appendText",
      rowId: "tool:1",
      field: "inputText",
      text: "x".repeat(40000) + "tail-marker",
      inputLength: 40040,
      inputLineCount: 2000,
    });
    const payload = state()?.rowsById["tool:1"].payload as Record<
      string,
      unknown
    >;
    const inputText = String(payload.inputText);
    expect(inputText.length).toBeLessThanOrEqual(32768);
    expect(inputText.startsWith('{"file_path":"big.ts"')).toBe(true);
    expect(inputText.endsWith("tail-marker")).toBe(true);
    expect(payload.inputLineCount).toBe(2000);
  });

});
