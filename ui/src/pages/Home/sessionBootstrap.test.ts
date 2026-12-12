import { describe, expect, it, vi } from "vitest";
import type {
  ConversationHistoryPage,
  ConversationReplayFrame,
  ConversationRunReplay,
} from "@/services/agentConversation";
import { hydrateConversationFromSummaryPage } from "@/utils/conversationHistory";

import {
  applyInlineReplays,
  hydrateSessionForOpen,
  hydrateSessionWithRunningReplay,
  isRestorableSessionDetail,
  resolveInitialSession,
  resolveInitialSessionId,
  shouldHydrateSessionReplay,
} from "./sessionBootstrap";

function createReplayFrame(eventData: MESSAGE.EventData): ConversationReplayFrame {
  return {
    reqId: "req-running",
    status: "success",
    finished: false,
    resultMap: { eventData },
  };
}

function createRunningPage(): ConversationHistoryPage {
  return {
    sessionId: "session-running",
    title: "执行中的会话",
    status: "RUNNING",
    collaborationMode: "normal",
    runCount: 2,
    finishedRunCount: 1,
    failedRunCount: 0,
    runs: [
      {
        requestId: "req-completed",
        status: "SUCCESS",
        queryPreview: "已完成的问题",
        finalSummaryPreview: "已完成的结论",
        hasReplay: true,
      },
      {
        requestId: "req-running",
        status: "RUNNING",
        queryPreview: "正在执行的问题",
        hasReplay: true,
      },
    ],
  };
}

describe("hydrateSessionForOpen", () => {
  it("会话存在但首轮 run 还没落库时仍返回空壳会话", async () => {
    const loadReplay = vi.fn();
    const page = {
      ...createRunningPage(),
      runCount: 0,
      finishedRunCount: 0,
      runs: [],
    };

    const conversation = await hydrateSessionForOpen(page, loadReplay);

    expect(conversation.sessionId).toBe("session-running");
    expect(conversation.chatList).toEqual([]);
  });

  it("普通会话只返回摘要壳，不逐 run 拉回放", async () => {
    const loadReplay = vi.fn();

    const conversation = await hydrateSessionForOpen(
      createRunningPage(),
      loadReplay
    );

    expect(loadReplay).not.toHaveBeenCalled();
    expect(conversation.chatList.map((chat) => chat.requestId)).toEqual([
      "req-completed",
      "req-running",
    ]);
    expect(conversation.chatList.every((chat) => chat.tasks.length === 0)).toBe(
      true
    );
    expect(conversation.chatList.map((chat) => chat.metrics?.status)).toEqual([
      "SUCCESS",
      "RUNNING",
    ]);
  });

  it("集群会话仍按 run 补齐历史回放", async () => {
    const page = createRunningPage();
    page.collaborationMode = "cluster";
    const loadReplay = vi.fn(async (requestId: string) => ({
      requestId,
      status: "SUCCESS",
      replayFrames: [],
    }));

    await hydrateSessionForOpen(page, loadReplay);

    expect(loadReplay).toHaveBeenCalledTimes(2);
    expect(loadReplay).toHaveBeenCalledWith("req-completed");
    expect(loadReplay).toHaveBeenCalledWith("req-running");
  });
});

describe("isRestorableSessionDetail", () => {
  it("只要 sessionId 存在就允许恢复，0 个 run 不算空会话", () => {
    const emptyPage: ConversationHistoryPage = {
      ...createRunningPage(),
      runCount: 0,
      runs: [],
    };
    expect(isRestorableSessionDetail(emptyPage)).toBe(true);
    expect(isRestorableSessionDetail(null)).toBe(false);
    expect(
      isRestorableSessionDetail({ sessionId: "  " } as ConversationHistoryPage)
    ).toBe(false);
  });
});

