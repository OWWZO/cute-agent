import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import {
  type ConversationProjectionProgress,
  dispatchConversationProjectionProgress,
  publishConversationProgress,
  publishSessionStatusChanged,
  publishSessionsIndexChanged,
  resetConversationProjectionSyncForTest,
  subscribeConversationProjectionProgress,
  subscribeSessionStatusChanged,
  subscribeSessionsIndexChanged,
} from "./conversationProjectionSync";

class FakeBroadcastChannel {
  static instances: FakeBroadcastChannel[] = [];

  onmessage: ((event: MessageEvent) => void) | null = null;
  readonly posted: unknown[] = [];
  closed = false;

  constructor(readonly name: string) {
    FakeBroadcastChannel.instances.push(this);
  }

  postMessage(value: unknown): void {
    this.posted.push(value);
  }

  close(): void {
    this.closed = true;
  }

  unref(): void {
    // Node 的 BroadcastChannel 提供；这里只为与真实实现同形。
  }

  emit(value: unknown): void {
    this.onmessage?.({ data: value } as MessageEvent);
  }
}

describe("conversation projection cross-tab sync", () => {
  let received: ConversationProjectionProgress[];
  let unsubscribe: () => void;

  beforeEach(() => {
    vi.useFakeTimers();
    FakeBroadcastChannel.instances = [];
    vi.stubGlobal("BroadcastChannel", FakeBroadcastChannel);
    resetConversationProjectionSyncForTest();
    received = [];
    unsubscribe = subscribeConversationProjectionProgress((progress) => {
      received.push(progress);
    });
  });

  afterEach(() => {
    unsubscribe();
    resetConversationProjectionSyncForTest();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("coalesces rapid progress into one broadcast with the highest seq", () => {
    publishConversationProgress("session-1", "epoch-1", 1);
    publishConversationProgress("session-1", "epoch-1", 3);
    publishConversationProgress("session-1", "epoch-1", 2);

    vi.advanceTimersByTime(80);

    const channel = FakeBroadcastChannel.instances[0];
    expect(channel?.name).toBe("cute-conversation-projection-v1");
    expect(channel?.posted).toHaveLength(1);
    const message = channel?.posted[0] as Record<string, unknown>;
    expect(message).toMatchObject({
      type: "progress",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
    });
    expect(typeof message.clientId).toBe("string");
    expect(message.clientId).not.toBe("");
  });

  it("ignores a broadcast that came from this tab", () => {
    publishConversationProgress("session-1", "epoch-1", 4);
    vi.advanceTimersByTime(80);
    const channel = FakeBroadcastChannel.instances[0];
    const message = channel?.posted[0];

    channel?.emit(message);

    expect(received).toHaveLength(0);
  });

  it("delivers another tab's progress to the listener", () => {
    FakeBroadcastChannel.instances[0]?.emit({
      type: "progress",
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 7,
    });

    expect(received).toEqual([
      {
        clientId: "tab-b",
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 7,
      },
    ]);
  });

  it("drops malformed broadcasts", () => {
    dispatchConversationProjectionProgress({ clientId: "tab-b" });
    dispatchConversationProjectionProgress(null);

    expect(received).toHaveLength(0);
  });

  it("degrades to a no-op when BroadcastChannel is unavailable", () => {
    unsubscribe();
    resetConversationProjectionSyncForTest();
    vi.stubGlobal("BroadcastChannel", undefined);
    received = [];
    unsubscribe = subscribeConversationProjectionProgress((progress) => {
      received.push(progress);
    });

    expect(() => {
      publishConversationProgress("session-1", "epoch-1", 1);
      vi.advanceTimersByTime(80);
    }).not.toThrow();
    expect(received).toHaveLength(0);
  });

  it("broadcasts a sessions-index refresh request without payload", () => {
    publishSessionsIndexChanged();
    publishSessionsIndexChanged();

    vi.advanceTimersByTime(240);

    const channel = FakeBroadcastChannel.instances[0];
    expect(channel?.posted).toHaveLength(1);
    expect(channel?.posted[0]).toMatchObject({ type: "sessions-index" });
  });

  it("notifies this tab's sessions-index listener once, debounced", () => {
    let refreshes = 0;
    const stop = subscribeSessionsIndexChanged(() => {
      refreshes += 1;
    });

    publishSessionsIndexChanged();
    publishSessionsIndexChanged();
    expect(refreshes).toBe(0);

    vi.advanceTimersByTime(240);
    expect(refreshes).toBe(1);

    // 本页广播的回声被 clientId 过滤，不会二次通知。
    const channel = FakeBroadcastChannel.instances[0];
    channel?.emit(channel?.posted[0]);
    expect(refreshes).toBe(1);
    stop();
  });

  it("notifies another tab's sessions-index listener", () => {
    let refreshes = 0;
    const stop = subscribeSessionsIndexChanged(() => {
      refreshes += 1;
    });

    FakeBroadcastChannel.instances[0]?.emit({
      type: "sessions-index",
      clientId: "tab-b",
      at: 1,
    });
    FakeBroadcastChannel.instances[0]?.emit({
      type: "progress",
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 1,
    });

    expect(refreshes).toBe(1);
    stop();
  });

  it("broadcasts terminal session status directly to other tabs", () => {
    const seen: Array<[string, string]> = [];
    const stop = subscribeSessionStatusChanged((sessionId, status) => {
      seen.push([sessionId, status]);
    });

    publishSessionStatusChanged("session-1", "SUCCESS");

    const channel = FakeBroadcastChannel.instances[0];
    expect(channel?.posted[0]).toMatchObject({
      type: "session-status",
      sessionId: "session-1",
      status: "SUCCESS",
    });
    expect(seen).toEqual([["session-1", "SUCCESS"]]);

    channel?.emit({
      type: "session-status",
      clientId: "tab-b",
      sessionId: "session-2",
      status: "FAILED",
    });
    expect(seen).toEqual([
      ["session-1", "SUCCESS"],
      ["session-2", "FAILED"],
    ]);
    stop();
  });
});
