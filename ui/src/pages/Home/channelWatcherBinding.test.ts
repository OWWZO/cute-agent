import { describe, expect, it } from "vitest";
import { resolveChannelWatcherBindingId } from "./channelWatcherBinding";

describe("resolveChannelWatcherBindingId", () => {
  it("does not read bindingId when no channel session is active", () => {
    expect(resolveChannelWatcherBindingId(null, "chat", undefined)).toBeNull();
  });

  it("returns bindingId only for the currently open channel session", () => {
    expect(
      resolveChannelWatcherBindingId(
        { sessionId: "session-1", bindingId: 42 },
        "chat",
        "session-1"
      )
    ).toBe(42);
    expect(
      resolveChannelWatcherBindingId(
        { sessionId: "session-1", bindingId: 42 },
        "chat",
        "session-2"
      )
    ).toBeNull();
    expect(
      resolveChannelWatcherBindingId(
        { sessionId: "session-1", bindingId: 42 },
        "mrage",
        "session-1"
      )
    ).toBeNull();
  });
});
