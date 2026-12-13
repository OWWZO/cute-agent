import { describe, expect, it } from "vitest";
import {
  buildSubAgentAction,
  buildSubAgentMarkdown,
  isAgentDispatchTask,
  isRejectedDispatch,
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

  it("only reads structured childSessionId and ignores observation text", () => {
    const task = {
      messageType: "tool_result",
      toolName: "Agent",
        toolCallId: "parent-agent-call",
        childSessionId: "sub_agent-fixed",
      toolResult: {
        toolName: "Agent",
        toolParam: { description: "搜索 API", prompt: "find endpoints" },
        toolResult: "status=running\nagentType=Explore\n",
      },
    } as unknown as CHAT.Task;

    const display = resolveSubAgentDisplay(task);
    expect(display.childSessionId).toBe("sub_agent-fixed");
  });

  it("does not infer childSessionId from observation text", () => {
    const task = {
      messageType: "tool_result",
      toolName: "Agent",
        toolCallId: "parent-agent-call",
      toolResult: {
        toolName: "Agent",
        toolParam: { description: "搜索 API", prompt: "find endpoints" },
        toolResult: "status: running\nagentType: Explore\nchildSessionId: sub_should_not_be_used",
      },
    } as unknown as CHAT.Task;

    const display = resolveSubAgentDisplay(task);
    expect(display.childSessionId).toBe("");
  });

  it("reads childSessionId from projected resultMap", () => {
    const task = {
      messageType: "tool_result",
      toolName: "Agent",
        childSessionId: "sub_parent_session",
        childRequestId: "child-req-parent",
    } as unknown as CHAT.Task;

    const display = resolveSubAgentDisplay(task);
    expect(display.childSessionId).toBe("sub_parent_session");
    expect(display.childRequestId).toBe("child-req-parent");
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

  it("does not treat a progress-only Agent-like payload as a dispatch", () => {
    const task = {
      messageType: "tool_call",
      toolName: "Agent",
        subAgentType: "Explore",
        subAgentDescription: "正在扫描项目",
        subAgentPhase: "working",
        status: "running",
    } as unknown as CHAT.Task;

    expect(isAgentDispatchTask(task)).toBe(false);
  });

  it("reads toolName and prompt from flat fields", () => {
    const task = {
      messageType: "tool_call",
      agentType: 5,
      status: "running",
      toolName: "Agent",
      toolCallId: "parent-agent-call",
      input: {
          description: "调研主流媒体评论抓取",
          prompt: "抓取主流媒体评论并总结",
          subagent_type: "Explore",
        },
    } as unknown as CHAT.Task;

    expect(isAgentDispatchTask(task)).toBe(true);
    const display = resolveSubAgentDisplay(task);
    expect(display.prompt).toBe("抓取主流媒体评论并总结");
    expect(display.description).toBe("调研主流媒体评论抓取");
    expect(display.status).toBe("running");
  });

  it("treats tool_result status=running as running", () => {
    const task = {
      messageType: "tool_result",
      toolName: "Agent",
        status: "running",
        toolCallId: "call-b",
        subAgentPhase: "working",
    } as unknown as CHAT.Task;

    expect(resolveSubAgentDisplay(task).status).toBe("running");
  });

  it("maps stopped/cancelled result states to cancelled, not failed", () => {
    for (const status of ["stopped", "cancelled", "canceled", "suspended"]) {
      const task = {
        messageType: "tool_result",
        toolName: "Agent",
          status,
          toolCallId: `call-${status}`,
      } as unknown as CHAT.Task;

      expect(resolveSubAgentDisplay(task).status).toBe("cancelled");
    }
  });

  it("keeps explicit failed as failed", () => {
    const task = {
      messageType: "tool_result",
      toolName: "Agent",
        status: "failed",
        toolCallId: "call-failed",
    } as unknown as CHAT.Task;

    expect(resolveSubAgentDisplay(task).status).toBe("failed");
  });

  it("顶层 cancelled 覆盖工具传输层的 success", () => {
    const task = {
      messageType: "tool_result",
      status: "cancelled",
      toolName: "Agent",
      toolCallId: "call-parent-stopped",
    } as unknown as CHAT.Task;

    expect(resolveSubAgentDisplay(task).status).toBe("cancelled");
    expect(buildSubAgentAction(task).action).toBe("子智能体已停止");
    expect(buildSubAgentMarkdown(task)).toContain("状态：已停止");
  });

  it("顶层 failed 覆盖工具传输层的 success", () => {
    const task = {
      messageType: "tool_result",
      status: "failed",
      toolName: "Agent",
      toolCallId: "call-parent-failed",
    } as unknown as CHAT.Task;

    expect(resolveSubAgentDisplay(task).status).toBe("failed");
  });

  it("treats resumed SendMessage as a subagent parent, not inject-only", () => {
    const resumed = {
      messageType: "tool_result",
      toolName: "SendMessage",
        toolCallId: "sm-1",
        resumed: true,
        run_in_background: true,
        agentId: "agent-1",
    } as unknown as CHAT.Task;
    const injected = {
      messageType: "tool_result",
      toolName: "SendMessage",
        toolCallId: "sm-inject",
        ok: true,
        queued: 1,
        agentId: "agent-1",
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
      toolName: "Agent",
        status: "running",
        isFinal: false,
        input: {
          description: "探索前端",
          subagent_type: "Explore",
          prompt: "scan ui/",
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
      status: "success",
        isFinal: true,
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
      toolName: "Agent",
        status: "success",
        isFinal: true,
        input: {
          description: "制作交互式 HTML",
          prompt: "make html",
          subagent_type: "general-purpose",
          run_in_background: true,
        },
    } as unknown as CHAT.Task);
    expect(display.status).toBe("running");
    expect(display.content).toBe("");
  });

  it("subagent_end 的终态相位锁住迟到的 running observation", () => {
    const task = {
      messageType: "tool_result",
      toolName: "Agent",
        toolCallId: "agent-completed",
        status: "success",
        isFinal: true,
        subAgentPhase: "completed",
      toolResult: {
        toolName: "Agent",
        toolResult: "status=running\nagentType=Explore\n",
      },
    } as unknown as CHAT.Task;

    expect(resolveSubAgentDisplay(task).status).toBe("completed");
  });

  it("顶层 cancelled 锁住迟到的 running observation", () => {
    const task = {
      messageType: "tool_result",
      status: "cancelled",
      toolName: "Agent",
      toolCallId: "agent-cancelled",
      toolResult: {
        toolName: "Agent",
        toolResult: "status=running\nagentType=Explore\n",
      },
    } as unknown as CHAT.Task;

    expect(resolveSubAgentDisplay(task).status).toBe("cancelled");
  });

  it("读取 task 顶层的结构化子会话身份", () => {
    const task = {
      messageType: "tool_result",
      childSessionId: "sub_top-level",
      childRequestId: "req-top-level",
      toolName: "Agent",
        toolCallId: "agent-top-level",
    } as unknown as CHAT.Task;

    const display = resolveSubAgentDisplay(task);
    expect(display.childSessionId).toBe("sub_top-level");
    expect(display.childRequestId).toBe("req-top-level");
  });

  it("resolves parentToolUseId from resultMap", async () => {
    const { resolveParentToolUseId } = await import("./subagent");
    expect(
      resolveParentToolUseId({
        messageType: "tool_call",
        parentToolUseId: "parent-1",
          toolName: "workspace_grep",
      } as unknown as CHAT.Task)
    ).toBe("parent-1");
  });

  it("并发上限拒绝的派发被识别为未创建子会话", () => {
    expect(
      isRejectedDispatch({
        messageType: "tool_call",
        toolName: "Agent",
          status: "failed",
          isFinal: true,
          errorMsg: "同时运行的子 Agent 已超过 10 个",
      } as unknown as CHAT.Task)
    ).toBe(true);
  });

  it("直接子节点上限拒绝的派发被识别为未创建子会话", () => {
    expect(
      isRejectedDispatch({
        messageType: "tool_call",
        toolName: "Agent",
          status: "failed",
          isFinal: true,
          errorMsg: "Agent 执行失败：单个 Agent 的直接子节点已达上限 5",
      } as unknown as CHAT.Task)
    ).toBe(true);
  });

  it("同树同时存活上限拒绝的派发被识别为未创建子会话", () => {
    expect(
      isRejectedDispatch({
        messageType: "tool_call",
        toolName: "Agent",
        status: "failed",
        isFinal: true,
        errorMsg: "Agent 执行失败：单树同时存活子 Agent 已达上限 10",
      } as unknown as CHAT.Task)
    ).toBe(true);
  });

  it("结构化 agentCreated=false 优先判定为未创建子会话", () => {
    expect(
      isRejectedDispatch({
        messageType: "tool_call",
        toolName: "Agent",
        status: "failed",
        isFinal: true,
        agentCreated: false,
      } as unknown as CHAT.Task)
    ).toBe(true);
  });

  it("结构化 TREE_QUOTA_EXCEEDED 优先判定为未创建子会话", () => {
    expect(
      isRejectedDispatch({
        messageType: "tool_call",
        toolName: "Agent",
        status: "failed",
        isFinal: true,
        errorCode: "TREE_QUOTA_EXCEEDED",
      } as unknown as CHAT.Task)
    ).toBe(true);
  });

  it("rejected 状态按失败展示且识别为未创建子会话", () => {
    const task = {
      messageType: "tool_call",
      toolName: "Agent",
      status: "rejected",
      isFinal: true,
      errorMsg: "单树同时存活子 Agent 已达上限 10",
    } as unknown as CHAT.Task;

    expect(resolveSubAgentDisplay(task).status).toBe("failed");
    expect(isRejectedDispatch(task)).toBe(true);
  });

  it("有真实 childSessionId 的失败不算派发被拒", () => {
    expect(
      isRejectedDispatch({
        messageType: "tool_call",
        toolName: "Agent",
          status: "failed",
          isFinal: true,
          childSessionId: "sub_1",
          errorMsg: "子 Agent 执行失败",
      } as unknown as CHAT.Task)
    ).toBe(false);
  });
});
