import { describe, expect, it } from "vitest";

import {
  buildAction,
  buildConversationTaskData,
  buildTaskFromEventData,
  combineData,
  getStableTaskIdentity,
  handleTaskData,
  mergeToolCallStreamingTask,
  settleRootResultConclusion,
} from "./chat";
import {
  buildDeepSearchChapterWorkspaceModel,
  buildDeepSearchPreviewModel,
  shouldRenderDeepSearchWorkspace,
} from "./deepSearch";
import { resolveTaskToolArg } from "@/components/Dialogue/tools/toolTaskAdapter";
import { resolveTaskResultMap } from "./chat/toolCalls";
import { deriveAgentProcessModel } from "@/components/Dialogue/agentProcessModel";
import { getPrimaryTaskFile, getTaskFiles } from "./taskArtifacts";

type DeepSearchStage = "extend" | "search" | "report";

describe("流式工具参数", () => {
  it("优先展示尚未闭合的累计 argumentsText", () => {
    const task = {
      messageType: "tool_call",
      resultMap: {
        toolName: "workspace_grep",
        status: "streaming",
        argumentsText: '{"query":"spring',
      },
    } as CHAT.Task;

    expect(resolveTaskToolArg(task)).toBe('{"query":"spring');
  });

  it("tool_call_delta 多帧应合并为单卡且 argumentsRaw 递增，running 后仍保留 args", () => {
    const currentChat = {
      sessionId: "session-stream-args",
      requestId: "req-stream-args",
      query: "写一段代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    const frame = (opts: {
      messageId: string;
      toolCallId: string;
      streamToolKey: string;
      argumentsText: string;
      messageType?: string;
      status?: string;
      isFinal?: boolean;
      input?: Record<string, unknown>;
    }): MESSAGE.EventData => {
      const innerType = opts.messageType || "tool_call_delta";
      return {
        messageType: "task",
        messageId: opts.messageId,
        taskId: "task-stream-args",
        taskOrder: 1,
        messageOrder: 1,
        resultMap: {
          requestId: "req-stream-args",
          messageId: opts.messageId,
          messageType: innerType,
          messageTime: "1714041600999",
          finish: Boolean(opts.isFinal),
          isFinal: Boolean(opts.isFinal),
          resultMap: {
            messageType: innerType,
            isFinal: Boolean(opts.isFinal),
            status: opts.status || "streaming",
            toolName: "code_execute",
            toolCallId: opts.toolCallId,
            streamToolKey: opts.streamToolKey,
            argumentsText: opts.argumentsText,
            argumentsRaw: opts.argumentsText,
            summary: "正在生成 code_execute 参数…",
            ...(opts.input ? { input: opts.input } : {}),
          },
        },
      } as unknown as MESSAGE.EventData;
    };

    const streamKey = "stream-tool-abc";
    combineData(
      frame({
        messageId: streamKey,
        toolCallId: streamKey,
        streamToolKey: streamKey,
        argumentsText: '{"code":"print(1',
      }),
      currentChat
    );
    combineData(
      frame({
        messageId: streamKey,
        toolCallId: "call-real-1",
        streamToolKey: streamKey,
        argumentsText: '{"code":"print(123)"}',
      }),
      currentChat
    );
    combineData(
      frame({
        messageId: streamKey,
        toolCallId: "call-real-1",
        streamToolKey: streamKey,
        argumentsText: '{"code":"print(123)"}',
        messageType: "tool_call",
        status: "running",
        input: { code: "print(123)" },
      }),
      currentChat
    );

    expect(currentChat.multiAgent.tasks).toHaveLength(1);
    expect(currentChat.multiAgent.tasks[0]).toHaveLength(1);
    const card = currentChat.multiAgent.tasks[0][0];
    expect(card.messageType).toBe("tool_call");
    expect(card.messageId).toBe(streamKey);
    expect(card.resultMap?.status).toBe("running");
    expect(card.resultMap?.toolCallId).toBe("call-real-1");
    expect(card.resultMap?.argsStreaming).toBe(false);
    expect(card.resultMap?.argumentsRaw).toContain("print(123)");
    expect(resolveTaskToolArg(card as CHAT.Task)).toContain("print(123)");

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);
    expect(taskList).toHaveLength(1);
    expect(resolveTaskToolArg(taskList[0])).toContain("print(123)");
  });

  it("responses itemId 把重复分片合并为同一张 Search 卡", () => {
    const currentChat = {
      sessionId: "session-stream-item",
      requestId: "req-stream-item",
      query: "搜索",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    const frame = (messageId: string, args: string, callId?: string) =>
      ({
        messageType: "task",
        messageId,
        taskId: "task-stream-item",
        taskOrder: 1,
        messageOrder: 1,
        resultMap: {
          messageType: "tool_call_delta",
          status: "streaming",
          toolName: "Search",
          toolItemId: "fc_search_1",
          ...(callId ? { toolCallId: callId } : {}),
          streamToolKey: messageId,
          argumentsText: args,
          argumentsRaw: args,
          argsStreaming: true,
        },
      }) as unknown as MESSAGE.EventData;

    combineData(frame("stream-a", '{"query":"混元4flash'), currentChat);
    combineData(frame("stream-b", '{"query":"混元4flash 免费 截止 时间"}', "call-search-1"), currentChat);

    expect(currentChat.multiAgent.tasks).toHaveLength(1);
    expect(currentChat.multiAgent.tasks[0]).toHaveLength(1);
  });
});

describe("任务分组身份", () => {
  function emptyChat(): CHAT.ChatItem {
    return {
      sessionId: "session-identity",
      requestId: "req-identity",
      query: "并行执行",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;
  }

  function agentEvent(options: {
    messageType: "tool_call" | "tool_result";
    taskId: string;
    messageId: string;
    toolCallId: string;
    status: string;
    description: string;
  }): MESSAGE.EventData {
    return {
      messageType: "task",
      messageId: options.messageId,
      taskId: options.taskId,
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        messageType: options.messageType,
        requestId: "req-identity",
        messageId: options.messageId,
        resultMap: {
          messageType: options.messageType,
          requestId: "req-identity",
          messageId: options.messageId,
          toolName: "Agent",
          toolCallId: options.toolCallId,
          status: options.status,
          isFinal: options.messageType === "tool_result",
          input: {
            description: options.description,
            prompt: options.description,
            subagent_type: "general-purpose",
          },
        },
      },
    } as unknown as MESSAGE.EventData;
  }

  it("同一 toolCallId 跨随机 taskId 仍合并为一张卡", () => {
    const chat = emptyChat();
    combineData(
      agentEvent({
        messageType: "tool_call",
        taskId: "task-live",
        messageId: "stream-live",
        toolCallId: "call-shared",
        status: "running",
        description: "等待并回复B",
      }),
      chat
    );
    combineData(
      agentEvent({
        messageType: "tool_result",
        taskId: "task-replay",
        messageId: "call-shared-result",
        toolCallId: "call-shared",
        status: "stopped",
        description: "等待并回复B",
      }),
      chat
    );

    expect(chat.multiAgent.tasks).toHaveLength(1);
    expect(chat.multiAgent.tasks[0]).toHaveLength(1);
    expect(chat.multiAgent.tasks[0][0].resultMap?.status).toBe("stopped");
    expect(chat.multiAgent.tasks[0][0].resultMap?.input?.description).toBe(
      "等待并回复B"
    );
  });

  it("并行 Agent 的真实 toolCallId 不同时仍保留两组", () => {
    const chat = emptyChat();
    combineData(
      agentEvent({
        messageType: "tool_call",
        taskId: "task-a",
        messageId: "stream-a",
        toolCallId: "call-a",
        status: "running",
        description: "等待并回复A",
      }),
      chat
    );
    combineData(
      agentEvent({
        messageType: "tool_call",
        taskId: "task-b",
        messageId: "stream-b",
        toolCallId: "call-b",
        status: "running",
        description: "等待并回复B",
      }),
      chat
    );

    expect(chat.multiAgent.tasks).toHaveLength(2);
    expect(
      chat.multiAgent.tasks.map((group) => group[0].resultMap?.toolCallId)
    ).toEqual(["call-a", "call-b"]);
  });
});

describe("Plan mode 进入事件", () => {
  it("不进入实时任务或历史时间线投影", () => {
    const event = {
      messageType: "task",
      messageId: "mode-entry",
      taskId: "task-mode-entry",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        messageType: "plan_mode_entered",
        messageId: "mode-entry",
        messageTime: "1714041600999",
        finish: true,
        isFinal: true,
      },
    } as unknown as MESSAGE.EventData;
    const currentChat = {
      sessionId: "session-mode-entry",
      requestId: "req-mode-entry",
      query: "规划任务",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(event, currentChat);
    expect(currentChat.multiAgent.tasks).toEqual([]);

    const historicalChat = {
      ...currentChat,
      multiAgent: { tasks: [[event.resultMap as unknown as MESSAGE.Task]] },
    } as CHAT.ChatItem;
    const rendered = handleTaskData(
      historicalChat,
      false,
      historicalChat.multiAgent
    );

    expect(rendered.taskList).toEqual([]);
    expect(
      rendered.currentChat.tasks.flatMap((group) =>
        (group || []).flatMap((container) => container.children || [])
      )
    ).toEqual([]);
  });
});

describe("普通流式任务身份", () => {
  it("messageTime 变化不会改变 llm_reasoning 卡片的 render id", () => {
    const makeChat = (messageTime: string) => {
      const chat = {
        sessionId: "session-reasoning",
        requestId: "req-reasoning",
        query: "分析问题",
        files: [],
        forceStop: false,
        loading: true,
        tasks: [],
        timeline: [],
        multiAgent: { tasks: [] },
      } as CHAT.ChatItem;
      chat.multiAgent.tasks = [[
        {
          taskId: "task-reasoning",
          messageId: "reasoning-message",
          messageType: "llm_reasoning",
          messageTime,
          resultMap: {
            messageType: "llm_reasoning",
            messageId: "reasoning-message",
            messageTime,
            reasoningContent: "正在分析问题",
          },
        } as unknown as MESSAGE.Task,
      ]];
      return chat;
    };

    const firstChat = makeChat("1714041600000");
    const firstRendered = handleTaskData(
      firstChat,
      false,
      firstChat.multiAgent,
    );
    const secondChat = makeChat("1714041600123");
    const secondRendered = handleTaskData(
      secondChat,
      false,
      secondChat.multiAgent,
    );
    const firstCard = firstRendered.currentChat.tasks[0]?.[0]?.children?.[0];
    const secondCard = secondRendered.currentChat.tasks[0]?.[0]?.children?.[0];

    expect(firstCard?.id).toBeTruthy();
    expect(secondCard?.id).toBe(firstCard?.id);
  });
});

function createDoc(link: string, title: string, content: string): MESSAGE.Doc {
  return {
    link,
    doc_type: "web",
    title,
    content,
  };
}

function createDeepSearchTask(
  stage: DeepSearchStage,
  options?: {
    snapshotMode?: boolean;
  }
): MESSAGE.Task {
  const snapshotMode = options?.snapshotMode ?? false;
  const docs =
    stage === "search"
      ? [[createDoc("https://example.com/a", "结果A", "内容A")], [createDoc("https://example.com/b", "结果B", "内容B")]]
      : [[], []];

  return {
    messageTime: "1714041600000",
    taskId: "task-1",
    messageType: "deep_search",
    requestId: "req-1",
    messageId: "msg-1",
    finish: stage === "report",
    isFinal: snapshotMode || stage === "report",
    id: "msg-1",
    resultMap: {
      messageType: stage,
      requestId: "req-1",
      isFinal: snapshotMode || stage === "report",
      searchFinish: stage === "search",
      query: stage === "report" ? "深度搜索原始问题" : undefined,
      answer: stage === "report" ? "总结内容" : "",
      searchResult: {
        query: ["子问题一", "子问题二"],
        docs,
      },
      fileInfo: [],
    },
  } as MESSAGE.Task;
}

function createChatItem(task: MESSAGE.Task): CHAT.ChatItem {
  return {
    sessionId: "session-1",
    requestId: "req-1",
    query: "原始问题",
    files: [],
    forceStop: false,
    loading: false,
    tasks: [],
    timeline: [],
    multiAgent: { tasks: [[task]] },
  } as CHAT.ChatItem;
}

function createDeepSearchEvent(stage: DeepSearchStage): MESSAGE.EventData {
  const docs =
    stage === "search"
      ? [[createDoc("https://example.com/a", "结果A", "内容A")], [createDoc("https://example.com/b", "结果B", "内容B")]]
      : [[], []];

  return {
    messageType: "task",
    messageId: "msg-1",
    taskId: "task-1",
    taskOrder: 1,
    messageOrder: 1,
    resultMap: {
      requestId: "req-1",
      messageId: "msg-1",
      messageType: "deep_search",
      messageTime: "1714041600000",
      finish: stage === "report",
      isFinal: stage === "report",
      resultMap: {
        messageType: stage,
        requestId: "req-1",
        isFinal: stage === "report",
        searchFinish: stage === "search",
        query: stage === "report" ? "深度搜索原始问题" : undefined,
        answer: stage === "report" ? "总结内容" : "",
        searchResult: {
          query: ["子问题一", "子问题二"],
          docs,
        },
        fileInfo: [],
      },
    },
  } as unknown as MESSAGE.EventData;
}

function createGroupedDeepSearchEvent(): MESSAGE.EventData {
  return {
    messageType: "task",
    messageId: "msg-grouped-1",
    taskId: "task-grouped-1",
    taskOrder: 1,
    messageOrder: 1,
    resultMap: {
      requestId: "req-grouped-1",
      messageId: "msg-grouped-1",
      messageType: "deep_search",
      messageTime: "1714041600000",
      finish: false,
      isFinal: false,
      resultMap: {
        messageType: "search",
        requestId: "req-grouped-1",
        isFinal: false,
        searchFinish: true,
        searchResult: {
          query: ["章节一关键词A", "章节一关键词B", "章节二关键词"],
          docs: [
            [createDoc("https://example.com/a", "结果A", "内容A")],
            [],
            [createDoc("https://example.com/b", "结果B", "内容B")],
          ],
          chapters: [
            {
              chapterId: "C1",
              chapterTitle: "章节一",
              chapterContent: "研究章节一",
              chapterOrder: 1,
              queries: ["章节一关键词A", "章节一关键词B"],
            },
            {
              chapterId: "C2",
              chapterTitle: "章节二",
              chapterContent: "研究章节二",
              chapterOrder: 2,
              queries: ["章节二关键词"],
            },
          ],
        },
      },
    },
  } as unknown as MESSAGE.EventData;
}

function createHtmlEvent(options?: {
  isFinal?: boolean;
  data?: string;
  artifactRefs?: Array<Record<string, any>>;
}): MESSAGE.EventData {
  return {
    messageType: "task",
    messageId: "html-msg-1",
    taskId: "task-html-1",
    taskOrder: 1,
    messageOrder: 1,
    artifactRefs: options?.artifactRefs,
    resultMap: {
      requestId: "req-html-1",
      messageId: "html-msg-1",
      messageType: "html",
      messageTime: "1714041600123",
      finish: Boolean(options?.isFinal),
      isFinal: Boolean(options?.isFinal),
      resultMap: {
        isFinal: Boolean(options?.isFinal),
        data: options?.data || "",
        codeOutput: options?.data || "",
        fileInfo: [],
      },
    },
  } as unknown as MESSAGE.EventData;
}

