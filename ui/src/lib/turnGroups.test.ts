import { describe, expect, it } from "vitest";

import { collectPendingReplayIds } from "./turnGroups";

function chat(partial: Partial<CHAT.ChatItem>): CHAT.ChatItem {
  return {
    sessionId: "s1",
    query: "q",
    files: [],
    forceStop: false,
    loading: false,
    multiAgent: { tasks: [] },
    tasks: [],
    ...partial,
  } as CHAT.ChatItem;
}

describe("collectPendingReplayIds", () => {
  it("收集还没有回放的 run，跳过已加载或明确无回放的 run", () => {
    expect(
      collectPendingReplayIds([
        chat({ requestId: "req-a" }),
        chat({ requestId: "req-b", replayLoaded: true }),
        chat({ requestId: "req-c", replayAvailable: false }),
        chat({ requestId: "" }),
      ])
    ).toEqual(["req-a"]);
  });
});
