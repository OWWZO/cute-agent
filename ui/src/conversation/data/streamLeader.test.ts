import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { acquireSessionStreamLeadership } from "./streamLeader";

type FakeChannel = {
  onmessage: ((event: { data: unknown }) => void) | null;
  postMessage: (data: unknown) => void;
  close: () => void;
};

const channels = new Map<string, Set<FakeChannel>>();
const realNavigator = globalThis.navigator;

function createFakeLocks() {
  const held = new Set<string>();
  const waiters = new Map<string, Array<() => void>>();
  return {
    async request(
      name: string,
      _options: unknown,
      callback: () => Promise<void>
    ): Promise<void> {
      if (held.has(name)) {
        await new Promise<void>((resolve) => {
          const queue = waiters.get(name) ?? [];
          queue.push(() => {
            held.add(name);
            resolve();
          });
          waiters.set(name, queue);
        });
      } else {
        held.add(name);
      }
      try {
        await callback();
      } finally {
        held.delete(name);
        const next = waiters.get(name)?.shift();
        next?.();
      }
    },
  };
}

class TestBroadcastChannel implements FakeChannel {
  onmessage: ((event: { data: unknown }) => void) | null = null;
  private readonly name: string;

  constructor(name: string) {
    this.name = name;
    const set = channels.get(name) ?? new Set<FakeChannel>();
    set.add(this);
    channels.set(name, set);
  }

  postMessage(data: unknown): void {
    const set = channels.get(this.name);
    if (!set) {
      return;
    }
    for (const channel of set) {
      if (channel === this) {
        continue;
      }
      queueMicrotask(() => channel.onmessage?.({ data }));
    }
  }

  close(): void {
    channels.get(this.name)?.delete(this);
  }
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

describe("session stream leadership", () => {
  beforeEach(() => {
    channels.clear();
    vi.stubGlobal("window", globalThis);
    vi.stubGlobal("BroadcastChannel", TestBroadcastChannel);
    Object.defineProperty(globalThis, "navigator", {
      configurable: true,
      value: { locks: createFakeLocks() },
    });
  });

  afterEach(() => {
    Object.defineProperty(globalThis, "navigator", {
      configurable: true,
      value: realNavigator,
    });
    vi.unstubAllGlobals();
  });

  it("elects one leader and forwards the current snapshot to followers", async () => {
    const leaderRoles: string[] = [];
    const followerFrames: unknown[] = [];
    const leader = acquireSessionStreamLeadership({
      sessionId: "session-1",
      onRoleChange: (role) => leaderRoles.push(role),
      onFrame: vi.fn(),
      getSnapshotFrame: () => ({
        frameType: "snapshot",
        sessionId: "session-1",
        payload: { rows: [] },
      }),
    });
    await sleep(20);
    expect(leader.role()).toBe("leader");
    expect(leaderRoles).toEqual(["leader"]);

    const follower = acquireSessionStreamLeadership({
      sessionId: "session-1",
      onRoleChange: vi.fn(),
      onFrame: (frame) => followerFrames.push(frame),
      getSnapshotFrame: () => null,
    });
    await sleep(150);
    expect(follower.role()).toBe("follower");

    followerFrames.length = 0;
    follower.requestSnapshot();
    await sleep(20);
    expect(followerFrames).toEqual([
      {
        frameType: "snapshot",
        sessionId: "session-1",
        payload: { rows: [] },
      },
    ]);

    follower.release();
    leader.release();
  });

  it("lets the follower take over after the leader releases the lock", async () => {
    const followerRoles: string[] = [];
    const leader = acquireSessionStreamLeadership({
      sessionId: "session-2",
      onRoleChange: () => undefined,
      onFrame: () => undefined,
      getSnapshotFrame: () => null,
    });
    await sleep(20);

    const follower = acquireSessionStreamLeadership({
      sessionId: "session-2",
      onRoleChange: (role) => followerRoles.push(role),
      onFrame: () => undefined,
      getSnapshotFrame: () => null,
    });
    await sleep(150);
    expect(follower.role()).toBe("follower");

    leader.release();
    await sleep(30);
    expect(follower.role()).toBe("leader");
    expect(followerRoles).toEqual(["follower", "leader"]);
    follower.release();
  });
});
