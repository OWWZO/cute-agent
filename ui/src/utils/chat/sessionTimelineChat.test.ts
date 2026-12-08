import { describe, expect, it } from "vitest";
import type {
  ConversationHistoryPage,
  ConversationRunSummary,
} from "@/services/agentConversation";
import type { SessionRunTimelineSource } from "@/hooks/useSessionTimeline";
import type { AgentTimelineItem } from "@/types/timeline";
import { TimelineStore } from "@/utils/timeline/timelineStore";
import { groupChatsIntoTurns, mergeTurnChats } from "@/lib/turnGroups";
import {
  buildSessionTimelineChat,
  buildSessionTimelineRounds,
  projectChatWithTimelineSource,
} from "./sessionTimelineChat";
import { resolveTaskToolCallId } from "./toolCalls";

function eventData(
  resultMap: Record<string, unknown>,
  overrides: Partial<MESSAGE.EventData> = {}
): MESSAGE.EventData {
  return {
    messageOrder: 1,
    messageType: "task",
    messageId: "m1",
    taskId: "t1",
    taskOrder: 1,
    resultMap: resultMap as unknown as MESSAGE.Task,
    ...overrides,
  } as unknown as MESSAGE.EventData;
}

function item(
  itemId: string,
  data: MESSAGE.EventData,
  overrides: Partial<AgentTimelineItem> = {}
): AgentTimelineItem {
  return {
    eventType: "item.completed",
    itemId,
    kind: "ASSISTANT_MESSAGE",
    phase: "INTERMEDIATE",
    itemStatus: "COMPLETED",
    transient: false,
    payload: { eventData: data },
    ...overrides,
  };
}

function run(requestId = "r1", status = "SUCCESS"): ConversationRunSummary {
  return {
    requestId,
    status,
    queryPreview: "问题",
    hasReplay: true,
  };
}

function source(
  items: AgentTimelineItem[],
  status = "SUCCESS"
): SessionRunTimelineSource {
  return { items, status, loaded: true };
}

function internalStream(): MESSAGE.EventData {
  return eventData({
    messageType: "agent_stream",
    result: "WebFetch 内部提取结果",
    taskSummary: "WebFetch 内部提取结果",
    semanticRole: "TOOL_INTERNAL_LLM",
    visibility: "INTERNAL",
    producerToolCallId: "fetch-call-1",
    conclusionEligible: false,
  });
}

function explicitFinal(result: string): MESSAGE.EventData {
  return eventData({
    messageType: "result",
    result,
    taskSummary: result,
    semanticRole: "ASSISTANT_FINAL",
    visibility: "USER_VISIBLE",
    conclusionEligible: true,
  });
}

function internalResult(): MESSAGE.EventData {
  return eventData({
    messageType: "result",
    result: "WebFetch 内部提取结果",
    taskSummary: "WebFetch 内部提取结果",
    semanticRole: "TOOL_INTERNAL_LLM",
    visibility: "INTERNAL",
    producerToolCallId: "fetch-call-1",
    conclusionEligible: false,
  });
}

function history(runs: ConversationRunSummary[]): ConversationHistoryPage {
  return {
    sessionId: "sub-1",
    title: "",
    status: "",
    collaborationMode: "normal",
    runCount: runs.length,
    finishedRunCount: 0,
    failedRunCount: 0,
    runs,
  };
}

function findTask(chat: CHAT.ChatItem, toolCallId: string): CHAT.Task | undefined {
  const visit = (task: CHAT.Task | undefined): CHAT.Task | undefined => {
    if (!task) {
      return undefined;
    }
    if (resolveTaskToolCallId(task) === toolCallId) {
      return task;
    }
    for (const child of task.children || []) {
      const hit = visit(child);
      if (hit) {
        return hit;
      }
    }
    return undefined;
  };
  for (const group of chat.tasks || []) {
    for (const container of group || []) {
      const hit = visit(container as CHAT.Task);
      if (hit) {
        return hit;
      }
    }
  }
  return undefined;
}

