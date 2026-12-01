import { describe, expect, it } from "vitest";
import type { ConversationHistoryPage } from "@/services/agentConversation";
import {
  isRunPendingError,
  mergeRunTimelineSource,
  mergeSessionHistoryPages,
  planTerminalReplay,
  runWithConcurrency,
  selectReplayRequestIds,
  shouldDeferLiveRunReplay,
} from "./useSessionTimeline";

function page(
  runs: ConversationHistoryPage["runs"],
  nextCursor: string | null,
  hasMore: boolean
): ConversationHistoryPage {
  return {
    sessionId: "session-pages",
    title: "分页会话",
    status: "SUCCESS",
    collaborationMode: "normal",
    runCount: runs.length,
    finishedRunCount: runs.length,
    failedRunCount: 0,
    runs,
    nextCursor,
    hasMore,
  };
}

describe("mergeSessionHistoryPages", () => {
  it("按 requestId 追加新页并去重", () => {
    const existing = page([
      { requestId: "req-1", status: "SUCCESS", queryPreview: "一", hasReplay: true },
      { requestId: "req-2", status: "SUCCESS", queryPreview: "二", hasReplay: true },
    ], "cursor-2", true);
    const next = page([
      { requestId: "req-2", status: "SUCCESS", queryPreview: "二", hasReplay: true },
      { requestId: "req-3", status: "SUCCESS", queryPreview: "三", hasReplay: true },
    ], null, false);

    const merged = mergeSessionHistoryPages(existing, next);

    expect(merged.runs.map((run) => run.requestId)).toEqual([
      "req-1",
      "req-2",
      "req-3",
    ]);
    expect(merged.nextCursor).toBeNull();
    expect(merged.hasMore).toBe(false);
  });
});

describe("mergeRunTimelineSource", () => {
  it("历史回放晚到时不会把实时已经拿到的步骤覆盖掉", () => {
    const merged = mergeRunTimelineSource(
      {
        items: [{
          eventType: "item.completed",
          itemId: "tool:1",
          orderKey: 1,
          payload: {},
        }],
        status: "SUCCESS",
        loaded: true,
      },
      {
        items: [{
          eventType: "item.completed",
          itemId: "tool:2",
          orderKey: 2,
          payload: {},
        }],
        status: "RUNNING",
        loaded: true,
      }
    );

    expect(merged?.items.map((item) => item.itemId)).toEqual([
      "tool:1",
      "tool:2",
    ]);
    expect(merged?.status).toBe("SUCCESS");
  });
});

describe("runWithConcurrency", () => {
  it("回放请求并发不超过上限，且所有任务都会执行", async () => {
    let active = 0;
    let maxActive = 0;
    const done: number[] = [];
    const items = [1, 2, 3, 4, 5, 6, 7];

    await runWithConcurrency(items, 3, async (item) => {
      active += 1;
      maxActive = Math.max(maxActive, active);
      await new Promise((resolve) => setTimeout(resolve, 5));
      done.push(item);
      active -= 1;
    });

    expect(maxActive).toBeLessThanOrEqual(3);
    expect(done.sort((a, b) => a - b)).toEqual(items);
  });
});

describe("selectReplayRequestIds", () => {
  it("无回放、已加载、正在加载和已尝试的 run 都不发请求", () => {
    const ids = selectReplayRequestIds(
      [
        { requestId: "need-1", status: "SUCCESS", hasReplay: true },
        { requestId: "no-replay", status: "SUCCESS", hasReplay: false },
        { requestId: "loaded", status: "SUCCESS", hasReplay: true },
        { requestId: "loading", status: "SUCCESS", hasReplay: true },
        { requestId: "attempted", status: "SUCCESS", hasReplay: true },
        { requestId: "need-2", status: "SUCCESS", hasReplay: true },
      ],
      new Set(["attempted"]),
      new Set(["loading"]),
      (requestId) => requestId === "loaded"
    );

    expect(ids).toEqual(["need-1", "need-2"]);
  });
});

describe("shouldDeferLiveRunReplay", () => {
  it("本端 RUNNING run 不抢跑 replay，终态后才补", () => {
    expect(shouldDeferLiveRunReplay(true, "RUNNING")).toBe(true);
    expect(shouldDeferLiveRunReplay(true, "SUCCESS")).toBe(false);
    expect(shouldDeferLiveRunReplay(true, "")).toBe(false);
    expect(shouldDeferLiveRunReplay(false, "RUNNING")).toBe(false);
  });
});

describe("isRunPendingError", () => {
  it("只把 0005 识别为 pending", () => {
    const pending = new Error("运行记录尚未就绪") as Error & { code?: string };
    pending.code = "0005";

    expect(isRunPendingError(pending)).toBe(true);
    expect(isRunPendingError(new Error("其他失败"))).toBe(false);
  });
});

describe("planTerminalReplay", () => {
  it("同一次终态只补一次", () => {
    expect(planTerminalReplay("req-1:SUCCESS", "req-1:SUCCESS", false)).toBe("skip");
    expect(planTerminalReplay("", "req-1:SUCCESS", false)).toBe("force");
  });

  it("回放还在途时先延后，等这次加载结束再强制补", () => {
    expect(planTerminalReplay("", "req-1:SUCCESS", true)).toBe("defer");
  });

  it("换 run 或换终态不会沿用上一次的处理标记", () => {
    expect(planTerminalReplay("req-1:SUCCESS", "req-1:FAILED", false)).toBe("force");
    expect(planTerminalReplay("req-1:SUCCESS", "req-2:SUCCESS", false)).toBe("force");
  });
});