describe("shouldHydrateSessionReplay", () => {
  it("只有集群会话需要回放", () => {
    expect(
      shouldHydrateSessionReplay({ collaborationMode: "cluster" })
    ).toBe(true);
    expect(shouldHydrateSessionReplay({ collaborationMode: "normal" })).toBe(
      false
    );
  });
});

function createPlanEvent(): MESSAGE.EventData {
  return {
    taskId: "task-running",
    taskOrder: 1,
    messageType: "plan",
    messageOrder: 1,
    messageId: "plan-running",
    title: "恢复的执行计划",
    stages: ["分析"],
    steps: ["读取资料"],
    stepStatus: ["in_progress"],
    notes: [""],
  } as unknown as MESSAGE.EventData;
}

function createToolCallEvent(): MESSAGE.EventData {
  return {
    taskId: "task-running",
    taskOrder: 1,
    messageType: "tool_call",
    messageOrder: 2,
    messageId: "tool-call-running",
    requestId: "req-running",
    finish: false,
    isFinal: false,
    status: "running",
    toolName: "read_file",
    toolCallId: "call-running",
    summary: "读取资料",
    input: { fileName: "brief.md" },
  } as unknown as MESSAGE.EventData;
}

function createReplay(
  status: string,
  replayFrames: ConversationReplayFrame[] = [],
  requestId = "req-running"
): ConversationRunReplay {
  return {
    requestId,
    sessionId: "session-running",
    status,
    queryText: "正在执行的问题",
    replayFrames,
  };
}

