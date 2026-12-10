import { describe, expect, it } from "vitest";

import {
  normalizeConversationDelta,
  normalizeConversationFrame,
} from "./delta";

describe("conversation delta protocol", () => {
  it("normalizes the five frozen operations", () => {
    expect(
      normalizeConversationDelta({
        op: "upsertRow",
        row: { rowId: "row-1", kind: "assistantText", payload: { text: "hi" } },
      })
    ).toMatchObject({ op: "upsertRow", row: { rowId: "row-1" } });
    expect(
      normalizeConversationDelta({ op: "appendText", rowId: "row-1", text: "!" })
    ).toEqual({ op: "appendText", rowId: "row-1", text: "!" });
    expect(
      normalizeConversationDelta({
        op: "updateStatus",
        rowId: "row-1",
        status: "COMPLETED",
      })
    ).toEqual({ op: "updateStatus", rowId: "row-1", status: "COMPLETED" });
    expect(
      normalizeConversationDelta({ op: "removeRow", rowId: "row-1" })
    ).toEqual({ op: "removeRow", rowId: "row-1" });
    expect(
      normalizeConversationDelta({
        op: "updateState",
        state: {
          control: { phase: "running", canStop: true, stopState: "stoppable" },
          pendingInteractions: [{ rowId: "hitl:1" }],
        },
      })
    ).toMatchObject({
      op: "updateState",
      state: {
        control: { phase: "running", canStop: true },
        pendingInteractions: [{ rowId: "hitl:1" }],
      },
    });
  });

  it("drops unknown operations instead of guessing", () => {
    expect(normalizeConversationDelta({ op: "patchRow", rowId: "row-1" })).toBeNull();
    expect(normalizeConversationDelta({ op: "upsertRow", row: {} })).toBeNull();
    expect(normalizeConversationDelta({ op: "appendText", rowId: "row-1" })).toBeNull();
    expect(
      normalizeConversationDelta({ op: "updateStatus", rowId: "row-1", status: "NOPE" })
    ).toBeNull();
    expect(normalizeConversationDelta({ op: "updateState" })).toBeNull();
    expect(normalizeConversationDelta({ op: "updateState", state: null })).toBeNull();
  });

  it("keeps the frame envelope and ignores unknown frame types", () => {
    expect(
      normalizeConversationFrame({
        frameType: "delta",
        sessionId: "s1",
        logEpoch: "epoch-1",
        seq: 7,
        payload: { op: "removeRow", rowId: "row-1" },
      })
    ).toMatchObject({
      frameType: "delta",
      sessionId: "s1",
      logEpoch: "epoch-1",
      seq: 7,
    });
    expect(normalizeConversationFrame({ frameType: "future" })).toBeNull();
    expect(normalizeConversationFrame(null)).toBeNull();
  });
});
