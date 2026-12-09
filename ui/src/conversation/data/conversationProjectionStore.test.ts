import { beforeEach, describe, expect, it } from "vitest";

import type { ConversationFrame } from "../protocol/delta";
import type { ConversationRow, ConversationSnapshot } from "../protocol/rows";
import {
  MAX_INACTIVE_SESSION_PROJECTIONS,
  createEmptySessionProjection,
  useConversationProjectionStore,
} from "./conversationProjectionStore";

const SESSION = "session-1";

function row(overrides: Partial<ConversationRow> = {}): ConversationRow {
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
  };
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

function frame(seq: number, overrides: Partial<ConversationFrame> = {}): ConversationFrame {
  return {
    protocolVersion: "1.0",
    frameType: "delta",
    topic: "conversation",
    sessionId: SESSION,
    logEpoch: "epoch-1",
    seq,
    sentAt: "2026-12-08T10:00:01.000Z",
    payload: null,
    ...overrides,
  };
}

function state() {
  return useConversationProjectionStore.getState().sessions[SESSION];
}

describe("conversation projection store", () => {
  beforeEach(() => {
    useConversationProjectionStore.setState({
      sessions: { [SESSION]: createEmptySessionProjection(SESSION) },
    });
  });

  it("replaces the whole row set on snapshot", () => {
    useConversationProjectionStore.getState().applySnapshot(SESSION, snapshot());
    expect(state()?.seq).toBe(2);
    expect(state()?.rowsById["llm:1"]?.payload.text).toBe("hello");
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
    expect(state()?.rowsById["llm:1"]?.payload.text).toBe("hello!");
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
    expect(state()?.rowsById["llm:old"]?.payload.text).toBe("older");
    expect(state()?.rowsById["llm:new"]?.payload.text).toBe("hello");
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
});