function createToolCallEvent(options?: {
  messageId?: string;
  taskId?: string;
  status?: string;
  toolName?: string;
  toolCallId?: string;
  toolInvocationId?: string;
  streamToolKey?: string;
  summary?: string;
  input?: Record<string, unknown>;
  isFinal?: boolean;
  parentToolUseId?: string;
}): MESSAGE.EventData {
  return {
    messageType: "task",
    messageId: options?.messageId || "tool-call-msg-1",
    taskId: options?.taskId || "task-tool-call-1",
    taskOrder: 1,
    messageOrder: 1,
    resultMap: {
      requestId: "req-tool-call-1",
      messageId: options?.messageId || "tool-call-msg-1",
      messageType: "tool_call",
      messageTime: "1714041600555",
      finish: Boolean(options?.isFinal),
      isFinal: Boolean(options?.isFinal),
      resultMap: {
        messageType: "tool_call",
        isFinal: Boolean(options?.isFinal),
        status: options?.status || "running",
        toolName: options?.toolName || "file_tool",
        toolCallId: options?.toolCallId || "tool-call-file-001",
        toolInvocationId: options?.toolInvocationId || "1001",
        ...(options?.streamToolKey
          ? { streamToolKey: options.streamToolKey }
          : {}),
        summary: options?.summary || "正在调用 file_tool",
        input: options?.input || {
          command: "get",
          fileName: "风险日报.md"
        },
        ...(options?.parentToolUseId
          ? { parentToolUseId: options.parentToolUseId }
          : {}),
      },
    } as unknown as MESSAGE.Task,
  } as unknown as MESSAGE.EventData;
}

function createFileEvent(options?: {
  messageId?: string;
  taskId?: string;
  toolCallId?: string | null;
  command?: string;
  fileName?: string;
  isFinal?: boolean;
  fileListOnly?: boolean;
}): MESSAGE.EventData {
  const messageId = options?.messageId || "file-msg-1";
  const taskId = options?.taskId || "task-tool-call-1";
  const fileName = options?.fileName || "风险日报.md";
  const isFinal = options?.isFinal ?? true;

  return {
    messageType: "task",
    messageId,
    taskId,
    taskOrder: 1,
    messageOrder: 2,
    resultMap: {
      requestId: "req-tool-call-1",
      messageId,
      messageType: "file",
      messageTime: "1714041600666",
      finish: isFinal,
      isFinal,
      resultMap: {
        isFinal,
        command: options?.command || "读取文件",
        ...(options?.toolCallId === null
          ? {}
          : { toolCallId: options?.toolCallId || "tool-call-file-001" }),
        fileInfo: [
          {
            fileName,
            ossUrl: "https://example.com/download/risk.md",
            domainUrl: "https://example.com/preview/risk.md",
            fileSize: 128,
          },
        ],
        ...(options?.fileListOnly ? { fileListOnly: true } : {}),
      },
    } as unknown as MESSAGE.Task,
  } as unknown as MESSAGE.EventData;
}

function createToolResultEvent(options?: {
  messageId?: string;
  taskId?: string;
  toolCallId?: string | null;
  toolName?: string;
  query?: string;
  status?: string;
  errorMsg?: string;
}): MESSAGE.EventData {
  const messageId = options?.messageId || "tool-result-msg-1";
  const taskId = options?.taskId || "task-tool-call-1";
  const toolResult = {
    toolName: options?.toolName || "web_search",
    toolResult: "{\"data\":[]}",
    toolParam: {query: options?.query || "风险日报",},
    ...(options?.toolCallId === null
      ? {}
      : { toolCallId: options?.toolCallId || "tool-call-file-001" }),
    ...(options?.status ? { status: options.status } : {}),
    ...(options?.errorMsg ? { errorMsg: options.errorMsg } : {}),
  };

  return {
    messageType: "task",
    messageId,
    taskId,
    taskOrder: 1,
    messageOrder: 2,
    resultMap: {
      requestId: "req-tool-call-1",
      messageId,
      messageType: "tool_result",
      messageTime: "1714041600777",
      finish: true,
      isFinal: true,
      ...(options?.status ? { status: options.status } : {}),
      toolResult,
      ...(options?.toolCallId === null
        ? {}
        : { toolCallId: options?.toolCallId || "tool-call-file-001" }),
      ...(options?.errorMsg ? { errorMsg: options.errorMsg } : {}),
    } as unknown as MESSAGE.Task,
  } as unknown as MESSAGE.EventData;
}

describe("replay timing", () => {
  it("tool_result 替换工具占位卡时继承失败状态和稳定身份", () => {
    const currentChat = {
      sessionId: "session-tool-failure",
      requestId: "req-tool-failure",
      query: "搜索",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      taskId: "task-tool-failure",
      messageId: "call-search-1",
      toolCallId: "call-search-1",
      toolName: "web_search",
      status: "running",
      streamToolKey: "stream-search-1",
    }), currentChat);
    combineData(createToolResultEvent({
      taskId: "task-tool-failure",
      messageId: "result-search-1",
      toolCallId: "call-search-1",
      toolName: "web_search",
      status: "failed",
      errorMsg: "bash sandbox failed",
    }), currentChat);

    const tasks = currentChat.multiAgent.tasks[0];
    expect(tasks).toHaveLength(1);
    expect(tasks?.[0]?.messageType).toBe("tool_result");
    expect(tasks?.[0]?.resultMap?.status).toBe("failed");
    expect(resolveTaskResultMap(tasks?.[0]).errorMsg).toBe("bash sandbox failed");
    expect(tasks?.[0]?.resultMap?.toolCallId).toBe("call-search-1");
    expect(tasks?.[0]?.resultMap?.streamToolKey).toBe("stream-search-1");
  });

  it("copies event timing and keeps legacy duration fields", () => {
    const timing: MESSAGE.ReplayTiming = {
      startedAt: "2026-09-26T10:00:00Z",
      finishedAt: "2026-09-26T10:00:02Z",
      durationMs: 2000,
      source: "payload",
    };
    const eventData = {
      messageType: "task",
      messageId: "timing-msg-1",
      taskId: "timing-task-1",
      taskOrder: 1,
      messageOrder: 1,
      timing,
      resultMap: {
        requestId: "timing-request-1",
        messageId: "timing-msg-1",
        messageType: "tool_result",
        messageTime: "1714041600777",
        finish: true,
        isFinal: true,
        durationMs: 11,
        duration_ms: 12,
        elapsedMs: 13,
        subAgentElapsedMs: 14,
      },
    } as unknown as MESSAGE.EventData;

    const task = buildTaskFromEventData(eventData);

    expect(task.timing).toEqual(timing);
    expect(task.durationMs).toBe(11);
    expect(task.duration_ms).toBe(12);
    expect(task.elapsedMs).toBe(13);
    expect(task.subAgentElapsedMs).toBe(14);
  });

  it("merges timing when tool_call is replaced by tool_result", () => {
    const currentChat = {
      sessionId: "session-timing-merge-1",
      requestId: "req-timing-merge-1",
      query: "运行工具",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;
    const toolCall = createToolCallEvent({
      taskId: "task-timing-merge-1",
      messageId: "call-timing-merge-1",
      toolCallId: "call-timing-merge-1",
      status: "running",
    });
    toolCall.timing = {
      startedAt: "2026-09-26T10:00:00Z",
      source: "runtime",
    };
    (toolCall.resultMap as MESSAGE.Task).durationMs = 1000;
    const toolResult = createToolResultEvent({
      taskId: "task-timing-merge-1",
      messageId: "result-timing-merge-1",
      toolCallId: "call-timing-merge-1",
    });
    toolResult.timing = {
      finishedAt: "2026-09-26T10:00:02Z",
      durationMs: 2000,
      source: "payload",
    };

    combineData(toolCall, currentChat);
    combineData(toolResult, currentChat);

    const task = currentChat.multiAgent.tasks[0]?.[0];
    expect(task?.messageType).toBe("tool_result");
    expect(task?.timing).toEqual({
      startedAt: "2026-09-26T10:00:00Z",
      finishedAt: "2026-09-26T10:00:02Z",
      durationMs: 2000,
      source: "payload",
    });
    expect(task?.durationMs).toBe(1000);
  });
});

describe("workspace file list events", () => {
  it("does not replace the ordinary tool result or open the workspace", () => {
    const currentChat = {
      sessionId: "session-workspace-file-list",
      requestId: "req-workspace-file-list",
      query: "写文件",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      taskId: "task-workspace-file-list",
      messageId: "workspace-write-call",
      toolCallId: "workspace-write-call",
      toolName: "workspace_write",
      input: { path: "out/report.md", content: "hello" },
      status: "running",
    }), currentChat);
    combineData(createFileEvent({
      taskId: "task-workspace-file-list",
      messageId: "workspace-file-event",
      toolCallId: "workspace-write-call",
      command: "写入文件",
      fileName: "out/report.md",
      fileListOnly: true,
    }), currentChat);
    combineData(createToolResultEvent({
      taskId: "task-workspace-file-list",
      messageId: "workspace-write-result",
      toolCallId: "workspace-write-call",
      toolName: "workspace_write",
    }), currentChat);

    expect(currentChat.multiAgent.tasks[0].map((task) => task.messageType)).toEqual([
      "tool_result",
      "file",
    ]);

    const rendered = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );
    expect(rendered.taskList.some((task) => task.messageType === "file")).toBe(true);
    const process = deriveAgentProcessModel({
      chat: rendered.currentChat,
      isPlanSolve: false,
    });
    expect(
      process.segments.some((segment) =>
        segment.type === "group" &&
        segment.group.steps.some((step) => step.tool.messageType === "file")
      )
    ).toBe(false);
  });

  it("artifact file metadata enriches the existing Tool instead of replacing it", () => {
    const currentChat = {
      sessionId: "session-artifact-file",
      requestId: "req-artifact-file",
      query: "生成报告",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;
    const toolCallId = "call-artifact-file";

    combineData(createToolCallEvent({
      taskId: "task-artifact-file",
      messageId: "workspace-write-call",
      toolCallId,
      toolName: "workspace_write",
      input: { path: "report.md", content: "hello" },
    }), currentChat);
    combineData({
      messageType: "task",
      messageId: "artifact:23",
      taskId: "artifact:23",
      taskOrder: 1,
      messageOrder: 1,
      artifactRefs: [{
        displayName: "report.md",
        fileName: "report.md",
        downloadUrl: "https://example.com/report.md",
        previewUrl: "https://example.com/preview/report.md",
        resourceKey: "artifact-23",
      }],
      resultMap: {
        requestId: "req-artifact-file",
        messageId: "artifact:23",
        messageType: "file",
        finish: true,
        isFinal: true,
        artifactId: 23,
        toolInvocationId: 7,
        toolCallId,
        parentToolCallId: toolCallId,
        parentToolUseId: toolCallId,
        fileInfo: [{
          fileName: "report.md",
          downloadUrl: "https://example.com/report.md",
          previewUrl: "https://example.com/preview/report.md",
        }],
      },
    } as unknown as MESSAGE.EventData, currentChat);

    expect(currentChat.multiAgent.tasks).toHaveLength(1);
    expect(currentChat.multiAgent.tasks[0]).toHaveLength(1);
    expect(currentChat.multiAgent.tasks[0][0].messageType).toBe("tool_call");
    expect(getTaskFiles(currentChat.multiAgent.tasks[0][0])[0]?.name).toBe("report.md");
  });
});

describe("子 Agent 父卡终态合并", () => {
  it("tool_result 替换占位卡时保留 childSessionId / childRequestId", () => {
    const currentChat = {
      sessionId: "session-subagent-merge",
      requestId: "req-subagent-merge",
      query: "探索",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "agent-merge-call",
      taskId: "task-agent-merge",
      toolCallId: "agent-merge-call",
      toolName: "Agent",
      input: { prompt: "scan", subagent_type: "Explore" },
      status: "running",
    }), currentChat);

    combineData({
      messageType: "task",
      messageId: "agent-merge-start",
      taskId: "task-agent-merge",
      taskOrder: 1,
      messageOrder: 2,
      resultMap: {
        messageType: "subagent_start",
        messageId: "agent-merge-start",
        messageTime: "1714041600600",
        status: "running",
        parentToolCallId: "agent-merge-call",
        childSessionId: "sub_agent_merge",
        childRequestId: "req-child-merge",
      },
    } as unknown as MESSAGE.EventData, currentChat);

    combineData({
      messageType: "task",
      messageId: "agent-merge-result",
      taskId: "task-agent-merge",
      taskOrder: 1,
      messageOrder: 3,
      resultMap: {
        messageType: "tool_result",
        messageId: "agent-merge-result",
        messageTime: "1714041600900",
        finish: true,
        isFinal: true,
        toolResult: {
          toolName: "Agent",
          toolCallId: "agent-merge-call",
          toolParam: { prompt: "scan", subagent_type: "Explore" },
          toolResult: JSON.stringify({ status: "completed", content: "完成" }),
        },
      },
    } as unknown as MESSAGE.EventData, currentChat);

    const parent = currentChat.multiAgent.tasks[0]?.[0];
    expect(parent?.resultMap?.childSessionId).toBe("sub_agent_merge");
    expect(parent?.resultMap?.childRequestId).toBe("req-child-merge");
  });
});

function createPlannerThoughtEvent(options: {
  plannerRoundId: string;
  planThought: string;
  isFinal?: boolean;
  messageId?: string;
}): MESSAGE.EventData {
  return {
    messageType: "plan_thought",
    messageId: options.messageId || `thought-${options.plannerRoundId}`,
    taskId: `planner-task-${options.plannerRoundId}`,
    taskOrder: 1,
    messageOrder: 1,
    resultMap: {
      requestId: "req-planner-1",
      messageId: options.messageId || `thought-${options.plannerRoundId}`,
      messageType: "plan_thought",
      messageTime: "1714041604000",
      isFinal: options.isFinal ?? true,
      finish: false,
      planThought: options.planThought,
      plannerRoundId: options.plannerRoundId,
    } as unknown as MESSAGE.Task,
  } as unknown as MESSAGE.EventData;
}

function createPlannerPlanEvent(options: {
  plannerRoundId: string;
  taskId?: string;
  title: string;
  stages?: string[];
  steps: string[];
  stepStatus: MESSAGE.PlanStatus[];
  notes?: string[];
  messageId?: string;
}): MESSAGE.EventData {
  return {
    messageType: "plan",
    messageId: options.messageId || `plan-${options.plannerRoundId}`,
    taskId: options.taskId || `planner-task-${options.plannerRoundId}`,
    taskOrder: 1,
    messageOrder: 1,
    resultMap: {
      requestId: "req-planner-1",
      messageId: options.messageId || `plan-${options.plannerRoundId}`,
      messageType: "plan",
      messageTime: "1714041605000",
      isFinal: true,
      finish: false,
      plannerRoundId: options.plannerRoundId,
      title: options.title,
      stages: options.stages || options.steps,
      steps: options.steps,
      stepStatus: options.stepStatus,
      notes: options.notes || options.steps.map(() => ""),
    } as unknown as MESSAGE.Task,
  } as unknown as MESSAGE.EventData;
}

