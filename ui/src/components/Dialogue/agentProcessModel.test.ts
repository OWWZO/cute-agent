import { describe, expect, it } from "vitest";

import {
  buildAgentProcessSignature,
  deriveAgentProcessModel,
  parseMessageTimeMs,
  STEP_KIND_AFTER_SUBAGENT,
  STEP_KIND_BEFORE_SUBAGENT,
  resolveProcessStepKind,
} from "./agentProcessModel";
import { processTaskForRender } from "@/utils/chat/renderTasks";

const BASE_TIME_MS = 1714041600000;

function createChat(overrides?: Partial<CHAT.ChatItem>): CHAT.ChatItem {
  return {
    sessionId: "process-session",
    requestId: "process-request",
    query: "排查 JSON",
    files: [],
    forceStop: false,
    loading: false,
    tasks: [],
    timeline: [],
    multiAgent: { tasks: [] },
    startedAt: "1714041600000",
    finishedAt: "1714041612000",
    ...overrides,
  } as CHAT.ChatItem;
}

function tool(
  partial: Partial<CHAT.Task> & { messageType: string }
): CHAT.Task {
  const messageType = partial.messageType;
  return {
    ...partial,
    id: partial.id || partial.messageId || `${messageType}-id`,
    messageId: partial.messageId || partial.id || `${messageType}-mid`,
    messageType,
    messageTime: partial.messageTime || "1714041601000",
    finish: partial.finish,
    isFinal: partial.isFinal,
    resultMap: {
      isFinal: partial.resultMap?.isFinal ?? partial.isFinal ?? partial.finish,
      toolName: partial.resultMap?.toolName,
      ...(partial.resultMap || {}),
    },
    toolThought: partial.toolThought,
    toolResult: partial.toolResult,
    children: partial.children,
  } as CHAT.Task;
}

function timedInterval(startOffsetMs: number, endOffsetMs: number) {
  return {
    startedAt: String(BASE_TIME_MS + startOffsetMs),
    finishedAt: String(BASE_TIME_MS + endOffsetMs),
    durationMs: endOffsetMs - startOffsetMs,
    source: "ledger" as const,
  };
}

function workGroup(children: CHAT.Task[]): CHAT.ChatItem["tasks"] {
  return [[{ id: "container", children } as unknown as CHAT.Task]];
}

