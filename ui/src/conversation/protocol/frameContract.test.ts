import { describe, expect, it } from "vitest";

import fixtures from "./__fixtures__/frames.json";
import { normalizeConversationFrame } from "./delta";

describe("conversation frame contract fixture", () => {
  it("parses every fixture into the matching discriminated branch", () => {
    const hello = normalizeConversationFrame(fixtures.hello);
    expect(hello?.frameType).toBe("hello");
    expect(hello?.frameType === "hello" && hello.payload?.connectionId).toBe(
      "conn-1"
    );

    const snapshot = normalizeConversationFrame(fixtures.snapshot);
    expect(snapshot?.frameType).toBe("snapshot");
    expect(
      snapshot?.frameType === "snapshot" && snapshot.payload.sessionId
    ).toBe("s1");

    const delta = normalizeConversationFrame(fixtures.delta);
    expect(delta?.frameType).toBe("delta");
    expect(delta?.frameType === "delta" && delta.payload.op).toBe(
      "appendText"
    );

    const notice = normalizeConversationFrame(fixtures.notice);
    expect(notice?.frameType).toBe("notice");
    expect(notice?.frameType === "notice" && notice.payload.kind).toBe(
      "workspace.changed"
    );

    expect(normalizeConversationFrame(fixtures.heartbeat)).toMatchObject({
      frameType: "heartbeat",
      payload: null,
    });

    const error = normalizeConversationFrame(fixtures.error);
    expect(error?.frameType).toBe("error");
    expect(error?.frameType === "error" && error.payload?.code).toBe("E1");
  });
});
