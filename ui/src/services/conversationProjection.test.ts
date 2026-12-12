import { describe, expect, it, vi } from "vitest";

const getMock = vi.hoisted(() => vi.fn());

vi.mock("./index", () => ({ default: { get: getMock } }));

import { conversationProjectionApi } from "./conversationProjection";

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
