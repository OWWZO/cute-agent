import { describe, expect, it, vi } from "vitest";

const getMock = vi.hoisted(() => vi.fn());

vi.mock("./index", () => ({ default: { get: getMock } }));

import {
  buildConversationRowsStreamUrl,
  chooseConversationDelivery,
  conversationProjectionApi,
} from "./conversationProjection";

describe("conversationProjectionApi", () => {
  it("keeps the REST snapshot fallback silent", async () => {
    getMock.mockResolvedValueOnce({});

    await conversationProjectionApi.getSnapshot("session-new", 4);

    expect(getMock).toHaveBeenCalledWith(
      "/api/agent/conversation/sessions/session-new/rows",
      { tailRuns: 4 },
      { silent: true }
    );
  });

  it("keeps older-page fetch silent when the cursor is stale", async () => {
    getMock.mockRejectedValueOnce(new Error("stale cursor"));

    await expect(
      conversationProjectionApi.getOlderSnapshot("session-old", "cursor", 4)
    ).rejects.toThrow("stale cursor");

    expect(getMock).toHaveBeenCalledWith(
      "/api/agent/conversation/sessions/session-old/rows/older",
      { beforeCursor: "cursor", tailRuns: 4 },
      { silent: true }
    );
  });
});

describe("conversation delivery tier", () => {
  it("only sends delivery param for replayable", () => {
    expect(buildConversationRowsStreamUrl("s1", 8)).not.toContain("delivery=");
    expect(
      buildConversationRowsStreamUrl("s1", 8, undefined, null, "continuous")
    ).not.toContain("delivery=");
    expect(
      buildConversationRowsStreamUrl("s1", 8, undefined, null, "replayable")
    ).toContain("delivery=replayable");
  });

  it("only sends last_event_seq with a resume base and positive eventSeq", () => {
    const base = { logEpoch: "epoch-1", seq: 12, eventSeq: 34 };
    expect(buildConversationRowsStreamUrl("s1", 8, undefined, base)).toContain(
      "last_event_seq=34"
    );
    expect(
      buildConversationRowsStreamUrl("s1", 8, undefined, {
        logEpoch: "epoch-1",
        seq: 12,
        eventSeq: 0,
      })
    ).not.toContain("last_event_seq=");
    expect(buildConversationRowsStreamUrl("s1", 8)).not.toContain(
      "last_event_seq="
    );
  });

  it("manual switch wins over network, weak network picks replayable", () => {
    const store = new Map<string, string>();
    vi.stubGlobal("localStorage", {
      getItem: (key: string) => store.get(key) ?? null,
    });
    vi.stubGlobal("navigator", { connection: { effectiveType: "3g" } });
    try {
      store.set("cute.conversation.delivery", "replayable");
      expect(chooseConversationDelivery()).toBe("replayable");
      store.set("cute.conversation.delivery", "continuous");
      expect(chooseConversationDelivery()).toBe("continuous");
      store.clear();
      expect(chooseConversationDelivery()).toBe("replayable");
      vi.stubGlobal("navigator", { connection: { effectiveType: "4g" } });
      expect(chooseConversationDelivery()).toBe("continuous");
    } finally {
      vi.unstubAllGlobals();
    }
  });
});
