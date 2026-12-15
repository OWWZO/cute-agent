import { describe, expect, it } from "vitest";

import {
  hydrateConversationFromSummaryPage,
  hydrateRunSummary,
} from "./conversationHistory";

const page = {
  sessionId: "session-1",
  title: "控制壳",
  status: "",
  collaborationMode: "normal",
  mainAgentKey: "general-purpose",
  runCount: 2,
  finishedRunCount: 1,
  failedRunCount: 0,
  runs: [],
} as unknown as Parameters<typeof hydrateRunSummary>[0];

describe("conversationHistory control shell", () => {
  it("只还原控制状态，不重建展示任务或结论", () => {
    const chat = hydrateRunSummary(page, {
      requestId: "req-1",
      status: "RUNNING",
      runKind: "background_wake",
      queryPreview: "继续执行",
      startedAt: "2026-12-09T10:00:00Z",
      durationMs: 1200,
      contextUsage: { max: 200000, promptTokens: 1234 },
      hasReplay: false,
    });

    expect(chat.requestId).toBe("req-1");
    expect(chat.query).toBe("继续执行");
    expect(chat.loading).toBe(true);
    expect(chat.backgroundWake).toBe(true);
    expect(chat.metrics?.status).toBe("RUNNING");
    expect(chat.contextUsage).toEqual({ max: 200000, promptTokens: 1234 });
    expect(chat.runDurationMs).toBe(1200);
    expect(chat.tasks).toEqual([]);
    expect(chat.conclusion).toBeUndefined();
    expect(chat.multiAgent?.tasks).toEqual([]);
    expect(chat.timeline).toEqual([]);
  });

  it("终态 run 直接收口 loading / forceStop", () => {
    const stopped = hydrateRunSummary(page, {
      requestId: "req-2",
      status: "STOPPED",
      queryPreview: "停止",
      hasReplay: false,
    });

    expect(stopped.loading).toBe(false);
    expect(stopped.forceStop).toBe(true);
    expect(stopped.metrics?.status).toBe("STOPPED");
  });

  it("typed turnOrigin 优先于旧 runKind 兜底", () => {
    const userTurn = hydrateRunSummary(page, {
      requestId: "req-typed-user",
      status: "SUCCESS",
      runKind: "background_wake",
      turnOrigin: "userInput",
      queryPreview: "用户消息",
      hasReplay: false,
    });
    const backgroundTurn = hydrateRunSummary(page, {
      requestId: "req-typed-background",
      status: "SUCCESS",
      runKind: "user",
      turnOrigin: "backgroundResult",
      originMeta: {
        backgroundSource: "subagent",
        workId: "task-1",
        title: "调研模块 A 完成",
      },
      hasReplay: false,
    });

    expect(userTurn.backgroundWake).toBeUndefined();
    expect(userTurn.runKind).toBe("user");
    expect(backgroundTurn.backgroundWake).toBe(true);
    expect(backgroundTurn.runKind).toBe("background_wake");
  });

  it("summary 页只生成控制壳列表", () => {
    const history = hydrateConversationFromSummaryPage({
      ...page,
      runs: [
        { requestId: "req-1", status: "SUCCESS", queryPreview: "第一轮" },
        { requestId: "req-2", status: "FAILED", queryPreview: "第二轮" },
      ],
    } as unknown as Parameters<typeof hydrateConversationFromSummaryPage>[0]);

    expect(history.chatList.map((chat) => chat.requestId)).toEqual([
      "req-1",
      "req-2",
    ]);
    expect(history.chatList.every((chat) => (chat.tasks || []).length === 0)).toBe(
      true
    );
  });
});