describe("agentProcessModel", () => {
  it("Deep Research 从空查询升级为首个查询时保持执行组身份", () => {
    const makeCards = (messageType: "extend" | "search") => {
      const task = {
        messageId: "deep-search-1",
        messageType: "deep_search",
        messageTime: messageType === "extend"
          ? "1714041601000"
          : "1714041602000",
        resultMap: {
          messageType,
          searchResult: {
            query: messageType === "search" ? ["查询一"] : [],
            docs: messageType === "search" ? [[]] : [],
          },
        },
      } as unknown as CHAT.Task;
      return processTaskForRender(task, "deep_search:deep-search-1:research");
    };
    const groupIdOf = (children: CHAT.Task[]) => {
      const model = deriveAgentProcessModel({
        chat: createChat({
          loading: true,
          tasks: [[{ id: "container", children } as unknown as CHAT.Task]],
        }),
        isPlanSolve: false,
        nowMs: BASE_TIME_MS + 3_000,
      });
      const group = model.segments.find((segment) => segment.type === "group");
      return group?.type === "group" ? group.group.id : undefined;
    };

    expect(groupIdOf(makeCards("extend"))).toBe(groupIdOf(makeCards("search")));
  });

  it("parses messageTime as ms", () => {
    expect(parseMessageTimeMs("1714041600000")).toBe(1714041600000);
    expect(parseMessageTimeMs("1714041600")).toBe(1714041600000);
  });

  it("classifies tool kinds from tool names", () => {
    expect(
      resolveProcessStepKind(
        tool({
          messageType: "tool_call",
          resultMap: {
            toolName: "Read",
            isFinal: true
          },
        })
      )
    ).toBe("read");
    expect(
      resolveProcessStepKind(
        tool({
          messageType: "tool_call",
          resultMap: {
            toolName: "Edit",
            isFinal: true
          },
        })
      )
    ).toBe("edit");
    expect(
      resolveProcessStepKind(
        tool({
          messageType: "tool_call",
          resultMap: {
            toolName: "Bash",
            isFinal: true
          },
        })
      )
    ).toBe("terminal");
    expect(
      resolveProcessStepKind(
        tool({
          messageType: "llm_reasoning",
          toolThought: "分析中"
        })
      )
    ).toBe("thinking");
    expect(
      resolveProcessStepKind(
        tool({
          messageType: "tool_thought",
          toolThought: "我先读文件"
        })
      )
    ).toBe("assistant_reply");
  });

  it("splits by assistant reply: thinking → reply → tool groups", () => {
    const chat = createChat({
      loading: false,
      startedAt: "1714041600000",
      finishedAt: "1714041608000",
      tasks: [
        [
          {
            id: "container-1",
            task: "",
            children: [
              tool({
                id: "r1",
                messageType: "llm_reasoning",
                messageTime: "1714041600500",
                toolThought: "需要重算变量",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "a1",
                messageType: "tool_thought",
                messageTime: "1714041601000",
                toolThought: "看到列名用的是中文引号。现在重新计算所有变量。",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "s1",
                messageType: "tool_call",
                messageTime: "1714041601500",
                resultMap: {
                  toolName: "Bash",
                  isFinal: true
                },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "a2",
                messageType: "tool_thought",
                messageTime: "1714041603000",
                toolThought: "变量计算成功！相关矩阵已出。",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "s2",
                messageType: "tool_call",
                messageTime: "1714041604000",
                resultMap: {
                  toolName: "Read",
                  isFinal: true
                },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "s3",
                messageType: "tool_call",
                messageTime: "1714041605000",
                resultMap: {
                  toolName: "Bash",
                  isFinal: true
                },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: 1714041608000,
    });

    expect(model.hasProcess).toBe(true);
    expect(model.segments.map((s) => s.type)).toEqual([
      "thinking",
      "assistant_reply",
      "group",
      "assistant_reply",
      "group",
    ]);
    expect(model.segments[0].type === "thinking").toBe(true);
    expect(
      model.segments[1].type === "assistant_reply" && model.segments[1].text
    ).toContain("中文引号");
    expect(
      model.segments[2].type === "group" && model.segments[2].group.stepCount
    ).toBe(1);
    expect(
      model.segments[3].type === "assistant_reply" && model.segments[3].text
    ).toContain("变量计算成功");
    expect(
      model.segments[4].type === "group" && model.segments[4].group.title
    ).toBe("执行了 2 个步骤");
    expect(model.totalStepCount).toBe(3);
    const groupIds = model.segments
      .filter((segment) => segment.type === "group")
      .map((segment) => segment.type === "group" && segment.group.id);
    expect(new Set(groupIds).size).toBe(groupIds.length);
  });

  it("marks last group active while loading", () => {
    const chat = createChat({
      loading: true,
      startedAt: "1714041600000",
      finishedAt: undefined,
      tasks: [
        [
          {
            id: "c1",
            children: [
              tool({
                id: "running",
                messageType: "tool_call",
                messageTime: "1714041601000",
                resultMap: {
                  toolName: "Edit",
                  isFinal: false
                },
                isFinal: false,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: 1714041602500,
    });

    expect(model.groups[0].active).toBe(true);
    expect(model.groups[0].title).toContain("正在执行");
    expect(model.groups[0].steps[0].active).toBe(true);
    expect(model.groups[0].steps[0].kind).toBe("edit");
  });

  it("已结束的工具不会因为整轮仍在 loading 而保留运行态", () => {
    const chat = createChat({
      loading: true,
      startedAt: "1714041600000",
      finishedAt: undefined,
      tasks: [
        [
          {
            id: "c-finished",
            children: [
              tool({
                id: "finished-tool",
                messageType: "tool_call",
                messageTime: "1714041601000",
                resultMap: {
                  toolName: "Edit",
                  status: "success",
                  isFinal: true,
                  // 子会话回放可能把旧的 running 留在内层，不能让内层翻案。
                  resultMap: { status: "running" },
                },
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: 1714041602500,
    });

    expect(model.groups[0].steps[0].active).toBe(false);
    expect(model.groups[0].active).toBe(false);
  });

  it("uses plan task label for PlanSolve groups", () => {
    const chat = createChat({
      tasks: [
        [
          {
            id: "plan-task",
            task: "收集资料",
            children: [
              tool({
                id: "search-1",
                messageType: "deep_search",
                resultMap: {
                  messageType: "search",
                  isFinal: true
                },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: true,
    });

    expect(model.groups[0].title).toBe("收集资料");
    expect(model.groups[0].steps[0].kind).toBe("search");
  });

  it("splits work groups by SendUserMessage and never folds the message", () => {
    const chat = createChat({
      loading: false,
      tasks: [
        [
          {
            id: "c1",
            children: [
              tool({
                id: "t1",
                messageType: "tool_call",
                messageTime: "1714041601000",
                resultMap: {
                  toolName: "Read",
                  isFinal: true
                },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "t2",
                messageType: "tool_call",
                messageTime: "1714041602000",
                resultMap: {
                  toolName: "Edit",
                  isFinal: true
                },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "brief-1",
                messageType: "user_brief",
                messageTime: "1714041603000",
                resultMap: {
                  message: "问题在第58行，我先修一下。",
                  status: "normal",
                  isFinal: true,
                } as CHAT.Task["resultMap"],
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "t3",
                messageType: "tool_call",
                messageTime: "1714041604000",
                resultMap: {
                  toolName: "Bash",
                  isFinal: true
                },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "final-thought",
                messageType: "tool_thought",
                messageTime: "1714041605000",
                toolThought: "已经修好了，JSON 合法。",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: 1714041606000,
    });

    expect(model.segments.map((s) => s.type)).toEqual([
      "group",
      "user_message",
      "group",
      "assistant_reply",
    ]);
    expect(model.segments[0].type === "group" && model.segments[0].group.title).toBe(
      "执行了 2 个步骤"
    );
    expect(model.segments[1].type).toBe("user_message");
    expect(model.segments[2].type === "group" && model.segments[2].group.title).toBe(
      "执行了 1 个步骤"
    );
    expect(
      model.segments[3].type === "assistant_reply" && model.segments[3].text
    ).toBe("已经修好了，JSON 合法。");
  });

  it("empty assistant reply does not split; thinking joins tool group", () => {
    const chat = createChat({
      loading: false,
      tasks: [
        [
          {
            id: "c1",
            children: [
              tool({
                id: "r0",
                messageType: "llm_reasoning",
                messageTime: "1714041600000",
                toolThought: "先规划目录",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "a0",
                messageType: "tool_thought",
                messageTime: "1714041600500",
                toolThought: "我来帮你搭建一个简洁主页。",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "t1",
                messageType: "tool_call",
                messageTime: "1714041601000",
                resultMap: { toolName: "Bash", isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "r1",
                messageType: "llm_reasoning",
                messageTime: "1714041602000",
                toolThought: "接下来写样式",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "empty-reply",
                messageType: "tool_thought",
                messageTime: "1714041602500",
                toolThought: "   ",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "t2",
                messageType: "tool_call",
                messageTime: "1714041603000",
                resultMap: { toolName: "Edit", isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "r2",
                messageType: "llm_reasoning",
                messageTime: "1714041604000",
                toolThought: "再写页面",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
              tool({
                id: "t3",
                messageType: "tool_call",
                messageTime: "1714041605000",
                resultMap: { toolName: "Write", isFinal: true },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: 1714041608000,
    });

    expect(model.segments.map((s) => s.type)).toEqual([
      "thinking",
      "assistant_reply",
      "group",
    ]);
    const group = model.segments[2];
    expect(group.type).toBe("group");
    if (group.type === "group") {
      // 空回复不切开：3 工具 + 2 组内深度思考
      expect(group.group.stepCount).toBe(3);
      expect(group.group.title).toBe("执行了 3 个步骤");
      expect(group.group.steps.map((s) => s.kind)).toEqual([
        "terminal",
        "thinking",
        "edit",
        "thinking",
        "edit",
      ]);
    }
  });

  it("merges multi-container history tools into one collapsible group for ReAct", () => {
    // 模拟历史投影：每个工具独立 task 容器（不同 taskId 拆组）
    const chat = createChat({
      loading: false,
      tasks: [
        [
          {
            id: "c1",
            taskId: "task-1",
            children: [
              tool({
                id: "t1",
                messageType: "tool_call",
                messageTime: "1714041601000",
                resultMap: { toolName: "Read", isFinal: true },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
        [
          {
            id: "c2",
            taskId: "task-2",
            children: [
              tool({
                id: "t2",
                messageType: "tool_call",
                messageTime: "1714041602000",
                resultMap: { toolName: "Edit", isFinal: true },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
        [
          {
            id: "c3",
            taskId: "task-3",
            children: [
              tool({
                id: "t3",
                messageType: "tool_call",
                messageTime: "1714041603000",
                resultMap: { toolName: "Bash", isFinal: true },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: 1714041608000,
    });

    expect(model.segments.map((s) => s.type)).toEqual(["group"]);
    const group = model.segments[0];
    expect(group.type).toBe("group");
    if (group.type === "group") {
      expect(group.group.stepCount).toBe(3);
      expect(group.group.title).toBe("执行了 3 个步骤");
      expect(group.group.completed).toBe(true);
    }
  });

  it("keeps the merged ReAct group identity stable when a new container arrives", () => {
    const firstContainer = {
      id: "container-1",
      taskId: "task-1",
      children: [
        tool({
          id: "t1",
          messageType: "tool_call",
          messageTime: "1714041601000",
          resultMap: { toolName: "Read", isFinal: true },
          isFinal: true,
          finish: true,
        }),
      ],
    } as unknown as CHAT.Task;
    const secondContainer = {
      id: "container-2",
      taskId: "task-2",
      children: [
        tool({
          id: "t2",
          messageType: "tool_call",
          messageTime: "1714041602000",
          resultMap: { toolName: "Edit", isFinal: false },
          isFinal: false,
        }),
      ],
    } as unknown as CHAT.Task;
    const readGroupId = (tasks: CHAT.Task[][]) => {
      const model = deriveAgentProcessModel({
        chat: createChat({ loading: true, tasks }),
        isPlanSolve: false,
        nowMs: 1714041603000,
      });
      const group = model.segments.find((segment) => segment.type === "group");
      return group?.type === "group" ? group.group.id : undefined;
    };

    expect(readGroupId([[firstContainer]])).toBe(
      readGroupId([[firstContainer, secondContainer]])
    );
  });

  it("PlanSolve 容器身份变化时仍复用同一个执行组 key", () => {
    const makeContainer = (containerId: string) => ({
      id: containerId,
      messageId: containerId,
      task: "收集资料",
      children: [
        tool({
          id: "search-1",
          messageId: "deep-search-1",
          messageType: "deep_search",
          resultMap: {
            messageType: "search",
            searchResult: { query: ["查询一"], docs: [] },
          },
        }),
      ],
    } as unknown as CHAT.Task);
    const readGroupId = (container: CHAT.Task) => {
      const model = deriveAgentProcessModel({
        chat: createChat({ loading: true, tasks: [[container]] }),
        isPlanSolve: true,
        nowMs: BASE_TIME_MS + 3_000,
      });
      return model.groups[0]?.id;
    };

    expect(readGroupId(makeContainer("plan-container-1"))).toBe(
      readGroupId(makeContainer("plan-container-2"))
    );
  });

  it("keeps lone assistant-reply as assistant_reply (终答只走 conclusion)", () => {
    const chat = createChat({
      loading: false,
      tasks: [
        [
          {
            id: "c1",
            children: [
              tool({
                id: "only-think",
                messageType: "tool_thought",
                toolThought: "这是最终答复正文。",
                resultMap: { isFinal: true },
                isFinal: true,
                finish: true,
              }),
            ],
          } as unknown as CHAT.Task,
        ],
      ],
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false
    });
    expect(model.segments).toHaveLength(1);
    expect(model.segments[0].type).toBe("assistant_reply");
  });

  it("uses the task timing priority for step duration", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "priority-tool",
          messageType: "tool_call",
          finish: true,
          isFinal: true,
          timing: { durationMs: 1000 },
          resultMap: { toolName: "Agent", duration_ms: 2000 },
          toolResult: {
            toolName: "Agent",
            toolResult: "status=completed\ntotalDurationMs=3000\n\nfinished",
          },
          elapsedMs: 4000,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    expect(model.groups[0].steps[0].durationMs).toBe(1000);
  });

  it("merges three concurrent invocation intervals into ten seconds", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "concurrent-1",
          messageType: "tool_call",
          timing: timedInterval(0, 10_000),
          finish: true,
          isFinal: true,
        }),
        tool({
          id: "concurrent-2",
          messageType: "tool_call",
          timing: timedInterval(0, 10_000),
          finish: true,
          isFinal: true,
        }),
        tool({
          id: "concurrent-3",
          messageType: "tool_call",
          timing: timedInterval(0, 10_000),
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    expect(model.groups[0].durationMs).toBe(10_000);
  });

  it("merges partially overlapping invocation intervals", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "partial-1",
          messageType: "tool_call",
          timing: timedInterval(0, 6_000),
          finish: true,
          isFinal: true,
        }),
        tool({
          id: "partial-2",
          messageType: "tool_call",
          timing: timedInterval(4_000, 10_000),
          finish: true,
          isFinal: true,
        }),
        tool({
          id: "partial-3",
          messageType: "tool_call",
          timing: timedInterval(9_000, 12_000),
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    expect(model.groups[0].durationMs).toBe(12_000);
  });

  it("uses the overall span for serial invocation intervals", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "serial-1",
          messageType: "tool_call",
          timing: timedInterval(0, 3_000),
          finish: true,
          isFinal: true,
        }),
        tool({
          id: "serial-2",
          messageType: "tool_call",
          timing: timedInterval(3_000, 7_000),
          finish: true,
          isFinal: true,
        }),
        tool({
          id: "serial-3",
          messageType: "tool_call",
          timing: timedInterval(7_000, 10_000),
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    expect(model.groups[0].durationMs).toBe(10_000);
  });

  it("does not fabricate a tool tail from the run finish", () => {
    const chat = createChat({
      startedAt: String(BASE_TIME_MS),
      finishedAt: String(BASE_TIME_MS + 20_000),
      tasks: workGroup([
        tool({
          id: "legacy-tool",
          messageType: "tool_call",
          messageTime: String(BASE_TIME_MS + 1_000),
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    expect(model.groups[0].steps[0].durationMs).toBeUndefined();
    expect(model.groups[0].durationMs).toBeUndefined();
    expect(model.totalDurationMs).toBe(20_000);
  });

  it("estimates each legacy step duration from the next step's start", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "legacy-1",
          messageType: "tool_call",
          messageTime: String(BASE_TIME_MS + 1_000),
          finish: true,
          isFinal: true,
        }),
        tool({
          id: "legacy-2",
          messageType: "tool_call",
          messageTime: String(BASE_TIME_MS + 4_000),
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false
    });
    // 反向单遍与旧的 slice + find 结果一致：第一段取下一个 startedAt 作边界，最后一段没有边界。
    expect(model.groups[0].steps.map((step) => step.durationMs)).toEqual([
      3_000,
      undefined,
    ]);
  });

  it("prefers runDurationMs over the run timestamp span", () => {
    const chat = createChat({
      startedAt: String(BASE_TIME_MS),
      finishedAt: String(BASE_TIME_MS + 20_000),
      runDurationMs: 7_500,
      tasks: workGroup([
        tool({
          id: "timed-tool",
          messageType: "tool_call",
          timing: timedInterval(0, 12_000),
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    expect(model.totalDurationMs).toBe(7_500);
  });

  it("does not double-count thought time that overlaps a tool", () => {
    const chat = createChat({
      startedAt: String(BASE_TIME_MS),
      finishedAt: String(BASE_TIME_MS + 10_000),
      tasks: workGroup([
        tool({
          id: "thought-overlap",
          messageType: "llm_reasoning",
          timing: timedInterval(0, 5_000),
          finish: true,
          isFinal: true,
          toolThought: "分析中",
        }),
        tool({
          id: "tool-overlap",
          messageType: "tool_call",
          timing: timedInterval(4_000, 10_000),
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      thoughtText: "分析中",
    });
    expect(model.groups[0].durationMs).toBe(10_000);
    expect(model.totalDurationMs).toBe(10_000);
  });

  it("reasoning 条目已终态时，即使整轮仍在运行也标记为 completed", () => {
    const chat = createChat({
      loading: true,
      finishedAt: undefined,
      tasks: workGroup([
        tool({
          id: "finished-reasoning",
          messageType: "llm_reasoning",
          toolThought: "分析已完成",
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    const thinking = model.segments.find(
      (segment) => segment.type === "thinking"
    );

    expect(thinking?.type).toBe("thinking");
    if (thinking?.type !== "thinking") {
      return;
    }
    expect(thinking.step.active).toBe(false);
    expect(thinking.step.completed).toBe(true);
  });

  it("keeps rendering old tasks without timing metadata", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "old-tool",
          messageType: "tool_call",
          resultMap: { toolName: "Read", isFinal: true },
          finish: true,
          isFinal: true,
        }),
      ]),
    });

    const model = deriveAgentProcessModel({ chat, isPlanSolve: false });
    expect(model.hasProcess).toBe(true);
    expect(model.groups[0].steps[0].title).toContain("读取");
    expect(model.totalDurationMs).toBe(12_000);
  });
  it("classifies agent_stream middle round as assistant reply", () => {
    expect(
      resolveProcessStepKind(
        tool({
          messageType: "agent_stream",
          result: "我先查组件目录",
          resultMap: { isFinal: true },
        })
      )
    ).toBe("assistant_reply");
  });

  it("interleaves agent_stream middle rounds between tool groups", () => {
    const chat = createChat({
      loading: false,
      startedAt: "1714041600000",
      finishedAt: "1714041612000",
      tasks: workGroup([
        tool({
          id: "a1",
          messageType: "agent_stream",
          messageTime: "1714041600500",
          result: "我会做成单文件、可直接打开的炫酷交互页。",
          resultMap: ({ isFinal: true, moreRounds: true } as unknown) as CHAT.Task['resultMap'],
          isFinal: true,
          finish: true,
        }),
        tool({
          id: "s1",
          messageType: "tool_call",
          messageTime: "1714041601500",
          resultMap: { toolName: "Write", isFinal: true },
          isFinal: true,
          finish: true,
        }),
        tool({
          id: "a2",
          messageType: "agent_stream",
          messageTime: "1714041603500",
          result: "正在生成单文件页面，并把适配一起写入。",
          resultMap: ({ isFinal: true, moreRounds: true } as unknown) as CHAT.Task['resultMap'],
          isFinal: true,
          finish: true,
        }),
        tool({
          id: "s2",
          messageType: "tool_call",
          messageTime: "1714041604500",
          resultMap: { toolName: "Read", isFinal: true },
          isFinal: true,
          finish: true,
        }),
      ]),
    });

    const segments = deriveAgentProcessModel({ chat, isPlanSolve: false }).segments;
    const flow = segments.map((segment) =>
      segment.type === "assistant_reply"
        ? `reply:${segment.text}`
        : segment.type === "group"
          ? `group:${segment.group.steps.map((step) => step.tool.id).join(",")}`
          : segment.type
    );
    // 每条助手中间回复必须夹在自己那组工具卡片之前，而不是全部沉到对话最下方
    expect(flow).toEqual([
      "reply:我会做成单文件、可直接打开的炫酷交互页。",
      "group:s1",
      "reply:正在生成单文件页面，并把适配一起写入。",
      "group:s2",
    ]);
  });
});

describe("interactive 步骤会切开前面的工具组", () => {
  it("AskUser 之前的写入工具独立成组，不再被提问卡吞掉", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "w1",
          messageType: "tool_call",
          messageTime: "1714041601000",
          resultMap: {
            toolName: "workspace_write",
            isFinal: true
          },
          isFinal: true,
          finish: true
        }),
        tool({
          id: "ask1",
          messageType: "ask_user_question",
          messageTime: "1714041602000",
          resultMap: {
            isFinal: true
          },
          isFinal: true,
          finish: true
        }),
        tool({
          id: "t1",
          messageType: "llm_reasoning",
          messageTime: "1714041603000",
          toolThought: "先看用户选了什么",
          resultMap: {
            isFinal: true
          },
          isFinal: true,
          finish: true
        }),
        tool({
          id: "r1",
          messageType: "tool_thought",
          messageTime: "1714041604000",
          toolThought: "你选择了列表处理，我现在改写测试内容。",
          resultMap: {
            isFinal: true
          },
          isFinal: true,
          finish: true
        }),
        tool({
          id: "w2",
          messageType: "tool_call",
          messageTime: "1714041605000",
          resultMap: {
            toolName: "workspace_write",
            isFinal: true
          },
          isFinal: true,
          finish: true
        })
      ])
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: BASE_TIME_MS + 10_000
    });

    const groups = model.segments.filter((segment) => segment.type === "group");
    expect(groups.length).toBeGreaterThanOrEqual(3);
    // 第一个组只装写入工具：以前它会和 AskUser 合并成一组，导致这张卡"消失"
    expect(
      groups[0].type === "group" &&
        groups[0].group.steps.map((step) => step.tool.id)
    ).toEqual(["w1"]);
    // AskUser 落在紧随其后的组里
    expect(
      groups[1].type === "group" &&
        groups[1].group.steps.map((step) => step.tool.id)
    ).toContain("ask1");
  });
});

describe("Todo（session_tasks）不切断执行步骤组", () => {
  const makeTodo = (id: string, time: string) =>
    tool({
      id,
      messageType: "session_tasks",
      messageTime: time,
      resultMap: { isFinal: true },
      isFinal: true,
      finish: true,
    });

  const makeTool = (id: string, time: string) =>
    tool({
      id,
      messageType: "tool_call",
      messageTime: time,
      resultMap: { toolName: "workspace_write", isFinal: true },
      isFinal: true,
      finish: true,
    });

  it("工具中间的 Todo 不切段，只形成一个步骤组且不计步", () => {
    const chat = createChat({
      tasks: workGroup([
        makeTool("w1", "1714041601000"),
        makeTodo("todo1", "1714041602000"),
        makeTool("w2", "1714041603000"),
      ]),
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: BASE_TIME_MS + 10_000,
    });

    const groups = model.segments.filter((segment) => segment.type === "group");
    expect(groups).toHaveLength(1);
    const group = groups[0].type === "group" ? groups[0].group : undefined;
    // 只统计两个真实工具，Todo 不计入 N。
    expect(group?.stepCount).toBe(2);
    expect(group?.title).toBe("执行了 2 个步骤");
    // Todo 仍然保留在组内，用户能看到清单变化。
    expect(group?.steps.map((step) => step.tool.id)).toEqual(["w1", "todo1", "w2"]);
  });

  it("连续多次 TodoWrite 仍只形成一个步骤组", () => {
    const chat = createChat({
      tasks: workGroup([
        makeTool("w1", "1714041601000"),
        makeTodo("todo1", "1714041602000"),
        makeTodo("todo2", "1714041602500"),
        makeTodo("todo3", "1714041602800"),
        makeTool("w2", "1714041603000"),
      ]),
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: BASE_TIME_MS + 10_000,
    });

    const groups = model.segments.filter((segment) => segment.type === "group");
    expect(groups).toHaveLength(1);
    expect(groups[0].type === "group" && groups[0].group.stepCount).toBe(2);
  });

  it("同一工具的多帧只计一个步骤", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "bash-call",
          messageType: "tool_call",
          messageTime: "1714041601000",
          resultMap: {
            toolName: "Bash",
            toolCallId: "call-bash-1",
            status: "running",
          },
        }),
        tool({
          id: "bash-result",
          messageType: "tool_result",
          messageTime: "1714041602000",
          resultMap: {
            toolName: "Bash",
            toolCallId: "call-bash-1",
            status: "failed",
            errorMsg: "script failed",
          },
        }),
      ]),
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: BASE_TIME_MS + 10_000,
    });
    const group = model.groups[0];

    expect(group.stepCount).toBe(1);
    expect(group.title).toBe("执行了 1 个步骤");
  });

  it("只有 Todo 没有工具时不产生「执行了 0 个步骤」标题", () => {
    const chat = createChat({
      tasks: workGroup([makeTodo("todo1", "1714041601000")]),
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: BASE_TIME_MS + 10_000,
    });

    const groups = model.segments.filter((segment) => segment.type === "group");
    expect(groups).toHaveLength(1);
    const group = groups[0].type === "group" ? groups[0].group : undefined;
    expect(group?.stepCount).toBe(0);
    expect(group?.title).toBe("");
  });

  it("Todo 的时间戳不污染相邻工具的耗时估算", () => {
    const chat = createChat({
      tasks: workGroup([
        makeTool("w1", "1714041601000"),
        // Todo 发生在 8 秒后；若把它当成下一个步骤起点，w1 会被算成耗时 8 秒。
        makeTodo("todo1", "1714041609000"),
        makeTool("w2", "1714041610000"),
      ]),
    });

    const model = deriveAgentProcessModel({
      chat,
      isPlanSolve: false,
      nowMs: BASE_TIME_MS + 20_000,
    });

    const group = model.segments.find((segment) => segment.type === "group");
    const steps = group?.type === "group" ? group.group.steps : [];
    const w1 = steps.find((step) => step.tool.id === "w1");
    const todo = steps.find((step) => step.tool.id === "todo1");

    // w1 → w2 之间隔 9 秒，但 Todo 本身不参与边界计算：w1 的上界应取 w2 的起点。
    // 这里只断言「没有把 Todo 当成边界」的副作用：Todo 自身不产出耗时。
    expect(todo?.durationLabel).toBeFalsy();
    expect(w1?.durationLabel).toBe("9s");
  });
});

describe("buildAgentProcessSignature", () => {
  it("Deep Research 的实时 messageTime 变化不单独改变任务签名", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "deep-1",
          messageId: "deep-1",
          messageType: "deep_search",
          messageTime: "1714041601000",
          resultMap: {
            messageType: "search",
            searchResult: {
              query: ["查询一"],
              docs: [],
            },
          },
        }),
      ]),
    });
    const before = buildAgentProcessSignature(chat);

    chat.tasks[0][0].children![0].messageTime = "1714041601001";

    expect(buildAgentProcessSignature(chat)).toBe(before);
  });

  it("纯正文 / 终答 / tip 更新不改变任务签名", () => {
    const chat = createChat({
      tasks: workGroup([
        tool({
          id: "t1",
          messageType: "tool_call",
          resultMap: { toolName: "Read", isFinal: true },
          isFinal: true,
        }),
      ]),
    });
    const before = buildAgentProcessSignature(chat);

    chat.response = "流式正文";
    chat.tip = "正在整理";
    chat.conclusion = {
      messageType: "result",
      result: "终答",
    } as CHAT.Task;

    expect(buildAgentProcessSignature(chat)).toBe(before);
  });

  it("任务新增、思考文本推进与状态变化都会改变签名", () => {
    const chat = createChat();
    chat.tasks = workGroup([
      tool({
        id: "t1",
        messageType: "llm_reasoning",
        toolThought: "先看文件",
        resultMap: { isFinal: false },
      }),
    ]);
    const before = buildAgentProcessSignature(chat);

    chat.tasks = workGroup([
      tool({
        id: "t1",
        messageType: "llm_reasoning",
        toolThought: "先看文件，再读目录",
        resultMap: { isFinal: false },
      }),
    ]);
    const thoughtChanged = buildAgentProcessSignature(chat);
    expect(thoughtChanged).not.toBe(before);
    const bodyOnlyChat = {
      ...chat,
      response: "正文变化不应影响任务签名",
      tip: "提示变化",
    } as CHAT.ChatItem;
    expect(buildAgentProcessSignature(bodyOnlyChat)).toBe(thoughtChanged);

    chat.tasks = workGroup([
      tool({
        id: "t1",
        messageType: "llm_reasoning",
        toolThought: "先看文件，再读目录",
        resultMap: { isFinal: true },
        isFinal: true,
      }),
    ]);
    expect(buildAgentProcessSignature(chat)).not.toBe(thoughtChanged);
  });
});

describe("resolveProcessStepKind 的子 Agent 优先级", () => {
  // 子 Agent 判定看的是 toolName（Agent 派发），与 messageType 无关，
  // 所以它必须先于 messageType 常量表生效。
  const agentTask = (messageType: string) =>
    ({
      messageType,
      messageId: "m1",
      resultMap: { toolName: "Agent" },
    }) as unknown as CHAT.Task;

  it.each([
    ["deep_search"],
    ["knowledge"],
    ["code"],
    ["html"],
    ["file"],
    ["markdown"],
    ["ppt"],
    ["data_analysis"],
    ["browser"],
  ])("messageType=%s 的 Agent 派发卡仍判为 agent", (messageType) => {
    expect(resolveProcessStepKind(agentTask(messageType))).toBe("agent");
  });

  it("非 Agent 派发时这些 messageType 仍走各自的常量映射", () => {
    const plain = (messageType: string) =>
      ({
        messageType,
        messageId: "m1",
        resultMap: {}
      }) as unknown as CHAT.Task;
    expect(resolveProcessStepKind(plain("deep_search"))).toBe("search");
    expect(resolveProcessStepKind(plain("code"))).toBe("code");
    expect(resolveProcessStepKind(plain("file"))).toBe("file");
    expect(resolveProcessStepKind(plain("markdown"))).toBe("artifact");
  });
});

describe("resolveProcessStepKind 的表查找安全性", () => {
  it("原型键不会命中原型方法，落到工具名判定后的兜底", () => {
    // 直接下标会让这些键命中 Object.prototype 上的方法，返回 function。
    for (const key of ["toString", "constructor", "hasOwnProperty", "valueOf"]) {
      const result = resolveProcessStepKind({
        messageType: key,
        messageId: "m1",
        resultMap: {},
      } as unknown as CHAT.Task);
      expect(typeof result).toBe("string");
      expect(result).toBe("tool");
    }
  });

  it("表内类型仍返回正确结果", () => {
    const plain = (messageType: string) =>
      ({
        messageType,
        messageId: "m1",
        resultMap: {}
      }) as unknown as CHAT.Task;
    expect(resolveProcessStepKind(plain("llm_reasoning"))).toBe("thinking");
    expect(resolveProcessStepKind(plain("agent_stream"))).toBe("assistant_reply");
    expect(resolveProcessStepKind(plain("session_tasks"))).toBe("notice");
  });

  it("TodoWrite 工具卡归为通知，不计入执行步骤", () => {
    // toolName 含 "write"，不特殊处理会被关键字表误判成 edit 步骤。
    const todoWrite = tool({
      messageType: "tool_call",
      resultMap: { toolName: "TodoWrite" },
    });
    expect(resolveProcessStepKind(todoWrite)).toBe("notice");
  });
});

describe("步骤类型表的顺序契约", () => {
  // 子 Agent 判定（看 toolName）必须先于「其余常量表」。这条契约靠
  // 两张表的划分来保证，而不是靠注释——一旦有人把 AFTER 表的类型挪进
  // BEFORE 表，子 Agent 派发卡就会被抢先命中。
  it("BEFORE 表只放必须早于子 Agent 判定的类型", () => {
    expect(Object.keys(STEP_KIND_BEFORE_SUBAGENT).sort()).toEqual([
      "agent_stream",
      "llm_reasoning",
      "plan_thought",
      "tool_thought",
    ]);
  });

  it("两张表的键不重叠", () => {
    const before = new Set(Object.keys(STEP_KIND_BEFORE_SUBAGENT));
    const overlap = Object.keys(STEP_KIND_AFTER_SUBAGENT).filter((key) =>
      before.has(key)
    );
    expect(overlap).toEqual([]);
  });

  it("AFTER 表不得包含 thinking / assistant_reply 这两类", () => {
    // 这两类在 master 里早于 user_brief 判定，放进 AFTER 表会让它们
    // 被子 Agent 判定抢先。
    for (const [key, kind] of Object.entries(STEP_KIND_AFTER_SUBAGENT)) {
      expect(kind, `${key} 不该在 AFTER 表里得到 ${kind}`).not.toBe("thinking");
      expect(kind, `${key} 不该在 AFTER 表里得到 ${kind}`).not.toBe(
        "assistant_reply"
      );
    }
  });
});
