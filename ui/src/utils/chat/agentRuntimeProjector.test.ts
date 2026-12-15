import { describe, expect, it } from "vitest";

import {
  projectAgentMember,
  projectSubAgentItems,
  projectTurnBlocks,
  turnBlockSignature,
} from "./agentRuntimeProjector";
import { isRunInBackgroundAgent } from "./subagent";

function emptyChat(partial?: Partial<CHAT.ChatItem>): CHAT.ChatItem {
  return {
    sessionId: "s1",
    requestId: "r1",
    query: "q",
    files: [],
    forceStop: false,
    loading: false,
    multiAgent: { tasks: [] },
    tasks: [],
    ...partial,
  } as CHAT.ChatItem;
}

describe("agentRuntimeProjector", () => {
  it("keeps think → tool → text order from timeline projection", () => {
    const chat = emptyChat({
      tasks: [
        [
          {
            messageType: "task",
            task: "step",
            children: [
              {
                id: "think-1",
                messageId: "think-1",
                messageType: "llm_reasoning",
                toolThought: "先分析需求",
                isFinal: true,
              } as unknown as CHAT.Task,
              {
                id: "tool-1",
                messageId: "tool-1",
                messageType: "tool_result",
                toolResult: {
                  toolName: "Bash",
                  toolResult: "ok\nline2",
                  toolCallId: "tc-bash",
                  toolParam: { command: "ls" },
                },
                toolName: "Bash",
                  toolCallId: "tc-bash",
                  status: "success",
                  isFinal: true,
                  input: { command: "ls" },
              } as unknown as CHAT.Task,
              {
                id: "text-1",
                messageId: "text-1",
                messageType: "tool_thought",
                toolThought: "目录如下",
                isFinal: true,
              } as CHAT.Task,
            ],
          } as CHAT.Task,
        ],
      ],
    });

    const blocks = projectTurnBlocks(chat);
    expect(blocks.map((b) => b.kind)).toEqual(["thinking", "tool", "text"]);
    expect(turnBlockSignature(blocks)).toEqual([
      "thinking:5",
      "tool:Bash:tc-bash:ok",
      "text:4",
    ]);
  });

  it("projects Agent member with progress fields and background flag", () => {
    const agentTask = {
      id: "agent-1",
      messageId: "agent-1",
      messageType: "tool_call",
      toolName: "Agent",
        toolCallId: "tc-agent",
        status: "running",
        isFinal: false,
        input: {
          description: "探索 API",
          prompt: "find endpoints",
          subagent_type: "Explore",
          run_in_background: true,
        },
        subAgentLiveText: "scanning…",
        subAgentProgressLines: [
          "running · Explore · 探索 API · 3s",
          "Calling Read · src/App.tsx",
        ],
        subAgentElapsedMs: 3000,
        subAgentPhase: "working",
        childSessionId: "sub_agent-1",
        childRequestId: "child-req-1",
    } as unknown as CHAT.Task;

    expect(isRunInBackgroundAgent(agentTask)).toBe(true);
    const member = projectAgentMember(agentTask);
    expect(member).toMatchObject({
      toolCallId: "tc-agent",
      subagentType: "Explore",
      status: "running",
      phase: "working",
      text: "scanning…",
      runInBackground: true,
      elapsedMs: 3000,
    });
    expect(member?.outputLines?.[0]).toContain("Explore");
    expect(
      member?.outputLines?.some((line) => line.includes("Calling Read"))
    ).toBe(true);

    const chat = emptyChat({
      multiAgent: { tasks: [[agentTask as unknown as MESSAGE.Task]] },
      tasks: [
        [
          {
            messageType: "task",
            children: [agentTask],
          } as CHAT.Task,
        ],
      ],
    });
    const dock = projectSubAgentItems(chat);
    expect(dock).toHaveLength(1);
    expect(dock[0].kind).toBe("subagent");
    expect(dock[0].state).toBe("run");
    expect(dock[0].childSessionId).toBe("sub_agent-1");
    expect(dock[0].childRequestId).toBe("child-req-1");
  });

  it("projects a running tool_result as run instead of done", () => {
    const agentTask = {
      id: "agent-running-result",
      messageId: "agent-running-result",
      messageType: "tool_result",
      toolName: "Agent",
        toolCallId: "tc-running-result",
        status: "running",
        subAgentPhase: "working",
        input: {
          description: "等待并回复B",
          prompt: "sleep",
          subagent_type: "general-purpose",
        },
    } as unknown as CHAT.Task;

    const chat = emptyChat({
      loading: true,
      multiAgent: { tasks: [[agentTask as unknown as MESSAGE.Task]] },
      tasks: [[{ messageType: "task", children: [agentTask] } as CHAT.Task]],
    });
    const dock = projectSubAgentItems(chat);
    expect(dock).toHaveLength(1);
    expect(dock[0].state).toBe("run");
  });

  it("projects cancelled Agent state as stopped, not failed", () => {
    const agentTask = {
      id: "agent-stopped",
      messageId: "agent-stopped",
      messageType: "tool_result",
      toolName: "Agent",
        toolCallId: "tc-stopped",
        status: "stopped",
        subAgentPhase: "suspended",
        input: {
          description: "等待并回复B",
          prompt: "sleep",
          subagent_type: "general-purpose",
        },
    } as unknown as CHAT.Task;

    const chat = emptyChat({
      multiAgent: { tasks: [[agentTask as unknown as MESSAGE.Task]] },
      tasks: [[{ messageType: "task", children: [agentTask] } as CHAT.Task]],
    });
    const dock = projectSubAgentItems(chat);
    expect(dock).toHaveLength(1);
    expect(dock[0].state).toBe("stopped");
  });

  it("projects resumed SendMessage into dock", () => {
    const sendTask = {
      id: "sm-1",
      messageId: "sm-1",
      messageType: "tool_result",
      toolName: "SendMessage",
        toolCallId: "tc-sm",
        resumed: true,
        run_in_background: true,
        agentId: "agent-1",
    } as unknown as CHAT.Task;
    expect(isRunInBackgroundAgent(sendTask)).toBe(true);
    const chat = emptyChat({
      multiAgent: { tasks: [[sendTask as unknown as MESSAGE.Task]] },
      tasks: [[{ messageType: "task", children: [sendTask] } as CHAT.Task]],
    });
    const dock = projectSubAgentItems(chat);
    expect(dock).toHaveLength(1);
    expect(dock[0].id).toBe("tc-sm");
    expect(dock[0].runInBackground).toBe(true);
  });

  it("does not project progress-only Agent-shaped rows into the roster", () => {
    const phantom = {
      id: "subagent:subagent_progress",
      messageId: "subagent:subagent_progress",
      messageType: "tool_call",
      toolName: "Agent",
        subAgentType: "Explore",
        subAgentDescription: "正在扫描项目",
        subAgentPhase: "working",
        status: "running",
    } as unknown as CHAT.Task;
    const chat = emptyChat({
      tasks: [[{ messageType: "task", children: [phantom] } as CHAT.Task]],
    });

    expect(projectSubAgentItems(chat)).toHaveLength(0);
  });

  it("projects an async ACK as a running member with task id and tokens", () => {
    const agentTask = {
      id: "agent-async",
      messageId: "agent-async",
      messageType: "tool_result",
      toolName: "Agent",
      toolCallId: "tc-async",
      status: "success",
      isFinal: true,
      input: {
        description: "后台扫描",
        prompt: "scan",
        subagent_type: "Explore",
        run_in_background: true,
      },
      toolResult: JSON.stringify({
        status: "async_launched",
        isAsync: true,
        agentId: "agent-async",
        agentType: "Explore",
        description: "后台扫描",
        backgroundTaskId: "agent-async",
        childSessionId: "sub_agent-async",
        totalTokens: 66,
      }),
    } as unknown as CHAT.Task;

    const member = projectAgentMember(agentTask);
    expect(member).toMatchObject({
      id: "agent-async",
      status: "running",
      runInBackground: true,
      backgroundTaskId: "agent-async",
      totalTokens: 66,
    });

    const chat = emptyChat({
      loading: true,
      multiAgent: { tasks: [[agentTask as unknown as MESSAGE.Task]] },
      tasks: [[{ messageType: "task", children: [agentTask] } as CHAT.Task]],
    });
    const dock = projectSubAgentItems(chat);
    expect(dock).toHaveLength(1);
    expect(dock[0]).toMatchObject({
      kind: "subagent",
      state: "run",
      runInBackground: true,
      backgroundTaskId: "agent-async",
      totalTokens: 66,
      childSessionId: "sub_agent-async",
    });
  });
});