function createTaskWrappedPlanEvent(options: {
  plannerRoundId: string;
  taskId?: string;
  title: string;
  steps: string[];
  stepStatus: MESSAGE.PlanStatus[];
  stages?: string[];
  notes?: string[];
  messageId?: string;
}): MESSAGE.EventData {
  return {
    messageType: "task",
    messageId: options.messageId || `task-plan-${options.plannerRoundId}`,
    taskId: options.taskId || `planner-task-${options.plannerRoundId}`,
    taskOrder: 1,
    messageOrder: 1,
    resultMap: {
      requestId: "req-planner-1",
      messageId: options.messageId || `task-plan-${options.plannerRoundId}`,
      messageType: "plan",
      messageTime: "1714041606000",
      isFinal: true,
      finish: false,
      plannerRoundId: options.plannerRoundId,
      title: options.title,
      stages: options.stages || options.steps,
      steps: options.steps,
      stepStatus: options.stepStatus,
      notes: options.notes || options.steps.map(() => ""),
    } as unknown as MESSAGE.Task,
  } as unknown as MESSAGE.EventData;
}

describe("chat deep_search progress", () => {
  it("extend 阶段会立即进入任务列表并展示查询分解", () => {
    const currentChat = createChatItem(createDeepSearchTask("extend"));

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(2);
    expect(taskList.map((task) => buildAction(task).action)).toEqual([
      "正在搜索",
      "正在搜索",
    ]);
    expect(taskList.map((task) => buildAction(task).name)).toEqual([
      "子问题一",
      "子问题二",
    ]);
  });

  it("search 阶段会复用同一组子查询并切换为搜索完成", () => {
    const currentChat = createChatItem(createDeepSearchTask("search"));

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(2);
    expect(taskList.map((task) => buildAction(task).action)).toEqual([
      "搜索完成",
      "搜索完成",
    ]);
    expect(taskList[0].resultMap.searchResult?.docs).toHaveLength(1);
  });

  it("会话快照重建后的 extend 阶段仍然保持正在搜索状态", () => {
    const snapshotChat = createChatItem(createDeepSearchTask("extend", { snapshotMode: true }));

    const { taskList } = buildConversationTaskData(snapshotChat, false);

    expect(taskList).toHaveLength(2);
    expect(taskList.map((task) => buildAction(task).action)).toEqual([
      "正在搜索",
      "正在搜索",
    ]);
    expect(taskList.map((task) => buildAction(task).name)).toEqual([
      "子问题一",
      "子问题二",
    ]);
  });

  it("实时流中的 extend -> search -> report 会切换为左侧预览与右侧详情分层", () => {
    const extendChat = createChatItem(createDeepSearchTask("extend"));
    const extendResult = handleTaskData(extendChat, false, extendChat.multiAgent);
    const extendChildren = extendResult.currentChat.tasks[0]?.[0]?.children || [];
    const extendModels = extendChildren.map((item) =>
      buildDeepSearchPreviewModel(item)
    );

    expect(extendModels).toHaveLength(2);
    expect(extendModels[0]?.stage).toBe("extend");
    expect(extendModels[0]?.interactive).toBe(false);
    expect(
      extendChildren.every((item) =>
        shouldRenderDeepSearchWorkspace(item.resultMap?.messageType)
      )
    ).toBe(false);

    const searchChat = createChatItem(createDeepSearchTask("search"));
    const searchResult = handleTaskData(searchChat, false, searchChat.multiAgent);
    const searchChildren = searchResult.currentChat.tasks[0]?.[0]?.children || [];
    const searchModels = searchChildren.map((item) =>
      buildDeepSearchPreviewModel(item)
    );

    expect(searchModels).toHaveLength(2);
    expect(searchModels[0]?.stage).toBe("search");
    expect(searchModels[0]?.interactive).toBe(true);
    expect(searchModels[0]?.resultCount).toBe(1);
    expect(
      searchChildren.every((item) =>
        shouldRenderDeepSearchWorkspace(item.resultMap?.messageType)
      )
    ).toBe(true);

    const reportChat = createChatItem(createDeepSearchTask("report"));
    const reportResult = handleTaskData(reportChat, false, reportChat.multiAgent);
    const reportChildren = reportResult.currentChat.tasks[0]?.[0]?.children || [];
    const reportModels = reportChildren.map((item) =>
      buildDeepSearchPreviewModel(item)
    );

    expect(reportModels.every((item) => item === undefined)).toBe(true);
    expect(
      reportChildren.every((item) =>
        shouldRenderDeepSearchWorkspace(item.resultMap?.messageType)
      )
    ).toBe(true);
  });

  it("会话快照重建会恢复左侧预览与右侧详情的阶段分工", () => {
    const extendSnapshot = createChatItem(
      createDeepSearchTask("extend", { snapshotMode: true })
    );
    const extendSnapshotResult = buildConversationTaskData(extendSnapshot, false);
    const extendSnapshotChildren =
      extendSnapshotResult.currentChat.tasks[0]?.[0]?.children || [];
    const extendSnapshotModels = extendSnapshotChildren.map((item) =>
      buildDeepSearchPreviewModel(item)
    );

    expect(extendSnapshotModels).toHaveLength(2);
    expect(extendSnapshotModels[0]?.stage).toBe("extend");
    expect(
      extendSnapshotChildren.every((item) =>
        shouldRenderDeepSearchWorkspace(item.resultMap?.messageType)
      )
    ).toBe(false);

    const searchSnapshot = createChatItem(
      createDeepSearchTask("search", { snapshotMode: true })
    );
    const searchSnapshotResult = buildConversationTaskData(searchSnapshot, false);
    const searchSnapshotChildren =
      searchSnapshotResult.currentChat.tasks[0]?.[0]?.children || [];
    const searchSnapshotModels = searchSnapshotChildren.map((item) =>
      buildDeepSearchPreviewModel(item)
    );

    expect(searchSnapshotModels).toHaveLength(2);
    expect(searchSnapshotModels[0]?.stage).toBe("search");
    expect(searchSnapshotModels[0]?.resultCount).toBe(1);
    expect(
      searchSnapshotChildren.every((item) =>
        shouldRenderDeepSearchWorkspace(item.resultMap?.messageType)
      )
    ).toBe(true);
  });

  it("章节总结会挂到对应查询卡，工作区能看到该章 URL 与总结", () => {
    const currentChat = {
      sessionId: "session-1",
      requestId: "req-1",
      query: "原始问题",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createDeepSearchEvent("search"), currentChat);
    combineData(
      {
        messageType: "task",
        messageId: "msg-1",
        taskId: "task-1",
        taskOrder: 1,
        messageOrder: 3,
        resultMap: {
          requestId: "req-1",
          messageId: "msg-1",
          messageType: "deep_search",
          messageTime: "1714041600003",
          finish: false,
          isFinal: true,
          resultMap: {
            messageType: "chapter_summary",
            requestId: "req-1",
            isFinal: false,
            chapterId: "C1",
            chapterTitle: "子问题一",
            chapterOrder: 1,
            chapterSummary: "章节一的研究总结",
            answer: "章节一的研究总结",
            searchResult: {
              query: ["子问题一"],
              docs: [[createDoc("https://example.com/a", "结果A", "内容A")]],
            },
            fileInfo: [],
          },
        },
      } as unknown as MESSAGE.EventData,
      currentChat
    );
    combineData(
      {
        messageType: "task",
        messageId: "msg-1",
        taskId: "task-1",
        taskOrder: 1,
        messageOrder: 4,
        resultMap: {
          requestId: "req-1",
          messageId: "msg-1",
          messageType: "deep_search",
          messageTime: "1714041600004",
          finish: false,
          isFinal: true,
          resultMap: {
            messageType: "chapter_summary",
            requestId: "req-1",
            isFinal: false,
            chapterId: "C2",
            chapterTitle: "子问题二",
            chapterOrder: 2,
            chapterSummary: "章节二的研究总结",
            answer: "章节二的研究总结",
            searchResult: {
              query: ["子问题二"],
              docs: [[createDoc("https://example.com/b", "结果B", "内容B")]],
            },
            fileInfo: [],
          },
        },
      } as unknown as MESSAGE.EventData,
      currentChat
    );

    const { currentChat: renderedChat, taskList } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );
    const children = (renderedChat.tasks[0]?.[0]?.children || []).filter(
      (item) => item.messageType === "deep_search" && item.resultMap?.messageType !== "report"
    );
    const previewModels = children.map((item) => buildDeepSearchPreviewModel(item));
    const chapterModels = children.map((item) =>
      buildDeepSearchChapterWorkspaceModel(item)
    );

    expect(children).toHaveLength(2);
    expect(previewModels[0]?.query).toBe("子问题一");
    expect(previewModels[1]?.query).toBe("子问题二");
    expect(previewModels.every((item) => item?.stage === "chapter_summary")).toBe(true);
    expect(chapterModels[0]).toMatchObject({
      title: "子问题一",
      summary: "章节一的研究总结",
    });
    expect(chapterModels[0]?.sources).toHaveLength(1);
    expect(chapterModels[1]).toMatchObject({
      title: "子问题二",
      summary: "章节二的研究总结",
    });
    expect(taskList.filter((item) => item.resultMap?.messageType === "chapter_summary")).toHaveLength(2);
  });

  it("report 阶段不会覆盖已有的搜索完成卡片", () => {
    const currentChat = {
      sessionId: "session-1",
      requestId: "req-1",
      query: "原始问题",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createDeepSearchEvent("search"), currentChat);
    combineData(createDeepSearchEvent("report"), currentChat);

    const { currentChat: renderedChat, taskList } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );
    const children = renderedChat.tasks[0]?.[0]?.children || [];
    const previewModels = children.map((item) => buildDeepSearchPreviewModel(item));

    expect(taskList).toHaveLength(3);
    expect(previewModels[0]?.stage).toBe("search");
    expect(previewModels[1]?.stage).toBe("search");
    expect(previewModels[2]).toBeUndefined();
  });

  it("双层嵌套 resultMap 仍能拆出查询卡", () => {
    const currentChat = createChatItem({
      messageTime: "1714041600000",
      taskId: "task-1",
      messageType: "deep_search",
      requestId: "req-1",
      messageId: "msg-1",
      resultMap: {
        messageType: "deep_search",
        resultMap: {
          messageType: "search",
          searchResult: {
            query: ["子问题一", "子问题二"],
            docs: [
              [createDoc("https://example.com/a", "结果A", "内容A")],
              [createDoc("https://example.com/b", "结果B", "内容B")],
            ],
          },
        },
      },
    } as unknown as MESSAGE.Task);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);
    expect(taskList).toHaveLength(2);
    expect(taskList.map((task) => task.resultMap?.searchResult?.query?.[0])).toEqual([
      "子问题一",
      "子问题二",
    ]);
  });

  it("章节包含多个查询关键词时仍只生成一张章节搜索卡", () => {
    const currentChat = createChatItem({
      messageTime: "1714041600000",
      taskId: "task-1",
      messageType: "deep_search",
      requestId: "req-1",
      messageId: "msg-1",
      resultMap: {
        messageType: "search",
        searchResult: {
          query: ["章节一关键词A", "章节一关键词B", "章节二关键词"],
          docs: [
            [createDoc("https://example.com/a", "结果A", "内容A")],
            [],
            [createDoc("https://example.com/b", "结果B", "内容B")],
          ],
          chapters: [
            {
              chapterId: "C1",
              chapterTitle: "章节一",
              chapterContent: "研究章节一",
              chapterOrder: 1,
              queries: ["章节一关键词A", "章节一关键词B"],
            },
            {
              chapterId: "C2",
              chapterTitle: "章节二",
              chapterContent: "研究章节二",
              chapterOrder: 2,
              queries: ["章节二关键词"],
            },
          ],
        },
      },
      } as unknown as MESSAGE.Task);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(2);
    expect(taskList.map((task) => buildAction(task).name)).toEqual([
      "章节一关键词A / 章节一关键词B",
      "章节二关键词",
    ]);
  });

  it("实时 search 事件携带章节分组时不会按关键词拆卡", () => {
    const currentChat = {
      sessionId: "session-grouped-1",
      requestId: "req-grouped-1",
      query: "原始问题",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createGroupedDeepSearchEvent(), currentChat);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(2);
    expect(taskList.map((task) => task.resultMap.chapterTitle)).toEqual([
      "章节一",
      "章节二",
    ]);
  });

  it("部分章节先有检索结果时只把该卡切到 search，其余保持搜索中", () => {
    const currentChat = createChatItem({
      messageTime: "1714041600000",
      taskId: "task-1",
      messageType: "deep_search",
      requestId: "req-1",
      messageId: "msg-1",
      resultMap: {
        messageType: "search",
          searchResult: {
            query: ["子问题一", "子问题二"],
            docs: [[createDoc("https://example.com/a", "结果A", "内容A")], []],
          },
        },
      } as unknown as MESSAGE.Task);

    const { currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );
    const children = renderedChat.tasks[0]?.[0]?.children || [];
    const previewModels = children.map((item) => buildDeepSearchPreviewModel(item));

    expect(previewModels[0]?.stage).toBe("search");
    expect(previewModels[0]?.resultCount).toBe(1);
    expect(previewModels[1]?.stage).toBe("extend");
    expect(previewModels[1]?.loading).toBe(true);
  });

  it("没有 query 时仍保留一张 deep_search 卡", () => {
    const currentChat = createChatItem({
      messageTime: "1714041600000",
      taskId: "task-1",
      messageType: "deep_search",
      requestId: "req-1",
      messageId: "msg-1",
      resultMap: {
        messageType: "search",
          searchResult: {
            query: [],
            docs: [],
          },
        },
      } as unknown as MESSAGE.Task);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);
    expect(taskList).toHaveLength(1);
    expect(taskList[0].messageType).toBe("deep_search");
  });

  it("deep_search 的稳定标识会区分 search 卡片和 report 卡片", () => {
    const currentChat = {
      sessionId: "session-1",
      requestId: "req-1",
      query: "原始问题",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createDeepSearchEvent("search"), currentChat);
    combineData(createDeepSearchEvent("report"), currentChat);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList[0]?.messageId).toBe(taskList[2]?.messageId);
    expect(getStableTaskIdentity(taskList[0])).not.toBe(
      getStableTaskIdentity(taskList[2])
    );
  });

  it("deep_search 实时 messageTime 变化不会改变卡片身份", () => {
    const task = createDeepSearchTask("search");
    const currentChat = createChatItem(task);

    const first = handleTaskData(currentChat, false, currentChat.multiAgent);
    const firstIds = first.taskList.map((item) => item.id);
    const firstGroupIds = deriveAgentProcessModel({
      chat: first.currentChat,
      isPlanSolve: false,
    }).groups.map((group) => group.id);

    task.messageTime = "1714041609999";
    const second = handleTaskData(currentChat, false, currentChat.multiAgent);
    const secondGroupIds = deriveAgentProcessModel({
      chat: second.currentChat,
      isPlanSolve: false,
    }).groups.map((group) => group.id);

    expect(second.taskList.map((item) => item.id)).toEqual(firstIds);
    expect(secondGroupIds).toEqual(firstGroupIds);
  });

  it("deep_search 从搜索多帧进入报告时研究卡身份保持稳定", () => {
    const task = createDeepSearchTask("search");
    const currentChat = createChatItem(task);

    const search = handleTaskData(currentChat, false, currentChat.multiAgent);
    const searchIds = search.taskList.map((item) => item.id);

    task.resultMap = {
      ...createDeepSearchTask("report").resultMap,
    };
    task.messageType = "deep_search";
    task.isFinal = true;
    task.finish = true;
    task.messageTime = "1714041619999";
    const report = handleTaskData(currentChat, false, currentChat.multiAgent);
    const reportIds = report.taskList.map((item) => item.id);

    expect(reportIds).toHaveLength(1);
    expect(reportIds[0]).toContain(":report");
    expect(reportIds[0]).not.toBe(searchIds[0]);
  });

  it("增量 search 帧按查询词合并，不丢失后续章节的来源", () => {
    const currentChat = {
      sessionId: "session-incremental-search",
      requestId: "req-incremental-search",
      query: "原始问题",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(
      {
        messageType: "task",
        messageId: "msg-incremental",
        taskId: "task-incremental",
        taskOrder: 1,
        messageOrder: 1,
        resultMap: {
          requestId: "req-incremental-search",
          messageId: "msg-incremental",
          messageType: "deep_search",
          messageTime: "1714041600100",
          resultMap: {
            messageType: "search",
            requestId: "req-incremental-search",
            isFinal: false,
            searchFinish: true,
            searchResult: {
              query: ["查询一"],
              docs: [[createDoc("https://example.com/a", "来源一", "内容一")]],
            },
            fileInfo: [],
          },
        },
      } as unknown as MESSAGE.EventData,
      currentChat
    );
    combineData(
      {
        messageType: "task",
        messageId: "msg-incremental",
        taskId: "task-incremental",
        taskOrder: 1,
        messageOrder: 2,
        resultMap: {
          requestId: "req-incremental-search",
          messageId: "msg-incremental",
          messageType: "deep_search",
          messageTime: "1714041600200",
          resultMap: {
            messageType: "search",
            requestId: "req-incremental-search",
            isFinal: false,
            searchFinish: true,
            searchResult: {
              query: ["查询二"],
              docs: [[createDoc("https://example.com/b", "来源二", "内容二")]],
            },
            fileInfo: [],
          },
        },
      } as unknown as MESSAGE.EventData,
      currentChat
    );

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList.map((item) => item.resultMap?.searchResult?.query?.[0])).toEqual([
      "查询一",
      "查询二",
    ]);
    expect(taskList[1].resultMap?.searchResult?.docs?.[0]?.title).toBe(
      "来源二"
    );
  });

  it("html 最终包会把 artifact 引用合并回现有任务，供右侧直接预览", () => {
    const currentChat = {
      sessionId: "session-html-1",
      requestId: "req-html-1",
      query: "生成网页",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createHtmlEvent({ data: "<html><body>draft</body></html>" }), currentChat);
    combineData(createHtmlEvent({
      isFinal: true,
      data: "<html><body>final</body></html>",
      artifactRefs: [{
        displayName: "preview.html",
        previewUrl: "https://example.com/preview.html",
        downloadUrl: "https://example.com/download/preview.html",
        resourceKey: "preview-html",
        artifactType: "html",
      }],
    }), currentChat);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);
    const primaryFile = getPrimaryTaskFile(taskList[0]);

    expect(taskList).toHaveLength(1);
    expect(taskList[0].messageType).toBe("html");
    expect(primaryFile?.url).toBe("https://example.com/preview.html");
    expect(primaryFile?.downloadUrl).toBe("https://example.com/download/preview.html");
  });

  it("canvas_publish 的 html 预览会并入原工具卡而不是替换它", () => {
    const currentChat = {
      sessionId: "session-canvas-1",
      requestId: "req-canvas-1",
      query: "发布页面",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;
    const toolCallId = "call-canvas-publish-1";

    combineData(
      createToolCallEvent({
        messageId: toolCallId,
        taskId: "task-canvas-1",
        toolName: "canvas_publish",
        toolCallId,
        summary: "正在调用 canvas_publish",
        input: { html_path: "pages/index.html", title: "Demo" },
      }),
      currentChat
    );
    combineData(
      {
        messageType: "task",
        messageId: toolCallId,
        taskId: "task-canvas-1",
        taskOrder: 1,
        messageOrder: 2,
        resultMap: {
          requestId: "req-canvas-1",
          messageId: toolCallId,
          messageType: "html",
          messageTime: "1714041600666",
          finish: false,
          isFinal: true,
          resultMap: {
            isFinal: true,
            toolCallId,
            data: "Demo",
            codeOutput: "Demo",
            fileInfo: [
              {
                fileName: "index.html",
                relativePath: "pages/index.html",
                domainUrl: "http://127.0.0.1:1601/v1/file_tool/preview/s/pages/index.html",
                ossUrl: "http://127.0.0.1:1601/v1/file_tool/download/s/pages/index.html",
              },
            ],
          },
        },
      } as unknown as MESSAGE.EventData,
      currentChat
    );
    combineData(
      createToolCallEvent({
        messageId: toolCallId,
        taskId: "task-canvas-1",
        status: "success",
        toolName: "canvas_publish",
        toolCallId,
        summary: "canvas_publish 调用完成",
        input: { html_path: "pages/index.html", title: "Demo" },
        isFinal: true,
      }),
      currentChat
    );

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);
    const primaryFile = getPrimaryTaskFile(taskList[0]);

    expect(taskList).toHaveLength(1);
    expect(taskList[0].messageType).toBe("tool_call");
    expect(taskList[0].resultMap?.toolName || taskList[0].resultMap?.resultMap?.toolName).toBe(
      "canvas_publish"
    );
    expect(primaryFile?.name).toBe("index.html");
    expect(primaryFile?.url).toContain("/preview/s/pages/index.html");
  });

  it("缺失 artifact 会继续保留在任务结果里，供历史工作区展示失效态", () => {
    const currentChat = {
      sessionId: "session-missing-1",
      requestId: "req-missing-1",
      query: "查看失效文件",
      files: [],
      forceStop: true,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData({
      messageType: "task",
      messageId: "missing-msg-1",
      taskId: "task-missing-1",
      taskOrder: 1,
      messageOrder: 1,
      artifactRefs: [
        {
          displayName: "missing-report.md",
          resourceKey: "missing-report",
          missing: true,
          missingReason: "artifact_not_found",
        },
      ],
      resultMap: {
        requestId: "req-missing-1",
        messageId: "missing-msg-1",
        messageType: "markdown",
        messageTime: "1714041600999",
        finish: true,
        isFinal: true,
        resultMap: {
          isFinal: true,
          data: "# 历史报告",
          codeOutput: "# 历史报告",
          fileInfo: [],
        },
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData, currentChat);

    const { taskList } = handleTaskData(currentChat, true, currentChat.multiAgent);
    const primaryFile = getPrimaryTaskFile(taskList[0]);

    expect(taskList).toHaveLength(1);
    expect(primaryFile?.missing).toBe(true);
    expect(primaryFile?.missingReason).toBe("artifact_not_found");
  });

  it("普通历史会话在存在多个任务组时也能重建时间线", () => {
    const snapshotChat = {
      sessionId: "session-history-2",
      requestId: "req-history-2",
      query: "回放普通会话",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: {
        tasks: [
          [
            {
              taskId: "task-group-1",
              messageId: "msg-group-1",
              messageTime: "1714041602001",
              messageType: "markdown",
              requestId: "req-history-2",
              finish: true,
              isFinal: true,
              resultMap: {
                isFinal: true,
                data: "# 第一组",
                codeOutput: "# 第一组",
                fileInfo: [],
              },
            } as unknown as MESSAGE.Task,
          ],
          [
            {
              taskId: "task-group-2",
              messageId: "msg-group-2",
              messageTime: "1714041602002",
              messageType: "markdown",
              requestId: "req-history-2",
              finish: true,
              isFinal: true,
              resultMap: {
                isFinal: true,
                data: "# 第二组",
                codeOutput: "# 第二组",
                fileInfo: [],
              },
            } as unknown as MESSAGE.Task,
          ],
        ],
      },
    } as CHAT.ChatItem;

    const result = buildConversationTaskData(snapshotChat, false);

    expect(result.taskList).toHaveLength(2);
    expect(result.currentChat.tasks).toHaveLength(2);
    expect(result.currentChat.tasks[0]?.[0]?.children).toHaveLength(1);
    expect(result.currentChat.tasks[1]?.[0]?.children).toHaveLength(1);
  });

  it("实时普通 replan 在第二个任务开始后仍保留总任务 plan", () => {
    const currentChat = {
      sessionId: "session-plan-1",
      requestId: "req-plan-1",
      query: "执行普通 replan",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData({
      messageType: "plan",
      messageId: "plan-msg-1",
      taskId: "task-plan-1",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-plan-1",
        messageId: "plan-msg-1",
        messageType: "plan",
        messageTime: "1714041603000",
        finish: false,
        isFinal: true,
        title: "普通 replan",
        stages: ["阶段一", "阶段二"],
        steps: ["步骤一", "步骤二"],
        stepStatus: ["completed", "in_progress"],
        notes: ["已完成", ""],
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData, currentChat);

    combineData({
      messageType: "task",
      messageId: "task-msg-2",
      taskId: "task-group-2",
      taskOrder: 2,
      messageOrder: 1,
      resultMap: {
        requestId: "req-plan-1",
        messageId: "task-msg-2",
        messageType: "task",
        messageTime: "1714041603001",
        finish: false,
        isFinal: true,
        task: "步骤二",
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData, currentChat);

    const result = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(result.plan?.title).toBe("普通 replan");
    expect(result.currentChat.plan?.title).toBe("普通 replan");
    expect(result.currentChat.planList).toHaveLength(2);
  });

  it("多轮 replan 会按 plannerRoundId 保留完整 planner history，并同步 latest alias", () => {
    const currentChat = {
      sessionId: "session-planner-1",
      requestId: "req-planner-1",
      query: "执行多轮 replan",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createPlannerThoughtEvent({
      plannerRoundId: "planner-round-1",
      planThought: "先收集背景信息",
    }), currentChat);
    combineData(createPlannerPlanEvent({
      plannerRoundId: "planner-round-1",
      title: "第一轮计划",
      steps: ["收集资料"],
      stepStatus: ["in_progress"],
    }), currentChat);
    combineData(createPlannerThoughtEvent({
      plannerRoundId: "planner-round-2",
      planThought: "根据新信息重排计划",
    }), currentChat);
    combineData(createPlannerPlanEvent({
      plannerRoundId: "planner-round-2",
      title: "第二轮计划",
      steps: ["收集资料", "输出总结"],
      stepStatus: ["completed", "in_progress"],
    }), currentChat);

    expect(currentChat.multiAgent.plannerRounds).toHaveLength(2);
    expect(currentChat.multiAgent.plannerRounds?.map((item) => item.plannerRoundId)).toEqual([
      "planner-round-1",
      "planner-round-2",
    ]);
    expect(currentChat.multiAgent.plannerRounds?.[0]?.planThought).toBe("先收集背景信息");
    expect(currentChat.multiAgent.plannerRounds?.[0]?.planThoughtFinal).toBe(true);
    expect(currentChat.multiAgent.plannerRounds?.[0]?.plan?.title).toBe("第一轮计划");
    expect(currentChat.multiAgent.plannerRounds?.[1]?.planThought).toBe("根据新信息重排计划");
    expect(currentChat.multiAgent.plan_thought).toBe("根据新信息重排计划");
    expect(currentChat.multiAgent.plan?.title).toBe("第二轮计划");
    expect(currentChat.thought).toBe("根据新信息重排计划");
  });

  it("task-wrapped plan 会写回同一 planner round，而不是覆盖旧轮次", () => {
    const currentChat = {
      sessionId: "session-planner-2",
      requestId: "req-planner-1",
      query: "恢复 task-wrapped plan",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createPlannerThoughtEvent({
      plannerRoundId: "planner-round-legacy",
      planThought: "先规划主流程",
    }), currentChat);
    combineData(createTaskWrappedPlanEvent({
      plannerRoundId: "planner-round-legacy",
      title: "主流程计划",
      steps: ["步骤一", "步骤二"],
      stepStatus: ["completed", "in_progress"],
    }), currentChat);

    expect(currentChat.multiAgent.plannerRounds).toHaveLength(1);
    expect(currentChat.multiAgent.plannerRounds?.[0]?.plannerRoundId).toBe(
      "planner-round-legacy"
    );
    expect(currentChat.multiAgent.plannerRounds?.[0]?.planThought).toBe("先规划主流程");
    expect(currentChat.multiAgent.plannerRounds?.[0]?.plan?.title).toBe("主流程计划");
    expect(currentChat.multiAgent.plan?.title).toBe("主流程计划");
    expect(currentChat.multiAgent.plan_thought).toBe("先规划主流程");
  });

  it("plan_thought 非 final 时应追加到同一 plannerRound", () => {
    const chat = createChatItem(createDeepSearchTask("search"));
    chat.multiAgent.plannerRounds = [];

    combineData({
      messageType: "plan_thought",
      messageId: "thought-msg-1",
      taskId: "planner-task-1",
      resultMap: {
        plannerRoundId: "round-1",
        planThought: "第一段",
        isFinal: false,
      },
    } as unknown as MESSAGE.EventData, chat);

    combineData({
      messageType: "plan_thought",
      messageId: "thought-msg-1",
      taskId: "planner-task-1",
      resultMap: {
        plannerRoundId: "round-1",
        planThought: "第二段",
        isFinal: false,
      },
    } as unknown as MESSAGE.EventData, chat);

    expect(chat.multiAgent.plannerRounds?.[0]?.planThought).toBe("第一段第二段");
    expect(chat.multiAgent.plannerRounds?.[0]?.planThoughtFinal).toBe(false);
  });

  it("plan 到达后收口本轮 plan_thought，迟到非 final 增量不能重开", () => {
    const chat = createChatItem(createDeepSearchTask("search"));
    chat.multiAgent.plannerRounds = [];

    combineData({
      messageType: "plan_thought",
      messageId: "thought-msg-sticky",
      taskId: "planner-task-sticky",
      resultMap: {
        plannerRoundId: "round-sticky",
        planThought: "先拆步骤",
        isFinal: false,
      },
    } as unknown as MESSAGE.EventData, chat);

    combineData(createPlannerPlanEvent({
      plannerRoundId: "round-sticky",
      title: "执行计划",
      steps: ["收集资料"],
      stepStatus: ["in_progress"],
    }), chat);

    expect(chat.multiAgent.plannerRounds?.[0]?.planThoughtFinal).toBe(true);

    combineData({
      messageType: "plan_thought",
      messageId: "thought-msg-sticky",
      taskId: "planner-task-sticky",
      resultMap: {
        plannerRoundId: "round-sticky",
        planThought: "再补一句",
        isFinal: false,
      },
    } as unknown as MESSAGE.EventData, chat);

    expect(chat.multiAgent.plannerRounds?.[0]?.planThoughtFinal).toBe(true);
    expect(chat.multiAgent.plannerRounds?.[0]?.planThought).toBe("先拆步骤再补一句");
  });
});

describe("chat reasoning progress", () => {
  const createReasoningEvent = (
    content: string,
    isFinal: boolean,
    options?: { messageId?: string; taskId?: string }
  ) =>
    ({
      messageType: "task",
      messageId: options?.messageId || "reasoning-message-1",
      taskId: options?.taskId || "reasoning-task-1",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-reasoning-1",
        messageId: options?.messageId || "reasoning-message-1",
        messageType: "llm_reasoning",
        messageTime: "1714041607000",
        isFinal,
        finish: isFinal,
        reasoningContent: content,
      },
    }) as unknown as MESSAGE.EventData;

  const createToolThoughtEvent = (
    content: string,
    isFinal: boolean,
    options?: { messageId?: string; taskId?: string }
  ) =>
    ({
      messageType: "task",
      messageId: options?.messageId || "thought-message-1",
      taskId: options?.taskId || "reasoning-task-1",
      taskOrder: 1,
      messageOrder: 2,
      resultMap: {
        requestId: "req-reasoning-1",
        messageId: options?.messageId || "thought-message-1",
        messageType: "tool_thought",
        messageTime: "1714041608000",
        isFinal,
        finish: isFinal,
        toolThought: content,
      },
    }) as unknown as MESSAGE.EventData;

  it("llm_reasoning 最终增量会同步任务终态，停止深度思考闪光", () => {
    const chat = {
      sessionId: "session-reasoning-1",
      requestId: "req-reasoning-1",
      query: "整理数据",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createReasoningEvent("先清理字段", false), chat);
    combineData(createReasoningEvent("再输出报告", true), chat);

    const reasoning = chat.multiAgent.tasks[0]?.[0];
    expect(reasoning?.toolThought).toBe("再输出报告");
    expect(reasoning?.finish).toBe(true);
    expect(reasoning?.isFinal).toBe(true);
    expect(reasoning?.resultMap.isFinal).toBe(true);
  });

  it("llm_retry 只更新 tip，不写入任务列表", () => {
    const chat = {
      sessionId: "session-retry-1",
      requestId: "req-retry-1",
      query: "测试重试",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(
      {
        messageId: "msg-retry-1",
        taskId: "task-retry-1",
        messageType: "task",
        messageTime: "1",
        resultMap: {
          messageType: "llm_retry",
          isFinal: false,
          resultMap: {
            attempt: 2,
            maxAttempts: 6,
            message: "模型请求失败，正在重试（第 2/6 次）…",
          },
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.tip).toBe("模型请求失败，正在重试（第 2/6 次）…");
    expect(chat.multiAgent.tasks).toEqual([]);
  });

  it("助手过程文一开始就收口深度思考，迟到 reasoning 只补字不重开流式", () => {
    const chat = {
      sessionId: "session-reasoning-2",
      requestId: "req-reasoning-2",
      query: "整理数据",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createReasoningEvent("先分析需求", false), chat);
    combineData(createReasoningEvent("再拆步骤", false), chat);

    let reasoning = chat.multiAgent.tasks[0]?.[0];
    expect(reasoning?.toolThought).toBe("先分析需求再拆步骤");
    expect(reasoning?.isFinal).toBe(false);

    combineData(createToolThoughtEvent("开始调用工具", false), chat);

    reasoning = chat.multiAgent.tasks[0]?.[0];
    expect(reasoning?.messageType).toBe("llm_reasoning");
    expect(reasoning?.isFinal).toBe(true);
    expect(reasoning?.resultMap.isFinal).toBe(true);
    expect(reasoning?.toolThought).toBe("先分析需求再拆步骤");

    combineData(createReasoningEvent("并核对边界", false), chat);
    reasoning = chat.multiAgent.tasks[0]?.[0];
    expect(reasoning?.toolThought).toBe("先分析需求再拆步骤并核对边界");
    expect(reasoning?.isFinal).toBe(true);

    combineData(createReasoningEvent("先分析需求再拆步骤并核对边界与风险", true), chat);
    reasoning = chat.multiAgent.tasks[0]?.[0];
    expect(reasoning?.toolThought).toBe("先分析需求再拆步骤并核对边界与风险");
    expect(reasoning?.isFinal).toBe(true);
  });

  it("tool_call 开始即收口深度思考", () => {
    const chat = {
      sessionId: "session-reasoning-3",
      requestId: "req-reasoning-3",
      query: "整理数据",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createReasoningEvent("先分析需求", false), chat);
    expect(chat.multiAgent.tasks[0]?.[0]?.isFinal).toBe(false);

    combineData(
      {
        messageType: "task",
        messageId: "tool-call-1",
        taskId: "reasoning-task-1",
        resultMap: {
          messageType: "tool_call",
          messageId: "tool-call-1",
          toolCallId: "call-1",
          toolName: "Read",
          isFinal: false,
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    const reasoning = chat.multiAgent.tasks[0]?.[0];
    expect(reasoning?.messageType).toBe("llm_reasoning");
    expect(reasoning?.isFinal).toBe(true);
    expect(reasoning?.resultMap.isFinal).toBe(true);
  });
});

describe("chat file task title", () => {
  it("uses primary file name fallback for file get history task", () => {
    const task = {
      messageType: "file",
      resultMap: {
        command: "读取文件",
        primaryFileName: "风险日报.md",
      },
    } as unknown as CHAT.Task;

    expect(buildAction(task)).toMatchObject({
      action: "读取文件",
      name: "风险日报.md",
    });
  });

  it("子 Agent 工具事件应嵌套到父 Agent 卡片 children 下", () => {
    const currentChat = {
      sessionId: "session-subagent-nest-1",
      requestId: "req-subagent-nest-1",
      query: "探索代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "agent-call-1",
      taskId: "task-nest-1",
      toolCallId: "parent-agent-call",
      toolName: "Agent",
      input: {
        description: "搜索 API",
        prompt: "find endpoints",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);

    combineData(createToolCallEvent({
      messageId: "child-grep-1",
      taskId: "task-nest-1",
      toolCallId: "child-grep-call",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "parent-agent-call",
    }), currentChat);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    // 顶层只应有 Agent，子工具不进 taskList
    expect(taskList).toHaveLength(1);
    expect(taskList[0].resultMap?.toolName || taskList[0].toolResult?.toolName).toBe("Agent");

    const timelineChildren = renderedChat.tasks[0]?.[0]?.children || [];
    expect(timelineChildren).toHaveLength(1);
    expect(timelineChildren[0].resultMap?.toolName).toBe("Agent");
    expect(timelineChildren[0].children?.length).toBe(1);
    expect(timelineChildren[0].children?.[0].resultMap?.toolName).toBe("workspace_grep");
  });

  it("SendMessage 续跑应作为父卡挂上子工具", () => {
    const currentChat = {
      sessionId: "session-sm-resume-1",
      requestId: "req-sm-resume-1",
      query: "继续",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "sm-resume-1",
      taskId: "task-sm-resume-1",
      toolCallId: "sm-resume-call",
      toolName: "SendMessage",
      input: {
        to: "agent-done",
        message: "继续写报告",
      },
      status: "running",
    }), currentChat);

    const smTask = currentChat.multiAgent.tasks[0]?.[0] as CHAT.Task;
    if (smTask?.resultMap) {
      const resultMap = smTask.resultMap as unknown as Record<string, unknown>;
      resultMap.resumed = true;
      resultMap.run_in_background = true;
      resultMap.agentId = "agent-done";
    }

    combineData(createToolCallEvent({
      messageId: "child-grep-sm-1",
      taskId: "task-sm-resume-1",
      toolCallId: "child-grep-sm-call",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "sm-resume-call",
    }), currentChat);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(1);
    expect(taskList[0].resultMap?.toolName || taskList[0].toolResult?.toolName).toBe("SendMessage");
    const timelineChildren = renderedChat.tasks[0]?.[0]?.children || [];
    expect(timelineChildren).toHaveLength(1);
    expect(timelineChildren[0].resultMap?.toolName).toBe("SendMessage");
    expect(timelineChildren[0].children?.length).toBe(1);
    expect(timelineChildren[0].children?.[0].resultMap?.toolName).toBe("workspace_grep");
  });

  it("实时双层 resultMap 的 Agent tool_call 应识别父卡并挂上子工具与 prompt", () => {
    const currentChat = {
      sessionId: "session-subagent-live-wrap-1",
      requestId: "req-subagent-live-wrap-1",
      query: "调研媒体",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData({
      messageType: "task",
      messageId: "agent-live-1",
      taskId: "task-live-wrap-1",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-subagent-live-wrap-1",
        messageId: "agent-live-1",
        messageType: "tool_call",
        messageTime: "1714041600555",
        finish: false,
        isFinal: false,
        resultMap: {
          agentType: 5,
          messageType: "tool_call",
          resultMap: {
            messageType: "tool_call",
            status: "running",
            toolName: "Agent",
            toolCallId: "parent-agent-live",
            input: {
              description: "调研主流媒体评论抓取",
              prompt: "抓取主流媒体评论并总结",
              subagent_type: "Explore",
            },
          },
        },
      },
    } as unknown as MESSAGE.EventData, currentChat);

    combineData({
      messageType: "task",
      messageId: "child-live-grep",
      taskId: "task-live-wrap-1",
      taskOrder: 1,
      messageOrder: 2,
      resultMap: {
        requestId: "req-subagent-live-wrap-1",
        messageId: "child-live-grep",
        messageType: "tool_call",
        messageTime: "1714041600666",
        finish: false,
        isFinal: false,
        parentToolUseId: "parent-agent-live",
        resultMap: {
          agentType: 5,
          messageType: "tool_call",
          parentToolUseId: "parent-agent-live",
          resultMap: {
            messageType: "tool_call",
            status: "running",
            toolName: "workspace_grep",
            toolCallId: "child-grep-live",
            parentToolUseId: "parent-agent-live",
            input: { pattern: "评论" },
          },
        },
      },
    } as unknown as MESSAGE.EventData, currentChat);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(1);
    const agent = renderedChat.tasks[0]?.[0]?.children?.[0];
    expect(agent?.resultMap?.toolName).toBe("Agent");
    expect(agent?.resultMap?.input).toMatchObject({
      prompt: "抓取主流媒体评论并总结",
      description: "调研主流媒体评论抓取",
    });
    expect(agent?.children).toHaveLength(1);
    expect(agent?.children?.[0].resultMap?.toolName).toBe("workspace_grep");
  });

  it("子事件先于父 Agent 时仍应嵌套，不进主时间线", () => {
    const currentChat = {
      sessionId: "session-subagent-order-1",
      requestId: "req-subagent-order-1",
      query: "探索代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "child-grep-first",
      taskId: "task-order-1",
      toolCallId: "child-grep-call",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "parent-agent-call",
    }), currentChat);

    combineData(createToolCallEvent({
      messageId: "agent-call-later",
      taskId: "task-order-1",
      toolCallId: "parent-agent-call",
      toolName: "Agent",
      input: {
        description: "搜索 API",
        prompt: "find endpoints",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(1);
    expect(taskList[0].resultMap?.toolName || taskList[0].toolResult?.toolName).toBe("Agent");

    const timelineChildren = renderedChat.tasks[0]?.[0]?.children || [];
    expect(timelineChildren).toHaveLength(1);
    expect(timelineChildren[0].resultMap?.toolName).toBe("Agent");
    expect(timelineChildren[0].children?.length).toBe(1);
    expect(timelineChildren[0].children?.[0].resultMap?.toolName).toBe("workspace_grep");
  });

  it("同步 Agent 终态缺少 toolCallId 时仍替换原卡片并保留子工具", () => {
    const currentChat = {
      sessionId: "session-sync-agent-final-1",
      requestId: "req-sync-agent-final-1",
      query: "探索代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "sync-agent-message",
      taskId: "task-sync-agent",
      toolCallId: "sync-agent-call",
      toolName: "Agent",
      input: {
        description: "搜索 API",
        prompt: "find endpoints",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "sync-child-message",
      taskId: "task-sync-agent",
      toolCallId: "sync-child-call",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "sync-agent-call",
    }), currentChat);

    combineData({
      messageType: "task",
      messageId: "sync-agent-message",
      taskId: "task-sync-agent",
      taskOrder: 3,
      messageOrder: 3,
      resultMap: {
        messageType: "tool_result",
        messageId: "sync-agent-message",
        messageTime: "1714041600999",
        isFinal: true,
        finish: true,
        toolResult: {
          toolName: "Agent",
          toolResult: "status=completed\\nagentType=Explore\\n\\nok",
        },
      },
    } as unknown as MESSAGE.EventData, currentChat);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(1);
    expect(taskList[0].toolResult?.toolName).toBe("Agent");
    const agent = renderedChat.tasks[0]?.[0]?.children?.[0];
    expect(agent?.toolResult?.toolName).toBe("Agent");
    expect(agent?.children?.[0].resultMap?.toolName).toBe("workspace_grep");
  });

  it("父卡 toolCallId 与子事件 parentToolUseId 别名不一致时仍应挂载", () => {
    const currentChat = {
      sessionId: "session-subagent-alias-1",
      requestId: "req-subagent-alias-1",
      query: "探索代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: {
        tasks: [
          [
            {
              messageType: "tool_call",
              messageId: "stream-agent-key",
              messageTime: "1714041600555",
              resultMap: {
                messageType: "tool_call",
                status: "running",
                toolName: "Agent",
                toolCallId: "real-agent-call",
                streamToolKey: "stream-agent-key",
                input: {
                  description: "搜索 API",
                  prompt: "find endpoints",
                  subagent_type: "Explore",
                },
              },
            } as unknown as MESSAGE.Task,
            {
              messageType: "tool_call",
              messageId: "child-grep-alias",
              messageTime: "1714041600556",
              resultMap: {
                messageType: "tool_call",
                status: "running",
                toolName: "workspace_grep",
                toolCallId: "child-grep-call",
                parentToolUseId: "stream-agent-key",
                input: { pattern: "Controller" },
              },
            } as unknown as MESSAGE.Task,
          ],
        ],
      },
    } as CHAT.ChatItem;

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(1);
    const timelineChildren = renderedChat.tasks[0]?.[0]?.children || [];
    expect(timelineChildren).toHaveLength(1);
    expect(timelineChildren[0].resultMap?.toolName).toBe("Agent");
    expect(timelineChildren[0].children?.length).toBe(1);
    expect(timelineChildren[0].children?.[0].resultMap?.toolName).toBe("workspace_grep");
  });

  it("两个子 Agent 并行时子工具不得串卡", () => {
    const currentChat = {
      sessionId: "session-subagent-cross-1",
      requestId: "req-subagent-cross-1",
      query: "并行探索",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "shared-stream-key",
      taskId: "task-cross-1",
      toolCallId: "agent-a",
      streamToolKey: "shared-stream-key",
      toolName: "Agent",
      input: {
        description: "探前端",
        prompt: "scan ui/",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "agent-b",
      taskId: "task-cross-1",
      toolCallId: "agent-b",
      streamToolKey: "shared-stream-key",
      toolName: "Agent",
      input: {
        description: "探后端",
        prompt: "scan api/",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "child-a",
      taskId: "task-cross-1",
      toolCallId: "grep-a",
      toolName: "workspace_grep",
      input: { pattern: "tsx" },
      status: "running",
      parentToolUseId: "agent-a",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "child-b",
      taskId: "task-cross-1",
      toolCallId: "grep-b",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "agent-b",
    }), currentChat);

    const { currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );
    const agents = renderedChat.tasks[0]?.[0]?.children || [];
    const agentA = agents.find((item) => item.resultMap?.toolCallId === "agent-a");
    const agentB = agents.find((item) => item.resultMap?.toolCallId === "agent-b");
    expect(agentA?.children?.map((child) => child.resultMap?.toolCallId)).toEqual(["grep-a"]);
    expect(agentB?.children?.map((child) => child.resultMap?.toolCallId)).toEqual(["grep-b"]);
  });

  it("subagent_progress 按 toolCallId 精确命中，不写到另一张 Agent 卡", () => {
    const currentChat = {
      sessionId: "session-progress-cross-1",
      requestId: "req-progress-cross-1",
      query: "并行探索",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "agent-b",
      taskId: "task-progress-cross-1",
      toolCallId: "agent-a",
      toolName: "Agent",
      input: {
        description: "探前端",
        prompt: "scan ui/",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "agent-b-real",
      taskId: "task-progress-cross-1",
      toolCallId: "agent-b",
      toolName: "Agent",
      input: {
        description: "探后端",
        prompt: "scan api/",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);
    combineData({
      messageType: "task",
      messageId: "prog-b",
      taskId: "task-progress-cross-1",
      taskOrder: 1,
      messageOrder: 3,
      resultMap: {
        messageType: "subagent_progress",
        messageId: "prog-b",
        messageTime: "1714041600600",
        kind: "heartbeat",
        phase: "working",
        status: "running",
        parentToolUseId: "agent-b",
        agentId: "sub-b",
        agentType: "Explore",
        description: "探后端",
        elapsedMs: 2000,
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData, currentChat);

    const group = currentChat.multiAgent.tasks[0] || [];
    const agentA = group.find((task) => task.resultMap?.toolCallId === "agent-a");
    const agentB = group.find((task) => task.resultMap?.toolCallId === "agent-b");
    expect(agentB?.resultMap?.subAgentProgressLines?.length).toBeGreaterThan(0);
    expect(agentA?.resultMap?.subAgentProgressLines).toBeUndefined();
  });

  it("弱别名不得把子工具挂到另一张 Agent 卡", () => {
    const currentChat = {
      sessionId: "session-weak-alias-1",
      requestId: "req-weak-alias-1",
      query: "并行探索",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "agent-b",
      taskId: "task-weak-alias-1",
      toolCallId: "agent-a",
      toolName: "Agent",
      input: {
        description: "探前端",
        prompt: "scan ui/",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "agent-b-real",
      taskId: "task-weak-alias-1",
      toolCallId: "agent-b",
      toolName: "Agent",
      input: {
        description: "探后端",
        prompt: "scan api/",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "child-b",
      taskId: "task-weak-alias-1",
      toolCallId: "grep-b",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "agent-b",
    }), currentChat);

    const { currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );
    const agents = renderedChat.tasks[0]?.[0]?.children || [];
    const agentA = agents.find((item) => item.resultMap?.toolCallId === "agent-a");
    const agentB = agents.find((item) => item.resultMap?.toolCallId === "agent-b");
    expect(agentA?.children || []).toEqual([]);
    expect(agentB?.children?.map((child) => child.resultMap?.toolCallId)).toEqual(["grep-b"]);
  });

  it("liveText 更新会换掉父卡对象", () => {
    const currentChat = {
      sessionId: "session-live-replace-1",
      requestId: "req-live-replace-1",
      query: "探索",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "agent-live",
      taskId: "task-live-replace-1",
      toolCallId: "agent-live",
      toolName: "Agent",
      input: { prompt: "scan ui/", subagent_type: "Explore" },
      status: "running",
    }), currentChat);

    const progress = (text: string): MESSAGE.EventData => ({
      messageType: "task",
      messageId: "prog-live",
      taskId: "task-live-replace-1",
      taskOrder: 1,
      messageOrder: 2,
      resultMap: {
        messageType: "subagent_progress",
        messageId: "prog-live",
        messageTime: "1714041600600",
        kind: "text",
        text,
        status: "running",
        parentToolUseId: "agent-live",
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData);

    combineData(progress("abc"), currentChat);
    const before = currentChat.multiAgent.tasks[0][0];
    combineData(progress("xyz"), currentChat);
    const after = currentChat.multiAgent.tasks[0][0];
    expect(after).not.toBe(before);
    expect(after.resultMap?.subAgentLiveText).toBe("abcxyz");
  });

  it("有 parentToolUseId 但父 Agent 永不出现时，子工具不得进入主时间线", () => {
    const currentChat = {
      sessionId: "session-subagent-orphan-1",
      requestId: "req-subagent-orphan-1",
      query: "探索代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "orphan-grep-1",
      taskId: "task-orphan-1",
      toolCallId: "orphan-grep-call",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "missing-parent-agent",
    }), currentChat);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(0);
    const timelineChildren = renderedChat.tasks[0]?.[0]?.children || [];
    expect(timelineChildren).toHaveLength(0);
  });

  it("后台 Agent 二次 tool_result 应覆盖 observation 并离开 running", () => {
    const currentChat = {
      sessionId: "session-bg-settle-1",
      requestId: "req-bg-settle-1",
      query: "后台探索",
      files: [],
      forceStop: false,
      loading: false,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "bg-agent-call",
      taskId: "task-bg-1",
      toolCallId: "bg-agent-call",
      toolName: "Agent",
      input: {
        description: "后台探查",
        prompt: "scan",
        subagent_type: "Explore",
        run_in_background: true,
      },
      status: "running",
    }), currentChat);

    combineData({
      messageType: "task",
      messageId: "bg-agent-call",
      taskId: "task-bg-1",
      taskOrder: 1,
      messageOrder: 2,
      resultMap: {
        messageType: "tool_result",
        messageId: "bg-agent-call",
        messageTime: "1714041600500",
        isFinal: true,
        finish: true,
        run_in_background: true,
        toolResult: {
          toolName: "Agent",
          toolCallId: "bg-agent-call",
          toolParam: {
            description: "后台探查",
            prompt: "scan",
            subagent_type: "Explore",
            run_in_background: true,
          },
          toolResult: JSON.stringify({
            status: "running",
            run_in_background: true,
            description: "后台探查",
          }),
        },
      },
    } as unknown as MESSAGE.EventData, currentChat);

    combineData({
      messageType: "task",
      messageId: "bg-agent-call",
      taskId: "task-bg-1",
      taskOrder: 1,
      messageOrder: 3,
      resultMap: {
        messageType: "tool_result",
        messageId: "bg-agent-call",
        messageTime: "1714041600999",
        isFinal: true,
        finish: true,
        run_in_background: true,
        status: "success",
        toolResult: {
          toolName: "Agent",
          toolCallId: "bg-agent-call",
          toolParam: {
            description: "后台探查",
            prompt: "scan",
            subagent_type: "Explore",
            run_in_background: true,
          },
          toolResult: JSON.stringify({
            status: "completed",
            run_in_background: true,
            description: "后台探查",
            content: "探查完成",
            totalDurationMs: 1200,
          }),
        },
      },
    } as unknown as MESSAGE.EventData, currentChat);

    const { taskList } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );
    expect(taskList).toHaveLength(1);
    const resultMap = taskList[0].resultMap as Record<string, unknown>;
    const observation = String(
      taskList[0].toolResult?.toolResult || resultMap.toolResult || ""
    );
    expect(observation).toContain("completed");
    expect(observation).not.toContain("\"status\":\"running\"");
  });

  it("subagent_progress 先于父 Agent 卡到达时暂存，父卡出现后再挂上", () => {
    const currentChat = {
      sessionId: "session-progress-pending-1",
      requestId: "req-progress-pending-1",
      query: "探索代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData({
      messageType: "task",
      messageId: "prog-early-1",
      taskId: "task-progress-pending-1",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        messageType: "subagent_progress",
        messageId: "prog-early-1",
        messageTime: "1714041600400",
        kind: "heartbeat",
        phase: "working",
        status: "running",
        parentToolUseId: "parent-agent-pending",
        agentId: "sub-pending-1",
        agentType: "Explore",
        description: "搜索 API",
        elapsedMs: 1200,
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData, currentChat);

    expect(currentChat.multiAgent.tasks).toHaveLength(0);

    combineData(createToolCallEvent({
      messageId: "parent-agent-pending",
      taskId: "task-progress-pending-1",
      toolCallId: "parent-agent-pending",
      toolName: "Agent",
      input: {
        description: "搜索 API",
        prompt: "find endpoints",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);

    const parentFact = currentChat.multiAgent.tasks[0]?.find(
      (task) =>
        (task.resultMap?.toolCallId || task.messageId) === "parent-agent-pending"
    );
    expect(parentFact?.resultMap?.subAgentProgressLines?.length).toBeGreaterThan(0);
    expect(parentFact?.resultMap?.parentToolUseId).toBeUndefined();
  });

  it("subagent_progress 后父 Agent 仍留在 taskList，且不写入自身 parentToolUseId", () => {
    const currentChat = {
      sessionId: "session-progress-parent-1",
      requestId: "req-progress-parent-1",
      query: "探索代码",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "parent-agent-call",
      taskId: "task-progress-1",
      toolCallId: "parent-agent-call",
      toolName: "Agent",
      input: {
        description: "搜索 API",
        prompt: "find endpoints",
        subagent_type: "Explore",
      },
      status: "running",
    }), currentChat);

    combineData({
      messageType: "task",
      messageId: "prog-1",
      taskId: "task-progress-1",
      taskOrder: 1,
      messageOrder: 2,
      resultMap: {
        messageType: "subagent_progress",
        messageId: "prog-1",
        messageTime: "1714041600500",
        kind: "heartbeat",
        phase: "working",
        status: "running",
        parentToolUseId: "parent-agent-call",
        agentId: "sub-1",
        agentType: "Explore",
        description: "搜索 API",
        elapsedMs: 3000,
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData, currentChat);

    combineData(createToolCallEvent({
      messageId: "child-grep-1",
      taskId: "task-progress-1",
      toolCallId: "child-grep-call",
      toolName: "workspace_grep",
      input: { pattern: "Controller" },
      status: "running",
      parentToolUseId: "parent-agent-call",
    }), currentChat);

    const parentFact = currentChat.multiAgent.tasks[0]?.find(
      (task) =>
        (task.resultMap?.toolCallId || task.messageId) === "parent-agent-call"
    );
    expect(parentFact?.resultMap?.parentToolUseId).toBeUndefined();
    expect(parentFact?.resultMap?.subAgentProgressLines?.length).toBeGreaterThan(0);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(1);
    expect(taskList[0].resultMap?.toolName || taskList[0].toolResult?.toolName).toBe("Agent");
    expect(taskList[0].children?.some((child) => child.resultMap?.toolName === "workspace_grep")).toBe(true);
    expect(renderedChat.tasks[0]?.[0]?.children?.[0]?.children?.length).toBe(1);
  });

  it("带 parentToolUseId 的 result 挂到子 Agent 工作区，不覆盖主对话终答", () => {
    const currentChat = {
      sessionId: "session-subagent-result-1",
      requestId: "req-subagent-result-1",
      query: "做个页面",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "agent-call-1",
      taskId: "task-sub-result-1",
      toolCallId: "parent-agent-call",
      toolName: "Agent",
      input: {
        description: "制作交互式 HTML",
        prompt: "make html",
        subagent_type: "general-purpose",
      },
      status: "success",
      isFinal: true,
    }), currentChat);

    combineData({
      messageType: "task",
      messageId: "sub-final-1",
      taskId: "task-sub-result-1",
      taskOrder: 2,
      messageOrder: 1,
      resultMap: {
        requestId: "req-subagent-result-1",
        messageId: "sub-final-1",
        messageType: "result",
        messageTime: "1714041600999",
        finish: true,
        isFinal: true,
        result: "页面已经生成完毕。",
        taskSummary: "页面已经生成完毕。",
        parentToolUseId: "parent-agent-call",
        resultMap: { parentToolUseId: "parent-agent-call" },
      } as unknown as MESSAGE.Task,
    } as unknown as MESSAGE.EventData, currentChat);

    const { currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(renderedChat.conclusion).toBeUndefined();
    const agentCard = renderedChat.tasks[0]?.[0]?.children?.[0];
    expect(agentCard?.resultMap?.toolName || agentCard?.toolResult?.toolName).toBe("Agent");
    expect(agentCard?.children?.some((child) => child.messageType === "result")).toBe(true);
    expect(
      agentCard?.children?.find((child) => child.messageType === "result")?.result
    ).toContain("页面已经生成完毕");
  });

  it("tool_call 阶段会立即生成可见的工具调用占位卡片", () => {
    const currentChat = {
      sessionId: "session-tool-call-1",
      requestId: "req-tool-call-1",
      query: "读取风险日报",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent(), currentChat);

    const { taskList, currentChat: renderedChat } = handleTaskData(
      currentChat,
      false,
      currentChat.multiAgent
    );

    expect(taskList).toHaveLength(1);
    expect(taskList[0].messageType).toBe("tool_call");
    expect(buildAction(taskList[0])).toMatchObject({
      action: "正在调用工具",
      tool: "file_tool",
      name: "风险日报.md",
    });
    expect(renderedChat.tasks[0]?.[0]?.children?.[0]?.messageType).toBe("tool_call");
  });

  it("相同 tool_call messageId 的终态更新应覆盖状态而不是追加新卡片", () => {
    const currentChat = {
      sessionId: "session-tool-call-2",
      requestId: "req-tool-call-2",
      query: "读取风险日报",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "tool-call-msg-2",
      taskId: "task-tool-call-2",
      toolCallId: "tool-call-file-002",
      status: "running",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "tool-call-msg-2",
      taskId: "task-tool-call-2",
      toolCallId: "tool-call-file-002",
      status: "success",
      isFinal: true,
      summary: "file_tool 调用完成",
    }), currentChat);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(1);
    expect(taskList[0].resultMap.status).toBe("success");
    expect(taskList[0].resultMap.isFinal).toBe(true);
    expect(taskList[0].resultMap.summary).toBe("file_tool 调用完成");
  });

  it("工具结果到达后应替换对应的 tool_call 占位卡片", () => {
    const currentChat = {
      sessionId: "session-tool-call-3",
      requestId: "req-tool-call-3",
      query: "读取风险日报",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "tool-call-msg-3",
      taskId: "task-tool-call-3",
      toolCallId: "tool-call-file-003",
    }), currentChat);
    combineData(createFileEvent({
      messageId: "file-msg-3",
      taskId: "task-tool-call-3",
      toolCallId: "tool-call-file-003",
    }), currentChat);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(1);
    expect(taskList[0].messageType).toBe("file");
    expect(buildAction(taskList[0])).toMatchObject({
      action: "读取文件",
      name: "风险日报.md",
    });
  });

  it("WebSearch 和 Webfetch 的完成结果不应继续显示正在调用", () => {
    const webSearchTask = createToolResultEvent({ toolName: "web_search" })
      .resultMap as unknown as CHAT.Task;
    const webfetchTask = createToolResultEvent({ toolName: "webfetch" })
      .resultMap as unknown as CHAT.Task;

    expect(buildAction(webSearchTask)).toMatchObject({
      action: "工具调用完成",
      tool: "web_search",
    });
    expect(buildAction(webfetchTask)).toMatchObject({
      action: "工具调用完成",
      tool: "webfetch",
    });
  });

  it("已有工具结果卡片后，tool_call 终态回包不应再次追加新卡片", () => {
    const currentChat = {
      sessionId: "session-tool-call-4",
      requestId: "req-tool-call-4",
      query: "读取风险日报",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolCallEvent({
      messageId: "tool-call-msg-4",
      taskId: "task-tool-call-4",
      toolCallId: "tool-call-file-004",
      status: "running",
    }), currentChat);
    combineData(createToolResultEvent({
      messageId: "tool-result-msg-4",
      taskId: "task-tool-call-4",
      toolCallId: "tool-call-file-004",
      toolName: "web_search",
      query: "风险日报",
    }), currentChat);
    combineData(createToolCallEvent({
      messageId: "tool-call-msg-4",
      taskId: "task-tool-call-4",
      toolCallId: "tool-call-file-004",
      status: "success",
      isFinal: true,
      summary: "web_search 调用完成",
    }), currentChat);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(1);
    expect(taskList[0].messageType).toBe("tool_result");
    expect(taskList[0].toolResult?.toolCallId).toBe("tool-call-file-004");
  });

  it("image_generation 缺少 toolCallId 时不应错误合并到其他结果卡片", () => {
    const currentChat = {
      sessionId: "session-image-tool-1",
      requestId: "req-image-tool-1",
      query: "生成两张不同图片",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    } as CHAT.ChatItem;

    combineData(createToolResultEvent({
      messageId: "image-tool-result-1",
      taskId: "task-image-tool-1",
      toolCallId: "tool-call-image-001",
      toolName: "image_generation_tool",
      query: "第一张图",
    }), currentChat);
    combineData(createFileEvent({
      messageId: "image-file-1",
      taskId: "task-image-tool-1",
      toolCallId: "tool-call-image-001",
      command: "生成图片",
      fileName: "first-image.png",
    }), currentChat);

    combineData(createToolResultEvent({
      messageId: "image-tool-result-2",
      taskId: "task-image-tool-1",
      toolCallId: "tool-call-image-002",
      toolName: "image_generation_tool",
      query: "第二张图",
    }), currentChat);
    combineData(createFileEvent({
      messageId: "image-file-2",
      taskId: "task-image-tool-1",
      toolCallId: null,
      command: "生成图片",
      fileName: "second-image.png",
    }), currentChat);

    const { taskList } = handleTaskData(currentChat, false, currentChat.multiAgent);

    expect(taskList).toHaveLength(3);
    expect(taskList[0].messageType).toBe("tool_result");
    expect(getPrimaryTaskFile(taskList[0])?.name).toBe("first-image.png");
    expect(taskList[1].messageType).toBe("tool_result");
    expect(getPrimaryTaskFile(taskList[1])).toBeUndefined();
    expect(taskList[2].messageType).toBe("file");
    expect(getPrimaryTaskFile(taskList[2])?.name).toBe("second-image.png");
  });
});

describe("chat context_usage", () => {
  const createChat = () =>
    ({
      sessionId: "session-ctx-1",
      requestId: "req-ctx-1",
      query: "你好",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    }) as CHAT.ChatItem;

  it("解析嵌套 resultMap 中的真实上下文用量（实时 SSE）", () => {
    const chat = createChat();
    combineData(
      {
        messageOrder: 1,
        messageType: "task",
        messageId: "msg-ctx-1",
        taskId: "task-ctx-1",
        taskOrder: 1,
        resultMap: {
          messageType: "context_usage",
          requestId: "req-ctx-1",
          messageId: "msg-ctx-1",
          resultMap: {
            max: 200000,
            messageType: "context_usage",
          },
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.contextUsage).toBeUndefined();
  });

  it("兼容扁平 resultMap（无嵌套）", () => {
    const chat = createChat();
    combineData(
      {
        messageOrder: 1,
        messageType: "task",
        messageId: "msg-ctx-2",
        taskId: "task-ctx-1",
        taskOrder: 2,
        resultMap: {
          messageType: "context_usage",
          max: 128000,
          promptTokens: 6900,
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.contextUsage?.max).toBe(128000);
    expect(chat.contextUsage?.promptTokens).toBe(6900);
  });

  it("保留后端下发的上下文分段，供 ContextMeter 展示", () => {
    const chat = createChat();
    combineData(
      {
        messageOrder: 1,
        messageType: "task",
        messageId: "msg-ctx-segments",
        taskId: "task-ctx-1",
        taskOrder: 5,
        resultMap: {
          messageType: "context_usage",
          max: 200000,
          sys: 3200,
          tools: 6400,
          history: 42000,
          promptTokens: 52800,
          source: "measured",
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.contextUsage).toMatchObject({
      max: 200000,
      promptTokens: 52800,
      sys: 3200,
      tools: 6400,
      history: 42000,
    });
  });

  it("解析响应 handler 产生的多层 resultMap 包装", () => {
    const chat = createChat();
    combineData(
      {
        messageOrder: 1,
        messageType: "task",
        messageId: "msg-ctx-3",
        taskId: "task-ctx-1",
        taskOrder: 3,
        resultMap: {
          messageType: "context_usage",
          resultMap: {
            messageType: "context_usage",
            resultMap: {
              max: 128000,
            },
          },
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.contextUsage).toBeUndefined();
  });

  it("只保留真实 prompt_tokens，不接受 used 估算值", () => {
    const chat = createChat();
    combineData(
      {
        messageOrder: 1,
        messageType: "task",
        messageId: "msg-ctx-4",
        taskId: "task-ctx-1",
        taskOrder: 4,
        resultMap: {
          messageType: "context_usage",
          max: 200000,
          used: 20000,
          estimatedTotal: 10000,
          promptTokens: 20000,
          source: "measured",
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.contextUsage).toMatchObject({
      max: 200000,
      promptTokens: 20000,
    });
    expect(chat.contextUsage).not.toHaveProperty("used");
    expect(chat.contextUsage).not.toHaveProperty("estimatedTotal");
  });

  it("estimate 事件不会覆盖上一轮真实上下文快照", () => {
    const chat = createChat();
    chat.contextUsage = {
      max: 200000,
      promptTokens: 24000,
    };

    combineData(
      {
        messageType: "task",
        resultMap: {
          messageType: "context_usage",
          max: 200000,
          used: 12000,
          source: "estimate",
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.contextUsage).toEqual({
      max: 200000,
      promptTokens: 24000,
    });
  });
});

describe("chat agent_stream conclusion", () => {
  const createAgentStreamEvent = (content: string, isFinal: boolean) =>
    ({
      messageType: "task",
      messageId: "stream-message-1",
      taskId: "stream-task-1",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-stream-1",
        messageId: "stream-message-1",
        messageType: "agent_stream",
        messageTime: "1714041609000",
        isFinal,
        finish: isFinal,
        result: content,
      },
    }) as unknown as MESSAGE.EventData;

  const createChat = () =>
    ({
      sessionId: "session-stream-1",
      requestId: "req-stream-1",
      query: "做个界面",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    }) as CHAT.ChatItem;

  it("增量帧逐段追加进结论区，供 openui 流式渲染", () => {
    const chat = createChat();
    combineData(createAgentStreamEvent("]]>openui:content", false), chat);
    combineData(createAgentStreamEvent("\nroot = Col([])", false), chat);

    expect(chat.conclusion?.messageType).toBe("agent_stream");
    expect(chat.conclusion?.result).toBe("]]>openui:content\nroot = Col([])");
    expect(chat.conclusion?.isFinal).toBe(false);
  });

  it("isFinal 快照整体替换而不是追加，避免正文重复一遍", () => {
    const chat = createChat();
    const full = "]]>openui:content\nroot = Col([])\n]]>openui:end";
    combineData(createAgentStreamEvent("]]>openui:content\nroot = Col([])", false), chat);
    combineData(createAgentStreamEvent(full, true), chat);

    expect(chat.conclusion?.result).toBe(full);
    expect(chat.conclusion?.resultMap.taskSummary).toBe(full);
    expect(chat.conclusion?.isFinal).toBe(true);
    expect(chat.conclusion?.finish).toBe(true);
  });

  it("首帧即 isFinal 也正确建立结论", () => {
    const chat = createChat();
    combineData(createAgentStreamEvent("root = Col([])", true), chat);

    expect(chat.conclusion?.messageType).toBe("agent_stream");
    expect(chat.conclusion?.result).toBe("root = Col([])");
    expect(chat.conclusion?.isFinal).toBe(true);
  });
});

describe("chat agent_stream 行模型（对齐 ZCode）", () => {
  const createStreamEvent = (
    content: string,
    isFinal: boolean,
    moreRounds?: boolean,
    messageId = "stream-message-1"
  ) =>
    ({
      messageType: "task",
      messageId,
      taskId: "stream-task-1",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-row-1",
        messageId,
        messageType: "agent_stream",
        messageTime: "1714041609000",
        isFinal,
        finish: isFinal,
        moreRounds,
        result: content,
      },
    }) as unknown as MESSAGE.EventData;

  const createChat = () =>
    ({
      sessionId: "session-row-1",
      requestId: "req-row-1",
      query: "做个界面",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    }) as CHAT.ChatItem;

  it("中间轮发言封口成时间线上独立的助手文本行", () => {
    const chat = createChat();
    combineData(createStreamEvent("我先查组件目录", true, true, "round-1"), chat);

    expect(chat.conclusion).toBeUndefined();
    const sealed = chat.multiAgent.tasks.at(-1)?.[0];
    expect(sealed?.messageType).toBe("agent_stream");
    expect(sealed?.result).toBe("我先查组件目录");
    expect(sealed?.isFinal).toBe(true);
  });

  it("同一 isFinal 快照重复投递只保留一条助手回复", () => {
    const chat = createChat();
    combineData(createStreamEvent("我先查组件目录", true, true, "round-1"), chat);
    combineData(createStreamEvent("我先查组件目录", true, true, "round-1"), chat);

    const rows = chat.multiAgent.tasks
      .flat()
      .filter((row) => row.messageType === "agent_stream");
    expect(rows).toHaveLength(1);
  });

  it("中间轮助手回复封口时插在本轮工具卡之前", () => {
    const chat = createChat();
    combineData(createStreamEvent("我先查组件目录", false, true, "round-1"), chat);
    combineData(
      {
        messageType: "task",
        messageId: "stream-tool-1",
        taskId: "stream-task-1",
        taskOrder: 1,
        messageOrder: 1,
        resultMap: {
          requestId: "req-row-1",
          messageId: "stream-tool-1",
          messageType: "tool_call_delta",
          messageTime: "1714041609100",
          finish: false,
          isFinal: false,
          resultMap: {
            messageType: "tool_call_delta",
            isFinal: false,
            status: "streaming",
            toolName: "code_execute",
            toolCallId: "stream-tool-1",
            streamToolKey: "stream-tool-1",
            argumentsText: '{"code":"1',
            argumentsRaw: '{"code":"1',
          },
        },
      } as unknown as MESSAGE.EventData,
      chat
    );
    combineData(createStreamEvent("我先查组件目录", true, true, "round-1"), chat);

    const kinds = chat.multiAgent.tasks.flat().map((row) => row.messageType);
    expect(kinds).toEqual(["agent_stream", "tool_call"]);
  });

  it("llm_retry 清空未完成的流式正文，避免与新 attempt 重复", () => {
    const chat = createChat();
    combineData(createStreamEvent("第一段正文", false, true, "round-x"), chat);
    expect(chat.conclusion?.result).toBe("第一段正文");

    combineData(
      {
        messageType: "task",
        messageId: "retry-1",
        taskId: "stream-task-1",
        messageOrder: 2,
        resultMap: {
          messageType: "llm_retry",
          isFinal: false,
          resultMap: {
            attempt: 2,
            maxAttempts: 3,
            message: "模型请求失败，正在重试（第 2/3 次）…",
          },
        },
      } as unknown as MESSAGE.EventData,
      chat
    );

    expect(chat.conclusion).toBeUndefined();

    combineData(createStreamEvent("第一段正文", true, true, "round-x"), chat);
    const rows = chat.multiAgent.tasks
      .flat()
      .filter((row) => row.messageType === "agent_stream");
    expect(rows).toHaveLength(1);
    expect(rows[0].result).toBe("第一段正文");
  });

  it("终轮发言留在结论区，不进时间线", () => {
    const chat = createChat();
    combineData(createStreamEvent("]]>openui:content\nroot = Col([])", true, false, "round-2"), chat);

    expect(chat.multiAgent.tasks).toHaveLength(0);
    expect(chat.conclusion?.result).toBe("]]>openui:content\nroot = Col([])");
    expect(chat.conclusion?.isFinal).toBe(true);
  });

  it("多轮循环：中间轮进时间线、终轮留在结论区，过程轨迹完整", () => {
    const chat = createChat();
    combineData(createStreamEvent("先调研", true, true, "round-1"), chat);
    combineData(createStreamEvent("正在生成界面", false, undefined, "round-2"), chat);
    combineData(createStreamEvent("正在生成界面…完成", true, false, "round-2"), chat);

    const sealed = chat.multiAgent.tasks.at(-1)?.[0];
    expect(sealed?.result).toBe("先调研");
    expect(chat.conclusion?.result).toBe("正在生成界面…完成");
  });

  it("settleRootResultConclusion：有流式段时只并元数据，不覆盖正文", () => {
    const chat = createChat();
    combineData(createStreamEvent("]]>openui:content\nroot = Col([])", true, false, "round-2"), chat);

    const resultEvent = {
      messageType: "task",
      messageId: "result-message-1",
      taskId: "result-task-1",
      taskOrder: 9,
      messageOrder: 9,
      resultMap: {
        requestId: "req-row-1",
        messageId: "result-message-1",
        messageType: "result",
        messageTime: "1714041610000",
        isFinal: true,
        result: "]]>openui:content\nroot = Col([])",
        taskSummary: "]]>openui:content\nroot = Col([])",
        fileList: [{ fileName: "a.ts" }],
      },
    } as unknown as MESSAGE.EventData;

    const merged = settleRootResultConclusion(chat, resultEvent);
    expect(merged).toBe(true);
    expect(chat.conclusion?.result).toBe("]]>openui:content\nroot = Col([])");
    expect(chat.conclusion?.isFinal).toBe(true);
    expect(chat.conclusion?.resultMap.fileList).toEqual([{ fileName: "a.ts" }]);
  });

  it("settleRootResultConclusion：没有流式段时返回 false，调用方走原赋值", () => {
    const chat = createChat();
    expect(settleRootResultConclusion(chat, createStreamEvent("x", true, false))).toBe(false);
  });
});

describe("agent_stream 子 agent 透传防御", () => {
  const createNestedStreamEvent = (content: string, isFinal: boolean) =>
    ({
      messageType: "task",
      messageId: "child-stream-1",
      taskId: "child-task-1",
      taskOrder: 2,
      messageOrder: 2,
      resultMap: {
        requestId: "req-row-1",
        messageId: "child-stream-1",
        messageType: "agent_stream",
        messageTime: "1714041611000",
        isFinal,
        finish: isFinal,
        result: content,
        // SubAgentPrinter 打的嵌套标签（BaseAgentStreamEventHandler 镜像进顶层与 resultMap）
        parentToolUseId: "toolu-parent-1",
        subAgentId: "child-1",
        subAgentType: "research",
      },
    }) as unknown as MESSAGE.EventData;

  const createChat = () =>
    ({
      sessionId: "session-nested-1",
      requestId: "req-row-1",
      query: "做个界面",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    }) as CHAT.ChatItem;

  it("带 parentToolUseId 的 agent_stream 不写主结论区，转成嵌套过程卡", () => {
    const chat = createChat();
    combineData(createNestedStreamEvent("子 agent 正在检索来源", true), chat);

    // 主结论区必须保持干净
    expect(chat.conclusion).toBeUndefined();
    // 过程文本挂进时间线（tool_thought 卡，与透传路径旧行为一致）
    const flattened = chat.multiAgent.tasks.flat();
    const thought = flattened.find((task) => task.messageType === "tool_thought");
    expect(thought?.toolThought).toBe("子 agent 正在检索来源");
  });
});

describe("React 循环真实帧序列：中间回复必须夹在工具之间", () => {
  const streamFrame = (
    content: string,
    isFinal: boolean,
    moreRounds: boolean,
    messageId: string,
    taskId: string
  ) =>
    ({
      messageType: "task",
      messageId,
      taskId,
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-react-1",
        messageId,
        messageType: "agent_stream",
        messageTime: "1714041609000",
        isFinal,
        finish: isFinal,
        moreRounds,
        result: content,
      },
    }) as unknown as MESSAGE.EventData;

  const toolFrame = (
    name: string,
    toolCallId: string,
    taskId: string,
    messageId: string
  ) =>
    ({
      messageType: "task",
      messageId,
      taskId,
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-react-1",
        messageId,
        messageType: "tool_call",
        messageTime: "1714041610000",
        isFinal: true,
        finish: true,
        toolCallId,
        toolResult: { toolName: name },
        resultMap: { toolName: name },
      },
    }) as unknown as MESSAGE.EventData;

  const createChat = () =>
    ({
      sessionId: "session-react-1",
      requestId: "req-react-1",
      query: "做个界面",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    }) as CHAT.ChatItem;

  it("中间回复穿插在两个工具卡片之间，而不是堆在底部", () => {
    const chat = createChat();
    // React 循环：正文(中间轮) -> Write -> 正文(中间轮) -> Read
    combineData(streamFrame("我会做成单文件、可直接打开的炫酷交互页。", true, true, "r1", "t1"), chat);
    combineData(toolFrame("Write", "c1", "t1", "m1"), chat);
    combineData(streamFrame("正在生成单文件页面，并把适配一起写入。", true, true, "r2", "t1"), chat);
    combineData(toolFrame("Read", "c2", "t1", "m2"), chat);

    const derived = handleTaskData(chat, false, chat.multiAgent);
    const rows = (derived.currentChat.tasks || [])
      .flat()
      .flatMap((container) => container.children || []);

    const flow = rows.map((row) =>
      row.messageType === "agent_stream"
        ? `reply:${row.result}`
        : row.messageType === "tool_call"
          ? `tool:${row.toolResult?.toolName}`
          : `${row.messageType}`
    );

    expect(flow).toEqual([
      "reply:我会做成单文件、可直接打开的炫酷交互页。",
      "tool:Write",
      "reply:正在生成单文件页面，并把适配一起写入。",
      "tool:Read",
    ]);
  });
});

describe("实时轮次归位：到达顺序不影响正文与工具的相对位置", () => {
  const streamFrame = (
    content: string,
    options: {
      messageId: string;
      round?: number;
      moreRounds?: boolean;
      taskId?: string;
    }
  ) =>
    ({
      messageType: "task",
      messageId: options.messageId,
      taskId: options.taskId || "t1",
      taskOrder: 1,
      messageOrder: 1,
      resultMap: {
        requestId: "req-round",
        messageId: options.messageId,
        messageType: "agent_stream",
        messageTime: "1714041609000",
        isFinal: true,
        finish: true,
        moreRounds: options.moreRounds ?? true,
        ...(options.round !== undefined
          ? { llmInvocationId: options.round }
          : {}),
        result: content,
      },
    }) as unknown as MESSAGE.EventData;

  const toolFrame = (
    name: string,
    toolCallId: string,
    options: { round?: number; taskId?: string } = {}
  ) =>
    ({
      messageType: "task",
      messageId: toolCallId,
      taskId: options.taskId || "t1",
      taskOrder: 1,
      messageOrder: 1,
      toolResult: { toolName: name },
      resultMap: {
        requestId: "req-round",
        messageId: toolCallId,
        messageType: "tool_call",
        messageTime: "1714041610000",
        isFinal: true,
        finish: true,
        toolCallId,
        toolName: name,
        toolResult: { toolName: name },
        resultMap: { toolName: name },
        ...(options.round !== undefined
          ? { llmInvocationId: options.round }
          : {}),
      },
    }) as unknown as MESSAGE.EventData;

  const createChat = () =>
    ({
      sessionId: "session-round",
      requestId: "req-round",
      query: "做个界面",
      files: [],
      forceStop: false,
      loading: true,
      tasks: [],
      timeline: [],
      multiAgent: { tasks: [] },
    }) as CHAT.ChatItem;

  const flowOf = (chat: CHAT.ChatItem) =>
    (handleTaskData(chat, false, chat.multiAgent).currentChat.tasks || [])
      .flat()
      .flatMap((container) => container.children || [])
      .map((row) =>
        row.messageType === "agent_stream"
          ? `reply:${row.result}`
          : row.messageType === "tool_call"
            ? `tool:${row.toolResult?.toolName}`
            : row.messageType
      );

  it("工具帧先到、正文后到，正文仍回到本轮工具之前", () => {
    const chat = createChat();
    combineData(toolFrame("Write", "c1", { round: 5 }), chat);
    combineData(toolFrame("Read", "c2", { round: 5 }), chat);
    combineData(streamFrame("R1", { messageId: "r1", round: 5 }), chat);

    expect(flowOf(chat)).toEqual(["reply:R1", "tool:Write", "tool:Read"]);
  });

  it("两轮都先到工具、后到正文时，正文仍各自回到本轮开头", () => {
    const chat = createChat();
    combineData(toolFrame("Write", "c1", { round: 5 }), chat);
    combineData(toolFrame("Read", "c2", { round: 5 }), chat);
    combineData(toolFrame("Edit", "c3", { round: 6 }), chat);
    combineData(toolFrame("Bash", "c4", { round: 6 }), chat);
    combineData(streamFrame("R1", { messageId: "r1", round: 5 }), chat);
    combineData(streamFrame("R2", { messageId: "r2", round: 6 }), chat);

    expect(flowOf(chat)).toEqual([
      "reply:R1",
      "tool:Write",
      "tool:Read",
      "reply:R2",
      "tool:Edit",
      "tool:Bash",
    ]);

    // 步骤分组不能被错位的正文合并成一组。
    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: 0,
    });
    expect(
      model.segments
        .filter((segment) => segment.type === "group")
        .map((segment) =>
          segment.type === "group" ? segment.group.stepCount : 0
        )
    ).toEqual([2, 2]);
  });

  it("重复投递的正文快照与工具帧只保留一行", () => {
    const chat = createChat();
    const reply = streamFrame("R1", { messageId: "r1", round: 5 });
    const tool = toolFrame("Write", "c1", { round: 5 });
    combineData(reply, chat);
    combineData(tool, chat);
    combineData(reply, chat);
    combineData(tool, chat);

    expect(flowOf(chat)).toEqual(["reply:R1", "tool:Write"]);
  });

  it("实时流与账本回放使用不同 messageId 时，同一轮正文只保留一行", () => {
    const chat = createChat();
    combineData(streamFrame("R1", { messageId: "react:2", round: 20304 }), chat);
    combineData(
      streamFrame("R1", { messageId: "b9b573ad-62a5-4b76-a8e3-ddc12b8e96e9", round: 20304 }),
      chat
    );

    expect(flowOf(chat)).toEqual(["reply:R1"]);
  });

  it("同一轮两段不同正文按到达顺序排列，不互相插队", () => {
    const chat = createChat();
    combineData(streamFrame("R1", { messageId: "r1", round: 5 }), chat);
    combineData(streamFrame("R2", { messageId: "r2", round: 5 }), chat);

    expect(flowOf(chat)).toEqual(["reply:R1", "reply:R2"]);
  });

  it("工具参数帧与成功帧合并后仍保留轮次，正文插在合并后的卡片之前", () => {
    const chat = createChat();
    const delta = {
      messageType: "task",
      messageId: "stream:c1",
      taskId: "t1",
      messageOrder: 1,
      taskOrder: 1,
      resultMap: {
        messageType: "tool_call_delta",
        status: "streaming",
        toolName: "Write",
        toolCallId: "c1",
        streamToolKey: "stream:c1",
        argsStreaming: true,
        resultMap: {
          messageType: "tool_call_delta",
          status: "streaming",
          toolName: "Write",
          toolCallId: "c1",
          streamToolKey: "stream:c1",
          llmInvocationId: 5,
        },
      },
    } as unknown as MESSAGE.EventData;

    combineData(delta, chat);
    combineData(toolFrame("Write", "c1", { round: 5 }), chat);
    combineData(streamFrame("R1", { messageId: "r1", round: 5 }), chat);

    expect(flowOf(chat)).toEqual(["reply:R1", "tool:Write"]);
  });

  it("没有轮次信息时退回原有追加顺序，不猜位置", () => {
    const chat = createChat();
    combineData(toolFrame("Write", "c1"), chat);
    combineData(streamFrame("R1", { messageId: "r1" }), chat);

    expect(flowOf(chat)).toEqual(["tool:Write", "reply:R1"]);
  });
});

describe("mergeToolCallStreamingTask", () => {
  const tool = (
    resultMap: Record<string, unknown>,
    extra: Record<string, unknown> = {}
  ) =>
    ({
      // task 层 messageType 优先于 resultMap 内的，需要 delta 语义时用 extra 覆盖
      messageType: (extra.messageType as string) || "tool_call",
      messageId: "m1",
      toolCallId: "c1",
      resultMap,
      ...extra,
    }) as unknown as MESSAGE.Task;

  it("delta 帧把 argsStreaming 置真，并保留较长的一侧参数", () => {
    const prev = tool(
      { argumentsText: '{"a":1}' },
      { messageId: "stream-key" }
    );
    const next = tool(
      {
        argumentsText: '{"a":12}',
        streamToolKey: "stream-key",
      },
      { messageId: "stream-key", messageType: "tool_call_delta" }
    );
    const merged = mergeToolCallStreamingTask(prev, next);
    expect(merged.resultMap?.argsStreaming).toBe(true);
    expect(merged.resultMap?.argumentsText).toBe('{"a":12}');
    // 稳定 messageId：沿用 previous 上的流式卡 id
    expect(merged.messageId).toBe("stream-key");
  });

  it("参数回退时保留更长的 previous 文本", () => {
    const prev = tool({ argumentsText: '{"a":123456789}' });
    const next = tool({
      messageType: "tool_call_delta",
      argumentsText: '{"a":1}',
    });

    expect(mergeToolCallStreamingTask(prev, next).resultMap?.argumentsText).toBe(
      '{"a":123456789}'
    );
  });

  it("isFinal 或显式 false 时停止逐字", () => {
    const prev = tool({ argumentsText: "x", argsStreaming: true });
    const byFinal = mergeToolCallStreamingTask(
      prev,
      tool({ isFinal: true, argumentsText: "x" })
    );
    expect(byFinal.resultMap?.argsStreaming).toBe(false);

    const byFalse = mergeToolCallStreamingTask(
      prev,
      tool({ argsStreaming: false, argumentsText: "x" })
    );
    expect(byFalse.resultMap?.argsStreaming).toBe(false);
  });

  it("状态按 streaming→running→success 升级，不回退", () => {
    const running = mergeToolCallStreamingTask(
      tool({ status: "running" }),
      tool({ status: "streaming" })
    );
    expect(running.resultMap?.status).toBe("running");

    const success = mergeToolCallStreamingTask(
      tool({ status: "success" }),
      tool({ status: "running" })
    );
    expect(success.resultMap?.status).toBe("success");
  });

  it("delta 的 messageType 被统一成 tool_call，避免渲染分流", () => {
    const merged = mergeToolCallStreamingTask(
      tool({}),
      tool({ messageType: "tool_call_delta" })
    );
    expect(merged.resultMap?.messageType).toBe("tool_call");
  });

  it("MCP progress 原位合并，终态后清除进度字段", () => {
    const running = mergeToolCallStreamingTask(
      tool({ progressText: "处理中", progressPercent: 10 }),
      tool({
        progressText: "已完成 3/10",
        progressCurrent: 3,
        progressTotal: 10,
        progressPercent: 30,
      })
    );
    expect(running.resultMap?.progressText).toBe("已完成 3/10");
    expect(running.resultMap?.progressPercent).toBe(30);

    const finished = mergeToolCallStreamingTask(
      running,
      tool({ status: "success", isFinal: true, toolResult: "done" })
    );
    expect(finished.resultMap?.progressText).toBeUndefined();
    expect(finished.resultMap?.progressPercent).toBeUndefined();
  });

  it("旧历史没有 progress 字段时不会被注入默认进度", () => {
    const merged = mergeToolCallStreamingTask(
      tool({ status: "running", toolName: "mcp__filesystem__read_file" }),
      tool({ status: "running", toolName: "mcp__filesystem__read_file" })
    );
    expect(merged.resultMap?.progressText).toBeUndefined();
    expect(merged.resultMap?.progressPercent).toBeUndefined();
  });

  it("超时与取消属于终态，合并后清掉旧进度", () => {
    for (const terminalStatus of ["timeout", "cancelled", "canceled", "stopped"]) {
      const running = tool({
        status: "running",
        progressText: "处理中",
        progressPercent: 40,
      });
      const merged = mergeToolCallStreamingTask(
        running,
        tool({ status: terminalStatus })
      );

      expect(merged.resultMap?.status).toBe(terminalStatus);
      expect(merged.resultMap?.progressText).toBeUndefined();
      expect(merged.resultMap?.progressPercent).toBeUndefined();
    }
  });
});

describe("buildAction 的表查找安全性", () => {
  it("原型键不会命中原型方法", () => {
    // 直接下标会让这些键命中 Object.prototype 上的方法，返回 function。
    for (const key of ["toString", "constructor", "hasOwnProperty", "valueOf"]) {
      const result = buildAction({ messageType: key } as CHAT.Task);
      expect(typeof result).toBe("object");
      expect(result.action).toBe("正在调用工具");
      expect(result.tool).toBe(key);
    }
  });

  it("返回的是副本，改写不会污染模块级表", () => {
    const first = buildAction({ messageType: "session_tasks" } as CHAT.Task);
    first.name = "被改坏了";
    const second = buildAction({ messageType: "session_tasks" } as CHAT.Task);
    expect(second.name).toBe("Todo");
  });

  it("两次调用返回不同对象引用", () => {
    const a = buildAction({ messageType: "session_tasks" } as CHAT.Task);
    const b = buildAction({ messageType: "session_tasks" } as CHAT.Task);
    expect(a).not.toBe(b);
  });

  it("表内类型仍返回正确的固定文案", () => {
    expect(buildAction({ messageType: "ask_user_question" } as CHAT.Task)).toEqual({
      action: "等待你的回答",
      tool: "AskUserQuestion",
      name: "选择题",
    });
  });
});

describe("mergeToolCallStreamingTask 的状态排序安全性", () => {
  const tool = (status: string) =>
    ({
      messageType: "tool_call",
      messageId: "m1",
      resultMap: { status },
    }) as unknown as MESSAGE.Task;

  it("prev 是原型键时，真实状态能正常顶替它", () => {
    // 裸下标时 toolStatusRank("constructor") 返回 Object 构造函数，
    // 而 `2 >= Object` 恒为 false，于是 mergedStatus 保留 prev="constructor"，
    // 卡片会显示一个不是状态的垃圾值。
    // 修复后 rank 降级为 0，`2 >= 0` 成立，next 的真实状态胜出。
    const merged = mergeToolCallStreamingTask(
      tool("constructor"),
      tool("running")
    );
    expect(merged.resultMap?.status).toBe("running");
  });

  it("正常状态仍按 streaming < running < success 排序", () => {
    expect(
      mergeToolCallStreamingTask(tool("running"), tool("streaming")).resultMap?.status
    ).toBe("running");
    expect(
      mergeToolCallStreamingTask(tool("running"), tool("success")).resultMap?.status
    ).toBe("success");
    expect(
      mergeToolCallStreamingTask(tool("success"), tool("running")).resultMap?.status
    ).toBe("success");
  });
});

