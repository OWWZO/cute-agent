import { describe, expect, it } from "vitest";

import {
  collectPendingReplayIds,
  isContinuationRequestId,
} from "./turnGroups";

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

describe("isContinuationRequestId", () => {
  it("只把 resume_ 前缀视为续跑", () => {
    expect(isContinuationRequestId("resume_abc")).toBe(true);
    expect(isContinuationRequestId("req-1")).toBe(false);
    expect(isContinuationRequestId("")).toBe(false);
    expect(isContinuationRequestId(undefined)).toBe(false);
  });
});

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
