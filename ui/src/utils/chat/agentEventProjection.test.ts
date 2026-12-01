import { describe, expect, it } from "vitest";

import { resolveSubAgentDisplay } from "./subagent";
import { applyAgentEventToChat } from "./agentEventProjection";

function createChat(): CHAT.ChatItem {
  return {
    sessionId: "root-session",
    requestId: "root-request",
    query: "q",
    files: [],
    loading: true,
    tasks: [],
    timeline: [],
    multiAgent: { tasks: [] },
  } as unknown as CHAT.ChatItem;
}

describe("applyAgentEventToChat", () => {
  it("live subagent_start 的身份会写回可点击的 Agent 卡", () => {
    const chat = createChat();
    const eventData = {
      messageType: "task",
      messageId: "msg-1",
      taskId: "task-1",
      resultMap: {
        messageType: "tool_call",
        toolName: "Agent",
        toolCallId: "call-1",
        input: { description: "二级任务", subagent_type: "Explore" },
        resultMap: {},
      },
      childSessionId: "sub-agent-2",
      childRequestId: "child-req-2",
    } as unknown as MESSAGE.EventData;

    applyAgentEventToChat(chat, { eventData });

    const task = chat.multiAgent?.tasks[0]?.[0] as CHAT.Task;
    expect(task).toBeTruthy();
    expect(resolveSubAgentDisplay(task)).toMatchObject({
      childSessionId: "sub-agent-2",
      childRequestId: "child-req-2",
    });
  });
});