describe("sessionBootstrap", () => {
  const sessions = [
    {
      sessionId: "session-running",
      title: "执行中的会话",
      status: "RUNNING",
      latestQueryText: "正在执行的问题",
      runCount: 1,
      finishedRunCount: 0,
      failedRunCount: 0,
      startedAt: "2026-05-08T10:20:00",
      lastActiveAt: "2026-05-08T10:20:00",
    },
    {
      sessionId: "session-002",
      title: "第二个会话",
      status: "SUCCESS",
      latestQueryText: "继续完善方案",
      runCount: 2,
      finishedRunCount: 2,
      failedRunCount: 0,
      startedAt: "2026-05-08T10:00:00",
      lastActiveAt: "2026-05-08T10:10:00",
    },
    {
      sessionId: "session-001",
      title: "第一个会话",
      status: "SUCCESS",
      latestQueryText: "初始问题",
      runCount: 1,
      finishedRunCount: 1,
      failedRunCount: 0,
      startedAt: "2026-05-08T09:00:00",
      lastActiveAt: "2026-05-08T09:10:00",
    },
  ] as CHAT.ConversationSessionItem[];

  it("刷新后恢复本地记录的运行中会话", () => {
    expect(
      resolveInitialSessionId({
        recentSessions: sessions,
        storedSessionId: "session-running",
        restoreReason: "reload",
      })
    ).toBe("session-running");
  });

  it("刷新后恢复已完成的本地会话", () => {
    expect(
      resolveInitialSessionId({
        recentSessions: sessions,
        storedSessionId: "session-001",
        restoreReason: "reload",
      })
    ).toBe("session-001");
  });

  it("刷新后恢复等待输入的本地会话", () => {
    const waitingSession = {
      ...sessions[2],
      sessionId: "session-waiting",
      status: "WAITING_INPUT",
    } as CHAT.ConversationSessionItem;

    expect(
      resolveInitialSessionId({
        recentSessions: [waitingSession, ...sessions],
        storedSessionId: "session-waiting",
        restoreReason: "reload",
      })
    ).toBe("session-waiting");
  });

  it("冷启动不恢复旧会话", () => {
    expect(
      resolveInitialSessionId({
        recentSessions: sessions,
        storedSessionId: "session-001",
        restoreReason: "cold_start",
      })
    ).toBeNull();
  });

  it("当前 visitor 没有会话时返回空值", () => {
    expect(
      resolveInitialSessionId({
        recentSessions: [],
        storedSessionId: "session-001",
      })
    ).toBeNull();
  });

  it("列表首批未包含的运行中会话通过详情恢复并复用详情结果", async () => {
    const detail = createRunningPage();
    const loadSessionDetail = vi.fn(async () => detail);

    await expect(
      resolveInitialSession({
        recentSessions: sessions.slice(1),
        storedSessionId: "session-running",
        allowRemoteLookup: true,
        restoreReason: "reload",
        loadSessionDetail,
      })
    ).resolves.toEqual({
      sessionId: "session-running",
      detail,
    });
    expect(loadSessionDetail).toHaveBeenCalledOnce();
    expect(loadSessionDetail).toHaveBeenCalledWith("session-running");
  });

  it("刷新未持久化的空会话时不请求不存在的详情", async () => {
    const loadSessionDetail = vi.fn(async () => createRunningPage());

    await expect(
      resolveInitialSession({
        recentSessions: sessions,
        storedSessionId: "session-empty-draft",
        allowRemoteLookup: false,
        restoreReason: "reload",
        loadSessionDetail,
      })
    ).resolves.toEqual({
      sessionId: null,
      detail: null,
    });
    expect(loadSessionDetail).not.toHaveBeenCalled();
  });

  it("列表首批外的已完成会话刷新后也恢复", async () => {
    const detail = {
      ...createRunningPage(),
      status: "SUCCESS",
    };
    const loadSessionDetail = vi.fn(async () => detail);

    await expect(
      resolveInitialSession({
        recentSessions: sessions.slice(1),
        storedSessionId: "session-running",
        allowRemoteLookup: true,
        restoreReason: "reload",
        loadSessionDetail,
      })
    ).resolves.toEqual({
      sessionId: "session-running",
      detail,
    });
    expect(loadSessionDetail).toHaveBeenCalledOnce();
  });

  it("远端会话不存在时不恢复", async () => {
    const loadSessionDetail = vi.fn(async () => null);

    await expect(
      resolveInitialSession({
        recentSessions: sessions.slice(1),
        storedSessionId: "session-deleted",
        allowRemoteLookup: true,
        restoreReason: "reload",
        loadSessionDetail,
      })
    ).resolves.toEqual({
      sessionId: null,
      detail: null,
    });
  });

  it("冷启动即使详情接口有数据也不恢复", async () => {
    const loadSessionDetail = vi.fn(async () => createRunningPage());

    await expect(
      resolveInitialSession({
        recentSessions: sessions,
        storedSessionId: "session-running",
        allowRemoteLookup: true,
        restoreReason: "cold_start",
        loadSessionDetail,
      })
    ).resolves.toEqual({
      sessionId: null,
      detail: null,
    });
    expect(loadSessionDetail).not.toHaveBeenCalled();
  });

  it("RUNNING run 也补账本回放，实时内容后续叠加", async () => {
    const completedReplay = createReplay("SUCCESS", [
      createReplayFrame(createPlanEvent()),
      createReplayFrame(createToolCallEvent()),
    ], "req-completed");
    completedReplay.finalSummaryText = "已完成的结论";
    const runningReplay = createReplay("RUNNING", [
      createReplayFrame(createPlanEvent()),
      createReplayFrame(createToolCallEvent()),
    ], "req-running");
    const loadReplay = vi.fn(async (requestId: string) =>
      requestId === "req-completed" ? completedReplay : runningReplay
    );

    const conversation = await hydrateSessionWithRunningReplay(
      createRunningPage(),
      loadReplay
    );

    expect(loadReplay).toHaveBeenCalledWith("req-completed");
    expect(loadReplay).toHaveBeenCalledWith("req-running");
    expect(conversation.chatList.map((chat) => chat.requestId)).toEqual([
      "req-completed",
      "req-running",
    ]);
    // 摘要壳只保留控制事实，正文与轨迹由 canonical 行投影补齐。
    expect(conversation.chatList[0].conclusion).toBeUndefined();
    expect(conversation.chatList[0].tasks).toEqual([]);
    expect(conversation.chatList[1].loading).toBe(true);
    expect(conversation.chatList[1].metrics?.status).toBe("RUNNING");
    expect(conversation.chatList[1].replayAvailable).toBe(true);
    expect(conversation.chatList[1].multiAgent.tasks).toEqual([]);
    expect(conversation.chatList[1].conclusion).toBeUndefined();
  });

  it("已完成 run 的回放返回终态时不再保留 loading", async () => {
    const page = createRunningPage();
    page.runCount = 1;
    page.runs = [{
      ...page.runs[1],
      status: "SUCCESS",
      finalSummaryPreview: ""
    }];
    const conversation = await hydrateSessionWithRunningReplay(
      page,
      async () => ({
        ...createReplay("SUCCESS"),
        finalSummaryText: "已完成",
      })
    );

    expect(conversation.chatList[0].loading).toBe(false);
    expect(conversation.chatList[0].metrics?.status).toBe("SUCCESS");
    // 终态正文由 canonical 行投影恢复，控制壳不再合成 conclusion。
    expect(conversation.chatList[0].conclusion).toBeUndefined();
  });

  it("replay 请求失败时保留 shell 并报告 requestId", async () => {
    const error = new Error("replay unavailable");
    const onReplayError = vi.fn();
    const conversation = await hydrateSessionWithRunningReplay(
      createRunningPage(),
      async () => {
        throw error;
      },
      onReplayError
    );

    // 现在 RUNNING run 也会补回放，失败同样会被报告。
    expect(onReplayError).toHaveBeenCalledWith("req-completed", error);
    expect(onReplayError).toHaveBeenCalledWith("req-running", error);
    expect(conversation.chatList[0].replayLoaded).toBe(false);
    expect(conversation.chatList[1].loading).toBe(true);
    expect(conversation.chatList[1].metrics?.status).toBe("RUNNING");
    expect(conversation.chatList[1].replayLoaded).toBe(false);
  });

  it("没有 RUNNING run 时补最后一个 turn：提问 run 与续跑 run 一起补齐", async () => {
    const page = createRunningPage();
    page.runCount = 3;
    page.runs = [
      {
        requestId: "req-old",
        status: "SUCCESS",
        queryPreview: "更早的问题",
        hasReplay: true,
      },
      {
        requestId: "req-ask",
        status: "WAITING_INPUT",
        queryPreview: "写文件再提问",
        hasReplay: true,
      },
      {
        requestId: "resume_1",
        status: "SUCCESS",
        queryPreview: "",
        hasReplay: true,
      },
    ];
    const requested: string[] = [];

    const conversation = await hydrateSessionWithRunningReplay(
      page,
      async (requestId) => {
        requested.push(requestId);
        return createReplay("SUCCESS", [], requestId);
      }
    );

    // 合并后的 Dialogue 只认最后一个 run 的 requestId，所以 turn 内两个 run 都要补 ——
    // 漏掉 req-ask 就会让 AskUserQuestion 之前那个 run 的工具卡整段消失。
    expect(requested).toEqual(["req-old", "req-ask", "resume_1"]);
    expect(conversation.chatList.map((chat) => chat.replayAvailable)).toEqual([
      true,
      true,
      true,
    ]);
  });

  it("没有本地快照但也补更早 turn 的可回放 run", async () => {
    const page: ConversationHistoryPage = {
      sessionId: "session-sub-child",
      title: "子会话",
      status: "SUCCESS",
      collaborationMode: "normal",
      runCount: 3,
      finishedRunCount: 3,
      failedRunCount: 0,
      runs: [
        { requestId: "sub-r1", status: "SUCCESS", queryPreview: "第一轮", hasReplay: true },
        { requestId: "sub-r2", status: "SUCCESS", queryPreview: "第二轮", hasReplay: true },
        { requestId: "sub-r3", status: "SUCCESS", queryPreview: "第三轮", hasReplay: true },
      ],
    };
    const requested: string[] = [];
    const conversation = await hydrateSessionWithRunningReplay(
      page,
      async (requestId) => {
        requested.push(requestId);
        return createReplay("SUCCESS", [], requestId);
      }
    );

    expect(requested).toEqual(["sub-r1", "sub-r2", "sub-r3"]);
    expect(conversation.chatList.map((chat) => chat.replayAvailable)).toEqual([
      true,
      true,
      true,
    ]);
  });

  it("续跑 RUNNING 时补齐 HITL 前提问 run 的过程", async () => {
    const page = createRunningPage();
    page.runCount = 2;
    page.runs = [
      {
        requestId: "req-before-hitl",
        status: "WAITING_INPUT",
        queryPreview: "先执行再提问",
        hasReplay: true,
      },
      {
        requestId: "resume_live",
        status: "RUNNING",
        queryPreview: "",
        hasReplay: true,
      },
    ];
    const requested: string[] = [];

    const conversation = await hydrateSessionWithRunningReplay(
      page,
      async (requestId) => {
        requested.push(requestId);
        return createReplay(
          requestId === "resume_live" ? "RUNNING" : "WAITING_INPUT",
          [
            createReplayFrame(createPlanEvent()),
            createReplayFrame(createToolCallEvent()),
          ],
          requestId
        );
      }
    );

    expect(requested).toEqual(["req-before-hitl", "resume_live"]);
    expect(conversation.chatList.map((chat) => chat.requestId)).toEqual([
      "req-before-hitl",
      "resume_live",
    ]);
    expect(conversation.chatList[0].replayAvailable).toBe(true);
    expect(conversation.chatList[0].multiAgent.tasks).toEqual([]);
    expect(conversation.chatList[1].loading).toBe(true);
    expect(conversation.chatList[1].replayAvailable).toBe(true);
    expect(conversation.chatList[1].multiAgent.tasks).toEqual([]);
  });
});

