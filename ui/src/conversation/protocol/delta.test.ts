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
        op: "appendText",
        rowId: "tool:1",
        field: "inputText",
        text: "frag",
        inputTruncated: true,
        inputLength: 5000,
        inputBodyLength: 4900,
        inputLineCount: 200,
      })
    ).toEqual({
      op: "appendText",
      rowId: "tool:1",
      field: "inputText",
      text: "frag",
      inputTruncated: true,
      inputLength: 5000,
      inputBodyLength: 4900,
      inputLineCount: 200,
    });
    // 未知 field 保留给 store 丢弃推进水位；计数类型不对降级缺省不丢帧。
    expect(
      normalizeConversationDelta({
        op: "appendText",
        rowId: "tool:1",
        field: "futureField",
        text: "x",
        inputLength: "oops",
      })
    ).toMatchObject({ op: "appendText", field: "futureField", text: "x" });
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
    const delta = normalizeConversationFrame({
      frameType: "delta",
      sessionId: "s1",
      logEpoch: "epoch-1",
      seq: 7,
      fromSeq: 6,
      toSeq: 7,
      payload: { op: "removeRow", rowId: "row-1" },
    });
    expect(delta).toMatchObject({
      frameType: "delta",
      sessionId: "s1",
      logEpoch: "epoch-1",
      seq: 7,
      fromSeq: 6,
      toSeq: 7,
    });
    expect(delta?.frameType === "delta" && delta.payload).toEqual({
      op: "removeRow",
      rowId: "row-1",
    });
    expect(normalizeConversationFrame({ frameType: "future" })).toBeNull();
    expect(normalizeConversationFrame(null)).toBeNull();
  });

  it("normalizes each frame payload once at the boundary", () => {
    const snapshot = normalizeConversationFrame({
      frameType: "snapshot",
      sessionId: "s1",
      payload: { sessionId: "s1", seq: 2, rows: [] },
    });
    expect(snapshot?.frameType).toBe("snapshot");
    expect(snapshot?.frameType === "snapshot" && snapshot.payload.rows).toEqual(
      []
    );

    const notice = normalizeConversationFrame({
      frameType: "notice",
      payload: { kind: "background.wake", source: "background" },
    });
    expect(notice?.frameType).toBe("notice");
    expect(notice?.frameType === "notice" && notice.payload.kind).toBe(
      "background.wake"
    );

    expect(
      normalizeConversationFrame({ frameType: "heartbeat", payload: null })
    ).toMatchObject({ frameType: "heartbeat", payload: null });
    expect(
      normalizeConversationFrame({ frameType: "delta", payload: { op: "nope" } })
    ).toBeNull();
    expect(
      normalizeConversationFrame({ frameType: "notice", payload: {} })
    ).toBeNull();
  });
});
