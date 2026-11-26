import { describe, expect, it } from "vitest";
import {
  buildSubAgentAction,
  buildSubAgentMarkdown,
  isAgentDispatchTask,
  isSendMessageResumeTask,
  isSubAgentParentTask,
  parseAgentObservation,
  resolveSubAgentDisplay,
} from "./subagent";

describe("subagent display", () => {
  it("parses observation header and body", () => {
    const parsed = parseAgentObservation(
      [
        "status=completed",
        "agentType=Explore",
        "agentId=abc123",
        "childSessionId=sub_abc123",
        "totalToolUseCount=5",
        "totalDurationMs=1200",
        "",
        "找到 3 个 REST 端点。",
      ].join("\n")
    );

    expect(parsed.status).toBe("completed");
    expect(parsed.agentType).toBe("Explore");
    expect(parsed.agentId).toBe("abc123");
    expect(parsed.childSessionId).toBe("sub_abc123");
    expect(parsed.totalToolUseCount).toBe(5);
    expect(parsed.totalDurationMs).toBe(1200);
    expect(parsed.content).toContain("REST");
  });

  it("parses childSessionId from json observation", () => {
    const parsed = parseAgentObservation(
      JSON.stringify({
        status: "running",
        agentType: "Explore",
        agentId: "abc123",
        childSessionId: "sub_abc123",
        run_in_background: true,
      })
    );

    expect(parsed.childSessionId).toBe("sub_abc123");
  });

  it("falls back to resultMap childSessionId when observation is kv only", () => {
    const task = {
      messageType: "tool_result",
      resultMap: {
        toolName: "Agent",
        toolCallId: "parent-agent-call",
        childSessionId: "sub_agent-fixed",
      },
      toolResult: {
        toolName: "Agent",
        toolParam: { description: "搜索 API", prompt: "find endpoints" },
        toolResult: "status=running\nagentType=Explore\n",
      },
    } as unknown as CHAT.Task;

    const display = resolveSubAgentDisplay(task);
    expect(display.childSessionId).toBe("sub_agent-fixed");
  });

  it("detects Agent tool tasks", () => {
    const task = {
      messageType: "tool_result",
      toolResult: {
        toolName: "Agent",
        toolParam: {
          description: "搜索 API",
          prompt: "find endpoints",
          subagent_type: "Explore",
        },
        toolResult: "status=completed\nagentType=Explore\n\nok",
      },
    } as unknown as CHAT.Task;

    expect(isAgentDispatchTask(task)).toBe(true);
    const display = resolveSubAgentDisplay(task);
    expect(display.subagentType).toBe("Explore");
    expect(display.description).toBe("搜索 API");
    expect(display.status).toBe("completed");
  });

  it("reads toolName and prompt from live nested resultMap", () => {
    const task = {
      messageType: "tool_call",
      resultMap: {
        agentType: 5,
        messageType: "tool_call",
        resultMap: {
          messageType: "tool_call",
          status: "running",
          toolName: "Agent",
          toolCallId: "parent-agent-call",
          input: {
            description: "调研主流媒体评论抓取",
            prompt: "抓取主流媒体评论并总结",
            subagent_type: "Explore",
          },
        },
      },
    } as unknown as CHAT.Task;

    expect(isAgentDispatchTask(task)).toBe(true);
    const display = resolveSubAgentDisplay(task);
    expect(display.prompt).toBe("抓取主流媒体评论并总结");
    expect(display.description).toBe("调研主流媒体评论抓取");
    expect(display.status).toBe("running");
  });

  it("treats resumed SendMessage as a subagent parent, not inject-only", () => {
    const resumed = {
      messageType: "tool_result",
      resultMap: {
        toolName: "SendMessage",
        toolCallId: "sm-1",
        resumed: true,
        run_in_background: true,
        agentId: "agent-1",
      },
    } as unknown as CHAT.Task;
    const injected = {
      messageType: "tool_result",
      resultMap: {
        toolName: "SendMessage",
        toolCallId: "sm-inject",
        ok: true,
        queued: 1,
        agentId: "agent-1",
      },
    } as unknown as CHAT.Task;

    expect(isSendMessageResumeTask(resumed)).toBe(true);
    expect(isSubAgentParentTask(resumed)).toBe(true);
    expect(isAgentDispatchTask(resumed)).toBe(false);
    expect(isSendMessageResumeTask(injected)).toBe(false);
    expect(isSubAgentParentTask(injected)).toBe(false);
  });

  it("buildAction text for running and completed", () => {
    const running = {
      messageType: "tool_call",
      resultMap: {
        toolName: "Agent",
        status: "running",
        isFinal: false,
        input: {
          description: "探索前端",
          subagent_type: "Explore",
          prompt: "scan ui/",
        },
      },
    } as unknown as CHAT.Task;

    expect(buildSubAgentAction(running)).toMatchObject({
      action: "派发子智能体",
      tool: "Agent",
      name: "Explore · 探索前端",
    });

    const completed = {
      messageType: "tool_result",
      toolResult: {
        toolName: "Agent",
        toolParam: {
          description: "探索前端",
          subagent_type: "Explore",
          prompt: "scan ui/",
        },
        toolResult:
          "status=completed\nagentType=Explore\ntotalToolUseCount=3\ntotalDurationMs=2500\n\ndone",
      },
      resultMap: {
        status: "success",
        isFinal: true
      },
    } as unknown as CHAT.Task;

    expect(buildSubAgentAction(completed).action).toBe("子智能体完成");
    expect(buildSubAgentAction(completed).name).toContain("3 tools");
    expect(buildSubAgentMarkdown(completed)).toContain("done");
  });

  it("does not treat Agent dispatch receipt JSON as sub-agent content", () => {
    const receipt = JSON.stringify({
      tool: "Agent",
      ok: true,
      status: "running",
      task_id: "09ae2a848328",
      agentId: "3fb3c8953a4d4dd0",
      task_type: "local_agent",
      description: "制作交互式 HTML",
      agentType: "general-purpose",
      run_in_background: true,
      message: "后台子 Agent 已启动。用 SendMessage 继续或等待完成通知",
    });
    const parsed = parseAgentObservation(receipt);
    expect(parsed.status).toBe("running");
    expect(parsed.content).toBe("");

    const display = resolveSubAgentDisplay({
      messageType: "tool_result",
      toolResult: {
        toolName: "Agent",
        toolResult: receipt,
      },
      resultMap: {
        toolName: "Agent",
        status: "success",
        isFinal: true,
        input: {
          description: "制作交互式 HTML",
          prompt: "make html",
          subagent_type: "general-purpose",
          run_in_background: true,
        },
      },
    } as unknown as CHAT.Task);
    expect(display.status).toBe("running");
    expect(display.content).toBe("");
  });

  it("resolves parentToolUseId from nested resultMap", async () => {
    const { resolveParentToolUseId } = await import("./subagent");
    expect(
      resolveParentToolUseId({
        messageType: "tool_call",
        resultMap: {
          parentToolUseId: "parent-1",
          toolName: "workspace_grep",
        },
      } as unknown as CHAT.Task)
    ).toBe("parent-1");
    expect(
      resolveParentToolUseId({
        messageType: "tool_call",
        resultMap: {
          resultMap: {
            parentToolUseId: "parent-2",
            toolName: "deep_search"
          },
        },
      } as unknown as CHAT.Task)
    ).toBe("parent-2");
  });
});