/** 收集 chat 里所有 assistant_stream 行的正文（含嵌套子项）。 */
function assistantStreamTexts(chat: CHAT.ChatItem): string[] {
  const texts: string[] = [];
  const visit = (task: CHAT.Task | undefined) => {
    if (!task) {
      return;
    }
    if (task.messageType === "agent_stream") {
      texts.push(String(task.result || ""));
    }
    for (const child of task.children || []) {
      visit(child);
    }
  };
  for (const group of chat.tasks || []) {
    for (const container of group || []) {
      visit(container as CHAT.Task);
    }
  }
  return texts;
}

describe("sessionTimelineChat", () => {
  it("后台唤醒 run 在历史和 pending 投影里都保持独立 wake 轮", () => {
    const historyRuns = [
      { ...run("req-1", "SUCCESS"), runKind: "user" as const },
      {
        ...run("wake-1", "RUNNING"),
        queryPreview: "后台任务已完成，正在继续处理",
        runKind: "background_wake" as const,
      },
    ];
    const rounds = buildSessionTimelineRounds({ sessionId: "session-1", history: history(historyRuns) });

    expect(rounds).toHaveLength(2);
    expect(rounds[0].backgroundWake).toBeUndefined();
    expect(rounds[0].conclusion).toBeUndefined();
    expect(rounds[1].backgroundWake).toBe(true);
    expect(rounds[1].query).toBe("后台任务已完成，正在继续处理");

    const pendingRounds = buildSessionTimelineRounds({
      sessionId: "session-1",
      history: history([historyRuns[0]]),
      pendingRun: {
        requestId: "wake-1",
        query: "后台任务已完成，正在继续处理",
        backgroundWake: true,
      },
    });

    expect(pendingRounds).toHaveLength(2);
    expect(pendingRounds[1].backgroundWake).toBe(true);
    expect(pendingRounds[1].requestId).toBe("wake-1");
  });

  it.each(["main-1", "sub-1"])(
    "WebFetch 内部模型输出不在 %s 预览里成为最终回复",
    (sessionId) => {
      const chat = buildSessionTimelineChat({
        sessionId,
        run: run("r1", "RUNNING"),
        source: source([
          item("llm:1", internalStream(), {
            kind: "ASSISTANT_MESSAGE",
            phase: "INTERMEDIATE",
          }),
        ], "RUNNING"),
      });

      expect(chat.conclusion).toBeUndefined();
    }
  );

  it("explicit final 会成为最终回复", () => {
    const chat = buildSessionTimelineChat({
      sessionId: "main-1",
      run: run("r1", "SUCCESS"),
      source: source([
        item("run:r1:final", explicitFinal("正式最终答复"), {
          kind: "ASSISTANT_MESSAGE",
          phase: "FINAL",
          eventType: "run.completed",
        }),
      ], "SUCCESS"),
    });

    expect(chat.conclusion?.result).toBe("正式最终答复");
  });

  it("WebFetch 内部事件即使伪装成 result 也不进入结论", () => {
    const chat = buildSessionTimelineChat({
      sessionId: "main-1",
      run: run("r1", "SUCCESS"),
      source: source([
        item("llm:1", internalResult(), {
          kind: "ASSISTANT_MESSAGE",
          phase: "FINAL",
          eventType: "run.completed",
        }),
      ], "SUCCESS"),
    });

    expect(chat.conclusion).toBeUndefined();
  });

  it("普通 agent_stream 仍能恢复已停止运行的正文", () => {
    const stream = eventData({
      messageType: "agent_stream",
      result: "停止前已经生成的内容",
      taskSummary: "停止前已经生成的内容",
      moreRounds: false,
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "STOPPED"),
      source: source([
        item("llm:1", stream, {
          kind: "ASSISTANT_MESSAGE",
          phase: "INTERMEDIATE",
        }),
      ], "STOPPED"),
    });

    expect(chat.conclusion?.result).toBe("停止前已经生成的内容");
  });

  it("only run-final owns the conclusion", () => {
    const internal = eventData({
      messageType: "result",
      result: "WebFetch 内部提取结果",
      isFinal: true,
    });
    const final = eventData({
      messageType: "result",
      result: "子 Agent 最终答复",
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "RUNNING"),
      source: source([
        item("llm:15636", internal),
        item("run:r1:final", final, { phase: "FINAL", eventType: "run.completed" }),
      ], "RUNNING"),
    });

    expect(chat.conclusion?.result).toBe("子 Agent 最终答复");
  });

  it("canonical process item does not become an early conclusion while running", () => {
    const ask = eventData({
      messageType: "result",
      result: "WebFetch 内部提取结果",
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "RUNNING"),
      source: source([item("llm:15636", ask)], "RUNNING"),
    });

    expect(chat.conclusion).toBeUndefined();
    expect(chat.loading).toBe(true);
  });

  it("legacy replay result cannot become an early conclusion while running", () => {
    const ask = eventData({
      messageType: "result",
      result: "WebFetch 内部提取结果",
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "RUNNING"),
      source: {
        items: [],
        replayFrames: [{
          reqId: "r1",
          status: "running",
          finished: false,
          resultMap: { eventData: ask },
        }],
        status: "RUNNING",
        loaded: true,
      },
    });

    expect(chat.conclusion).toBeUndefined();
    expect(chat.loading).toBe(true);
  });

  it("canonical task_summary cannot become a fallback conclusion", () => {
    const summary = eventData({
      messageType: "task_summary",
      taskSummary: "过程摘要",
      result: "过程摘要",
      isFinal: false,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "SUCCESS"),
      source: source([item("summary:1", summary, {
        phase: "SUMMARY",
      })], "SUCCESS"),
    });

    expect(chat.conclusion).toBeUndefined();
  });

  it("isolated session detaches an external parent Agent tag but keeps its tools", () => {
    const tool = eventData({
      messageType: "tool_result",
      toolName: "workspace_write",
      toolCallId: "call-1",
      parentToolUseId: "parent-agent-card",
      status: "success",
      result: "写入完成",
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub_1",
      run: run(),
      source: source([item("tool:call-1", tool, { kind: "TOOL_CALL" })]),
    });

    expect(findTask(chat, "call-1")).toBeDefined();
  });

  it("committed ARTIFACT without identity is not rendered as a File card", () => {
    const file = eventData({ messageType: "file", fileListOnly: false });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run(),
      source: source([item("artifact:orphan", file, {
        kind: "ARTIFACT",
        parentItemId: null,
      })]),
    });

    expect(JSON.stringify(chat.tasks)).not.toContain("\"file\"");
  });

  it("legacy summary is only a fallback when no canonical source is loaded", () => {
    const legacyRun = { ...run(), finalSummaryText: "账本终态摘要" };
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: legacyRun,
    });

    expect(chat.conclusion?.result).toBe("账本终态摘要");
  });

  it("uses the ledger run summary only when a terminal canonical source has no run-final", () => {
    const terminalRun = { ...run("r1", "RUNNING"), finalSummaryText: "账本终态摘要" };
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: terminalRun,
      source: source([], "SUCCESS"),
    });

    expect(chat.conclusion?.result).toBe("账本终态摘要");
  });

  it("空 result 行不能挡住账本摘要兜底", () => {
    const emptyResult = eventData({
      messageType: "result",
      result: "",
      taskSummary: "",
      isFinal: true,
      finish: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: {
        ...run("r1", "SUCCESS"),
        finalSummaryText: "账本终态摘要",
      },
      source: source([
        item("run:r1:final", emptyResult, {
          kind: "ASSISTANT_MESSAGE",
          phase: "FINAL",
          eventType: "run.completed",
        }),
      ], "SUCCESS"),
    });

    expect(chat.conclusion?.result).toBe("账本终态摘要");
  });

  it("restores the last assistant stream when a stopped run has no run-final", () => {
    const stream = eventData({
      messageType: "agent_stream",
      result: "已经写了一半的助手回复",
      taskSummary: "已经写了一半的助手回复",
      moreRounds: false,
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "STOPPED"),
      source: source([
        item("llm:1", stream, {
          kind: "ASSISTANT_MESSAGE",
          phase: "INTERMEDIATE",
        }),
      ], "STOPPED"),
    });

    expect(chat.conclusion?.result).toBe("已经写了一半的助手回复");
  });

  it("restores a completed assistant stream before the run status turns terminal", () => {
    const stream = eventData({
      messageType: "agent_stream",
      result: "已经显示给用户的助手回复",
      taskSummary: "已经显示给用户的助手回复",
      moreRounds: false,
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "RUNNING"),
      source: source([
        item("llm:1", stream, {
          kind: "ASSISTANT_MESSAGE",
          phase: "INTERMEDIATE",
        }),
      ], "RUNNING"),
    });

    expect(chat.conclusion?.result).toBe("已经显示给用户的助手回复");
  });

  it("does not promote an intermediate assistant stream to the conclusion", () => {
    const stream = eventData({
      messageType: "agent_stream",
      result: "接下来我会调用工具",
      taskSummary: "接下来我会调用工具",
      moreRounds: true,
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "STOPPED"),
      source: source([
        item("llm:1", stream, {
          kind: "ASSISTANT_MESSAGE",
          phase: "INTERMEDIATE",
        }),
      ], "STOPPED"),
    });

    expect(chat.conclusion).toBeUndefined();
  });

  it("canonical 过程行存在时，ledger 摘要不再复制出第二条助手回复", () => {
    const text = "我会先派发子 Agent";
    const stream = eventData({
      messageType: "agent_stream",
      result: text,
      taskSummary: text,
      moreRounds: true,
      isFinal: true,
    });
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: { ...run("r1", "SUCCESS"), finalSummaryText: text },
      source: source([
        item("llm:1", stream, {
          kind: "ASSISTANT_MESSAGE",
          phase: "INTERMEDIATE",
        }),
      ], "SUCCESS"),
    });

    const assistantTexts = assistantStreamTexts(chat);
    expect(assistantTexts.filter((value) => value === text)).toHaveLength(1);
    expect(chat.conclusion).toBeUndefined();
  });

  it("builds one chat per run and keeps pending runs at the tail once", () => {
    const rounds = buildSessionTimelineRounds({
      sessionId: "sub-1",
      history: history([run("r1")]),
      sources: {},
      pendingRun: { requestId: "r2", query: "刚发的" },
    });

    expect(rounds.map((chat) => chat.requestId)).toEqual(["r1", "r2"]);
    expect(rounds[1]?.query).toBe("刚发的");
    expect(rounds[1]?.loading).toBe(true);
  });

  it("renders a live child run before the history index catches up", () => {
    const tool = eventData({
      messageType: "tool_result",
      toolName: "workspace_read",
      toolCallId: "child-call-1",
      status: "success",
      result: "已读取",
    });
    const rounds = buildSessionTimelineRounds({
      sessionId: "sub-1",
      history: history([]),
      sources: {
        "child-req-live": source(
          [item("tool:child-call-1", tool, { kind: "TOOL_CALL" })],
          "RUNNING"
        ),
      },
    });

    expect(rounds.map((chat) => chat.requestId)).toEqual(["child-req-live"]);
    expect(rounds[0]?.loading).toBe(true);
    expect(findTask(rounds[0], "child-call-1")).toBeDefined();
  });

  it("can omit the synthetic fallback round for trace-confirmation UIs", () => {
    const rounds = buildSessionTimelineRounds({
      sessionId: "sub-1",
      history: history([]),
      sources: {},
      includeFallbackRun: false,
    });

    expect(rounds).toEqual([]);
  });

  it("uses canonical source status instead of stale history status", () => {
    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "RUNNING"),
      source: source([], "SUCCESS"),
    });

    expect(chat.loading).toBe(false);
    expect(chat.metrics?.status).toBe("SUCCESS");
  });

  it("reprojects a live control-flow chat without losing its session metadata", () => {
    const liveChat = {
      ...run("r1", "RUNNING"),
      sessionId: "main-1",
      query: "主 Agent 问题",
      contextUsage: { max: 1000, promptTokens: 120, sys: 20, tools: 30, history: 60 },
      tip: "运行中",
      tasks: [[{
        id: "stale",
        messageId: "stale",
        messageType: "tool_result",
        result: "old",
      }]] as unknown as CHAT.Task[][],
      multiAgent: { tasks: [] },
    } as unknown as CHAT.ChatItem;
    const final = eventData({
      messageType: "result",
      result: "主 Agent 最终答复",
      isFinal: true,
    });
    const projected = projectChatWithTimelineSource(
      liveChat,
      source([
        item("run:r1:final", final, { phase: "FINAL", eventType: "run.completed" }),
      ])
    );

    expect(projected.sessionId).toBe("main-1");
    expect(projected.contextUsage).toEqual({
      max: 1000,
      promptTokens: 120,
      sys: 20,
      tools: 30,
      history: 60,
    });
    expect(projected.conclusion?.result).toBe("主 Agent 最终答复");
    expect(JSON.stringify(projected.tasks)).not.toContain("\"stale\"");
  });

  it("keeps the live conclusion until the canonical run-final arrives", () => {
    const tool = eventData({
      messageType: "tool_result",
      toolName: "workspace_write",
      toolCallId: "call-1",
      status: "success",
      result: "画布已发布",
    });
    const liveChat = {
      ...run("r1", "SUCCESS"),
      sessionId: "main-1",
      query: "生成画布",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
      conclusion: {
        id: "live-final",
        messageId: "live-final",
        messageType: "result",
        result: "控制流已经拿到的终答",
        isFinal: true,
      },
    } as unknown as CHAT.ChatItem;

    const projected = projectChatWithTimelineSource(
      liveChat,
      source([
        item("tool:call-1", tool, {
          kind: "TOOL_CALL",
          itemStatus: "COMPLETED",
        }),
      ], "SUCCESS")
    );

    expect(projected.conclusion?.result).toBe("控制流已经拿到的终答");
  });

  it("子会话重投影不会把带父链的子事件丢掉", () => {
    const childTool = eventData({
      messageType: "tool_result",
      toolName: "workspace_write",
      toolCallId: "child-call-1",
      status: "success",
      result: "已写入 demo/hello.html",
      parentToolUseId: "parent-agent-call",
      childSessionId: "sub_1",
    });
    const childSource = source([
      item("tool:child-call-1", childTool, { kind: "TOOL_CALL" }),
    ]);
    const childChat = buildSessionTimelineChat({
      sessionId: "sub_1",
      run: run("child-run", "SUCCESS"),
      source: childSource,
    });

    expect(findTask(childChat, "child-call-1")).toBeTruthy();

    const projected = projectChatWithTimelineSource(childChat, childSource);

    expect(findTask(projected, "child-call-1")).toBeTruthy();
  });

  it("父回放工具结果里的 childSessionId 会进入 Agent 卡", () => {
    const agentTool = eventData({
      messageType: "tool_result",
      toolName: "Agent",
      toolCallId: "agent-call-1",
      status: "success",
      result: "子 Agent 已完成",
      subAgentId: "agent-1",
      subAgentType: "general-purpose",
      childSessionId: "sub_1",
      childRequestId: "sub:1",
    });
    const chat = buildSessionTimelineChat({
      sessionId: "session-1",
      run: run("r1", "SUCCESS"),
      source: source([
        item("tool:agent-call-1", agentTool, { kind: "TOOL_CALL" }),
      ]),
    });

    const card = findTask(chat, "agent-call-1");

    expect(card?.resultMap?.childSessionId).toBe("sub_1");
    expect(card?.resultMap?.childRequestId).toBe("sub:1");
  });

  it("projects a stopped run from its partial assistant stream", () => {
    const stream = eventData({
      messageType: "agent_stream",
      result: "停止前已经生成的内容",
      taskSummary: "停止前已经生成的内容",
      moreRounds: false,
      isFinal: true,
    });
    const projected = projectChatWithTimelineSource(
      {
        sessionId: "main-1",
        requestId: "r1",
        query: "同一个问题",
        files: [],
        forceStop: true,
        loading: false,
        tasks: [],
        timeline: [],
        multiAgent: { tasks: [] },
      } as CHAT.ChatItem,
      source([
        item("llm:1", stream, {
          kind: "ASSISTANT_MESSAGE",
          phase: "INTERMEDIATE",
        }),
      ], "STOPPED")
    );

    expect(projected.conclusion?.result).toBe("停止前已经生成的内容");
  });

  it("Deep Research 多阶段时间线仍逐卡展示章节总结，不继承最终报告", () => {
    const deepSearchEvent = (
      stage: Record<string, unknown>,
      orderKey: number
    ): MESSAGE.EventData => eventData({
      requestId: "r1",
      messageId: "msg-deep",
      messageType: "deep_search",
      messageTime: String(orderKey),
      resultMap: stage,
    }, {
      messageId: "msg-deep",
      taskId: "t1",
    });
    const deepSearchItem = (
      stage: Record<string, unknown>,
      orderKey: number
    ): AgentTimelineItem => item(
      "tool:call-deep",
      deepSearchEvent(stage, orderKey),
      {
        kind: "TOOL_CALL",
        orderKey,
        payload: {
          eventData: deepSearchEvent(stage, orderKey),
        },
      }
    );
    const store = new TimelineStore();
    store.upsertMany([
      deepSearchItem({
        messageType: "search",
        searchResult: {
          query: ["查询一", "查询二"],
          docs: [
            [{ link: "https://example.com/a", title: "来源一" }],
            [{ link: "https://example.com/b", title: "来源二" }],
          ],
        },
      }, 1),
    ]);
    store.upsertMany([
      deepSearchItem({
        messageType: "chapter_summary",
        chapterId: "C1",
        chapterTitle: "第一章",
        chapterOrder: 1,
        chapterSummary: "第一章总结",
        answer: "第一章总结",
        searchResult: {
          query: ["查询一"],
          docs: [[{ link: "https://example.com/a", title: "来源一" }]],
        },
      }, 2),
    ]);
    store.upsertMany([
      deepSearchItem({
        messageType: "chapter_summary",
        chapterId: "C2",
        chapterTitle: "第二章",
        chapterOrder: 2,
        chapterSummary: "第二章总结",
        answer: "第二章总结",
        searchResult: {
          query: ["查询二"],
          docs: [[{ link: "https://example.com/b", title: "来源二" }]],
        },
      }, 3),
    ]);
    store.upsertMany([
      deepSearchItem({
        messageType: "report",
        isFinal: true,
        answer: "最终报告",
      }, 4),
    ]);

    const chat = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run(),
      source: {
        items: store.values(),
        status: "SUCCESS",
        loaded: true,
      },
    });
    const historyStages = (
      store.values()[0]?.payload?.eventDataHistory || []
    ).map((event) => {
      const outer = event.resultMap as unknown as Record<string, unknown>;
      const nested = outer.resultMap as Record<string, unknown> | undefined;
      return nested?.messageType;
    });
    expect(historyStages).toEqual([
      "search",
      "chapter_summary",
      "chapter_summary",
      "report",
    ]);
    const cards = (chat.tasks || []).flatMap((group) =>
      (group || []).flatMap((container) =>
        (container.children || []).filter(
          (child) => child.messageType === "deep_search"
        )
      )
    );

    expect(cards.map((card) => card.resultMap?.messageType)).toEqual([
      "chapter_summary",
      "chapter_summary",
      "report",
    ]);
    expect(cards.map((card) => card.resultMap?.chapterSummary)).toEqual([
      "第一章总结",
      "第二章总结",
      undefined,
    ]);
    expect(cards.map((card) => card.resultMap?.answer)).toEqual([
      "第一章总结",
      "第二章总结",
      "最终报告",
    ]);
    expect(new Set(cards.map((card) => card.id)).size).toBe(cards.length);
  });

  it("main and child Agent share the same canonical task structure", () => {
    const tool = eventData({
      messageType: "tool_result",
      toolName: "workspace_write",
      toolCallId: "call-1",
      status: "success",
      result: "写入完成",
    });
    const final = eventData({
      messageType: "result",
      result: "最终答复",
      isFinal: true,
    });
    const items = [
      item("tool:call-1", tool, {
        kind: "TOOL_CALL",
        itemStatus: "COMPLETED",
      }),
      item("run:r1:final", final, {
        kind: "ASSISTANT_MESSAGE",
        phase: "FINAL",
        eventType: "run.completed",
      }),
    ];
    const child = buildSessionTimelineChat({
      sessionId: "sub-1",
      run: run("r1", "SUCCESS"),
      source: source(items, "SUCCESS"),
    });
    const main = projectChatWithTimelineSource({
      sessionId: "main-1",
      requestId: "r1",
      query: "同一个问题",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem, source(items, "SUCCESS"));

    expect(main.tasks).toEqual(child.tasks);
    expect(main.conclusion?.result).toBe(child.conclusion?.result);
  });

  it("子 Agent 回传的唤醒轮独立成 turn，且不覆盖上一轮终答", () => {
    const intermediate = eventData({
      messageType: "agent_stream",
      result: "我先派发子 Agent",
      taskSummary: "我先派发子 Agent",
      moreRounds: true,
      isFinal: true,
    });
    const firstFinal = eventData({
      messageType: "agent_stream",
      result: "第一轮终答",
      taskSummary: "第一轮终答",
      moreRounds: false,
      isFinal: true,
    });
    const wakeFinal = eventData({
      messageType: "result",
      result: "子 Agent 回传后的终答",
      taskSummary: "子 Agent 回传后的终答",
      isFinal: true,
      finish: true,
    });
    const rounds = buildSessionTimelineRounds({
      sessionId: "sub-1",
      history: history([
        run("req-1", "SUCCESS"),
        { ...run("wake-1", "SUCCESS"), runKind: "background_wake" },
      ]),
      sources: {
        "req-1": source([
          item("llm:1", intermediate, {
            kind: "ASSISTANT_MESSAGE",
            phase: "INTERMEDIATE",
          }),
          item("llm:2", firstFinal, {
            kind: "ASSISTANT_MESSAGE",
            phase: "INTERMEDIATE",
          }),
        ], "SUCCESS"),
        "wake-1": source([
          item("run:wake-1:final", wakeFinal, {
            kind: "ASSISTANT_MESSAGE",
            phase: "FINAL",
            eventType: "run.completed",
          }),
        ], "SUCCESS"),
      },
    });

    const turns = groupChatsIntoTurns(rounds).map(mergeTurnChats);
    expect(turns).toHaveLength(2);
    expect(turns[0].conclusion?.result).toBe("第一轮终答");
    expect(turns[1].conclusion?.result).toBe("子 Agent 回传后的终答");

    const firstRoundTexts = assistantStreamTexts(turns[0]);
    expect(firstRoundTexts.filter((text) => text === "我先派发子 Agent")).toHaveLength(1);
    // 终轮正文只留在结论区，不能再作为过程行出现一次。
    expect(firstRoundTexts.filter((text) => text === "第一轮终答")).toHaveLength(0);
  });
});
