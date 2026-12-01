import { describe, expect, it } from "vitest";

import { applyAgentEventToChat } from "./agentEventProjection";
import { buildSessionTimelineRounds } from "./sessionTimelineChat";
import { resolveSubAgentDisplay } from "./subagent";

function createChat(): CHAT.ChatItem {
  return {
    sessionId: "host-session",
    requestId: "host-request",
    query: "q",
    files: [],
    loading: true,
    tasks: [],
    timeline: [],
    multiAgent: { tasks: [] },
  } as unknown as CHAT.ChatItem;
}

function subagentStartEvent(): MESSAGE.EventData {
  return {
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
}

describe("多个预览入口的身份一致性", () => {
  it("主入口实时卡与会话轨迹预览从同一事件得到相同身份", () => {
    const liveChat = createChat();
    applyAgentEventToChat(liveChat, { eventData: subagentStartEvent() });
    const liveCard = liveChat.multiAgent?.tasks[0]?.[0] as CHAT.Task;
    const liveDisplay = resolveSubAgentDisplay(liveCard);

    const eventData = subagentStartEvent();
    const rounds = buildSessionTimelineRounds({
      sessionId: "host-session",
      history: {
        sessionId: "host-session",
        title: "主会话",
        runs: [{
          requestId: "host-request",
          status: "RUNNING",
          hasReplay: true,
        }],
      } as never,
      sources: {
        "host-request": {
          status: "RUNNING",
          loaded: true,
          items: [],
          replayFrames: [{
            reqId: "host-request",
            itemId: "tool:call-1",
            status: "success",
            resultMap: { eventData },
          }] as never,
        },
      },
    });
    const previewCard = rounds[0]?.multiAgent?.tasks[0]?.[0] as CHAT.Task;
    const previewDisplay = resolveSubAgentDisplay(previewCard);

    expect({
      childSessionId: previewDisplay.childSessionId,
      childRequestId: previewDisplay.childRequestId,
    }).toEqual({
      childSessionId: liveDisplay.childSessionId,
      childRequestId: liveDisplay.childRequestId,
    });
  });
});
