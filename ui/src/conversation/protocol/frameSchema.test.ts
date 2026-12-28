import { describe, expect, it } from "vitest";

import {
  normalizeConversationDelta,
  normalizeConversationFrame,
} from "./delta";
import { normalizeConversationSnapshot } from "./snapshot";

/**
 * zod 边界校验语义：未知键剥离（版本偏斜兼容）、未知 op / frameType
 * 丢弃、未知 row kind 降级 systemNotice、未知 notice kind 保留。
 */
describe("conversation frame zod boundary", () => {
  it("strips unknown envelope and delta keys", () => {
    const frame = normalizeConversationFrame({
      frameType: "delta",
      protocolVersion: "3.1",
      topic: "conversation",
      sessionId: "s1",
      logEpoch: "epoch-1",
      seq: 7,
      fromSeq: 6,
      toSeq: 7,
      sentAt: "2026-12-28T00:00:00Z",
      futureEnvelopeField: { nested: true },
      payload: {
        op: "appendText",
        rowId: "row-1",
        text: "hi",
        futureDeltaField: 1,
      },
    });
    expect(frame).toEqual({
      frameType: "delta",
      protocolVersion: "3.1",
      topic: "conversation",
      sessionId: "s1",
      logEpoch: "epoch-1",
      seq: 7,
      fromSeq: 6,
      toSeq: 7,
      sentAt: "2026-12-28T00:00:00Z",
      payload: { op: "appendText", rowId: "row-1", text: "hi" },
    });
  });

  it("falls back on missing or mistyped envelope fields", () => {
    const frame = normalizeConversationFrame({
      frameType: "heartbeat",
      seq: "7",
      payload: { ignored: true },
    });
    expect(frame).toMatchObject({
      frameType: "heartbeat",
      protocolVersion: "3.0",
      topic: "conversation",
      sessionId: "",
      seq: 0,
      payload: null,
    });
    expect(frame && "fromSeq" in frame).toBe(false);
  });

  it("drops unknown ops and frame types, keeps unknown notice kinds", () => {
    expect(
      normalizeConversationDelta({ op: "patchRow", rowId: "row-1" })
    ).toBeNull();
    expect(normalizeConversationFrame({ frameType: "future" })).toBeNull();
    const notice = normalizeConversationFrame({
      frameType: "notice",
      payload: { kind: "future.notice", detail: 1 },
    });
    expect(notice?.frameType).toBe("notice");
    expect(notice?.frameType === "notice" && notice.payload).toEqual({
      kind: "future.notice",
      detail: 1,
    });
    expect(
      normalizeConversationFrame({
        frameType: "notice",
        payload: { kind: "  " },
      })
    ).toBeNull();
  });

  it("degrades unknown row kind to systemNotice through upsertRow", () => {
    const delta = normalizeConversationDelta({
      op: "upsertRow",
      row: {
        rowId: "row-9",
        kind: "futureKind",
        payload: { message: "from the future" },
        futureRowField: true,
      },
    });
    expect(delta?.op).toBe("upsertRow");
    expect(delta?.row?.kind).toBe("systemNotice");
    expect(
      delta?.row?.kind === "systemNotice" && delta.row.payload.unknownKind
    ).toBe("futureKind");
  });

  it("strips unknown snapshot keys and defaults mistyped scalars", () => {
    const snapshot = normalizeConversationSnapshot({
      sessionId: "s1",
      seq: "2",
      status: "NOPE",
      rows: "not-an-array",
      hasOlder: "yes",
      oldestCursor: "",
      futureSnapshotField: 1,
    });
    expect(snapshot).toMatchObject({
      sessionId: "s1",
      seq: 0,
      watermark: 0,
      status: "COMPLETED",
      rows: [],
      hasOlder: false,
      oldestCursor: null,
      latestRequestId: null,
    });
    expect(snapshot && "futureSnapshotField" in snapshot).toBe(false);
  });
});
