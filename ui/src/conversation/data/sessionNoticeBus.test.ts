import { describe, expect, it, vi } from "vitest";

import {
  emitSessionNotice,
  normalizeSessionNotice,
  subscribeSessionNotice,
} from "./sessionNoticeBus";

describe("session notice bus", () => {
  it("routes notices by session and ignores unknown kinds at the consumer", () => {
    const handler = vi.fn();
    const unsubscribe = subscribeSessionNotice("session-1", handler);

    emitSessionNotice("session-2", { kind: "workspace.watch", payload: {} });
    emitSessionNotice("session-1", {
      kind: "workspace.watch",
      payload: { kind: "workspace.watch", rootSessionId: "session-1" },
    });

    expect(handler).toHaveBeenCalledTimes(1);
    expect(handler.mock.calls[0]?.[0]).toMatchObject({
      kind: "workspace.watch",
    });
    unsubscribe();
    emitSessionNotice("session-1", { kind: "workspace.watch", payload: {} });
    expect(handler).toHaveBeenCalledTimes(1);
  });

  it("drops payloads without a kind", () => {
    expect(normalizeSessionNotice(null)).toBeNull();
    expect(normalizeSessionNotice({})).toBeNull();
    expect(normalizeSessionNotice({ kind: "  " })).toBeNull();
    expect(normalizeSessionNotice({ kind: "background.wake", requestId: "r1" }))
      .toEqual({
        kind: "background.wake",
        payload: { kind: "background.wake", requestId: "r1" },
      });
  });
});
