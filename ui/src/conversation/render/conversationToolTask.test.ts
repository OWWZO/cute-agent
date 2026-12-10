import { describe, expect, it } from "vitest";
import type { ConversationRow } from "../protocol/rows";
import { toConversationToolTask } from "./conversationToolTask";

function row(payload: Record<string, unknown>): ConversationRow {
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
    expect(task.resultMap?.messageType).toBe("search");
    expect(task.resultMap?.searchResult?.query).toBe("上海今天天气");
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
    expect(task.resultMap?.toolParam).toEqual({ action: "click" });
  });

  it("never falls back to the literal tool label when toolName is missing", () => {
    const task = toConversationToolTask(
      row({
        toolCallId: "call_1",
        input: { query: "腾讯混元" },
      })
    );

    expect(task.resultMap?.toolName).toBe(
      "工具身份缺失（toolCallId=call_1）"
    );
    expect(task.resultMap?.toolName).not.toBe("tool");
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

    expect(task.resultMap?.argumentsText).toBe('{"command":"ls');
    expect(task.resultMap?.argumentsRaw).toBe('{"command":"ls');
    expect(task.resultMap?.argsStreaming).toBe(true);
    expect(task.resultMap?.truncated).toBe(false);
    expect((task as unknown as Record<string, unknown>).argumentsText).toBe(
      '{"command":"ls'
    );
  });

  it("does not synthesize dispatch input for an identityless subagent row", () => {
    const task = toConversationToolTask({
      ...row({
        agentName: "Explore",
        description: "正在扫描项目",
        status: "RUNNING",
      }),
      kind: "subagent",
    });

    expect(task.resultMap?.toolParam).toBeUndefined();
  });

  it("synthesizes dispatch input only when the subagent row has an identity", () => {
    const task = toConversationToolTask({
      ...row({
        childSessionId: "sub_1",
        agentName: "Explore",
        description: "扫描项目",
      }),
      kind: "subagent",
    });

    expect(task.resultMap?.toolParam).toEqual({
      description: "扫描项目",
      subagent_type: "Explore",
      prompt: "",
    });
  });
});
