import { describe, expect, it } from "vitest";
import type {
  ConversationRow,
  SubagentPayload,
  ToolCallPayload,
} from "../protocol/rows";
import { toConversationToolTask } from "./conversationToolTask";

type ToolRow = Extract<ConversationRow, { kind: "toolCall" }>;
type SubagentRow = Extract<ConversationRow, { kind: "subagent" }>;

function row(payload: ToolCallPayload): ToolRow {
  return {
    protocolVersion: "1.0",
    rowId: "tool:call_1",
    entityId: "tool:call_1",
    sessionId: "session-1",
    runId: "run-1",
    turnId: "run-1",
    status: "COMPLETED",
    kind: "toolCall",
    orderKey: 1,
    createdAt: "2026-12-08T00:00:00Z",
    updatedAt: "2026-12-08T00:00:00Z",
    payload,
  };
}

function subagentRow(payload: SubagentPayload): SubagentRow {
  return {
    ...row({}),
    rowId: "subagent:call_1",
    entityId: "subagent:call_1",
    kind: "subagent",
    payload,
  };
}

describe("toConversationToolTask", () => {
  it("maps the typed deep_search stage so the card can read query and sources", () => {
    const task = toConversationToolTask(
      row({
        messageType: "deep_search",
        toolName: "deep_search",
        toolCallId: "call_1",
        stage: {
          messageType: "search",
          searchResult: {
            query: "上海今天天气",
            docs: [{ title: "天气网", url: "https://weather.example" }],
          },
        },
      })
    );

    expect(task.messageType).toBe("deep_search");
    expect((task.stage as { messageType?: string })?.messageType).toBe("search");
    expect(task.searchResult?.query).toBe("上海今天天气");
  });

  it("keeps the stage when a specialized card has no nested payload", () => {
    const task = toConversationToolTask(
      row({
        messageType: "browser",
        toolName: "browser",
        input: { action: "click" },
        stage: { messageType: "browser", status: "success" },
      })
    );

    expect(task.messageType).toBe("browser");
    expect(task.toolParam).toEqual({ action: "click" });
  });

  it("never falls back to the literal tool label when toolName is missing", () => {
    const task = toConversationToolTask(
      row({
        toolCallId: "call_1",
        input: { query: "腾讯混元" },
      })
    );

    expect(task.toolName).toBe(
      "工具身份缺失（toolCallId=call_1）"
    );
    expect(task.toolName).not.toBe("tool");
  });

  it("passes streaming tool arguments through to the existing preview reader", () => {
    const streaming = {
      ...row({
        toolCallId: "call_2",
        streamToolKey: "stream:abc",
        toolName: "Bash",
        argumentsText: '{"command":"ls',
        argumentsRaw: '{"command":"ls',
        argsStreaming: true,
        truncated: false,
      }),
      status: "RUNNING" as const,
    };

    const task = toConversationToolTask(streaming);

    expect(task.argumentsText).toBe('{"command":"ls');
    expect(task.argumentsRaw).toBe('{"command":"ls');
    expect(task.argsStreaming).toBe(true);
    expect(task.truncated).toBe(false);
    expect((task as unknown as Record<string, unknown>).argumentsText).toBe(
      '{"command":"ls'
    );
  });

  it("does not synthesize dispatch input for an identityless subagent row", () => {
    const task = toConversationToolTask(
      subagentRow({
        agentName: "Explore",
        description: "正在扫描项目",
      })
    );

    expect(task.toolParam).toBeUndefined();
  });

  it("synthesizes dispatch input only when the subagent row has an identity", () => {
    const task = toConversationToolTask(
      subagentRow({
        childSessionId: "sub_1",
        agentName: "Explore",
        description: "扫描项目",
      })
    );

    expect(task.toolParam).toEqual({
      description: "扫描项目",
      subagent_type: "Explore",
    });
  });

  it("maps subagent identity, background task, tokens, phase and error", () => {
    const task = toConversationToolTask(
      subagentRow({
        childSessionId: "sub_1",
        childRequestId: "req-1",
        toolCallId: "call-1",
        agentId: "agent-1",
        agentName: "Explore",
        description: "扫描项目",
        summary: "完成摘要",
        subAgentPhase: "failed",
        backgroundTaskId: "agent-1",
        totalTokens: 128,
        errorMsg: "子 Agent 执行失败",
      })
    ) as unknown as Record<string, unknown>;

    expect(task.agentId).toBe("agent-1");
    expect(task.childSessionId).toBe("sub_1");
    expect(task.childRequestId).toBe("req-1");
    expect(task.subAgentPhase).toBe("failed");
    expect(task.backgroundTaskId).toBe("agent-1");
    expect(task.totalTokens).toBe(128);
    expect(task.errorMsg).toBe("子 Agent 执行失败");
  });

  it("prefers tool error over subagent error when both exist", () => {
    const toolRow: ToolRow = row({
      toolCallId: "call-2",
      toolName: "Agent",
      error: "工具错误",
    });
    expect(toConversationToolTask(toolRow).errorMsg).toBe("工具错误");
  });
});