describe("applyInlineReplays", () => {
  function createTwoRunPage(): ConversationHistoryPage {
    return {
      sessionId: "session-inline",
      title: "内联回放会话",
      status: "SUCCESS",
      collaborationMode: "normal",
      runCount: 2,
      finishedRunCount: 2,
      failedRunCount: 0,
      runs: [
        {
          requestId: "req-first",
          status: "SUCCESS",
          queryPreview: "第一个问题",
          finalSummaryText: "第一个结论",
          hasReplay: true,
        },
        {
          requestId: "req-second",
          status: "SUCCESS",
          queryPreview: "第二个问题",
          finalSummaryText: "第二个结论",
          hasReplay: true,
        },
      ],
    };
  }

  it("把内联回放合并成已加载的 chat", async () => {
    const conversation = hydrateConversationFromSummaryPage(createTwoRunPage());
    const replays = {
      "req-second": createReplay("SUCCESS", [], "req-second"),
    };

    const merged = applyInlineReplays(conversation, replays);

    expect(merged.chatList.map((chat) => chat.requestId)).toEqual([
      "req-first",
      "req-second",
    ]);
    // 回放只更新控制壳；可见轨迹统一由 canonical 行投影提供。
    expect(merged.chatList.map((chat) => chat.replayAvailable)).toEqual([
      true,
      true,
    ]);
    expect(merged.chatList.map((chat) => chat.replayLoaded)).toEqual([
      false,
      false,
    ]);
  });

  it("回放为空时原样返回，不发散成新对象", () => {
    const conversation = hydrateConversationFromSummaryPage(createTwoRunPage());

    expect(applyInlineReplays(conversation, null)).toBe(conversation);
    expect(applyInlineReplays(conversation, {})).toBe(conversation);
  });
});
