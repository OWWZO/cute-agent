import { describe, expect, it } from "vitest";

import type { WorkspaceAgentTab } from "@/components/ActionView/workspaceFiles";
import {
  resolveAgentPreviewFallbackSessionId,
  resolveAgentPreviewIdentity,
} from "./agentPreviewIdentity";
import { buildAgentPreviewIdentity } from "./agentPreviewIdentity";

function createTab(
  overrides: Partial<WorkspaceAgentTab> = {}
): WorkspaceAgentTab {
  return {
    kind: "agent",
    key: "agent:call-1",
    toolCallId: "call-1",
    title: "Explore",
    fallbackTool: {
      messageType: "tool_call",
      resultMap: { toolName: "Agent", toolCallId: "call-1" },
    } as unknown as CHAT.Task,
    fallbackChat: { sessionId: "fallback-session" } as CHAT.ChatItem,
    ...overrides,
  } as WorkspaceAgentTab;
}

function agentCard(
  childSessionId: string,
  childRequestId?: string
): CHAT.Task {
  return {
    messageType: "tool_call",
    resultMap: {
      toolName: "Agent",
      toolCallId: "call-1",
      childSessionId,
      childRequestId,
      resultMap: {},
    },
  } as unknown as CHAT.Task;
}

describe("resolveAgentPreviewIdentity", () => {
  it("所有入口共用同一套身份快照生成", () => {
    const task = agentCard("shared-session", "shared-request");
    const chat = {
      sessionId: "host-session",
      requestId: "host-request",
    } as unknown as CHAT.ChatItem;
    const snapshot = buildAgentPreviewIdentity({ task, chat });

    expect(snapshot).toEqual({
      childSessionId: "shared-session",
      childRequestId: "shared-request",
      toolCallId: "call-1",
      sourceSessionId: "host-session",
      sourceRequestId: "host-request",
    });
    expect(resolveAgentPreviewIdentity({
      tab: createTab({
        previewIdentity: { previewKind: "agent", ...snapshot },
      }),
    })).toEqual(snapshot);
  });

  it("来源会话实时卡优先于打开时的快照", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({
        previewIdentity: {
          previewKind: "agent",
          childSessionId: "snapshot-session",
          childRequestId: "snapshot-request",
        },
      }),
      resolvedTool: agentCard("live-session", "live-request"),
    });

    expect(identity).toEqual({
      childSessionId: "live-session",
      childRequestId: "live-request",
      toolCallId: "call-1",
    });
  });

  it("快照只做最后兜底，不与实时卡跨候选拼字段", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({
        previewIdentity: {
          previewKind: "agent",
          childSessionId: "snapshot-session",
          childRequestId: "snapshot-request",
        },
      }),
      resolvedTool: {
        messageType: "tool_call",
        resultMap: {
          toolName: "Agent",
          toolCallId: "call-1",
          childSessionId: "live-session",
          resultMap: {},
        },
      } as unknown as CHAT.Task,
    });

    expect(identity).toEqual({
      childSessionId: "live-session",
      childRequestId: undefined,
      toolCallId: "call-1",
    });
    expect(identity.childRequestId).not.toBe("snapshot-request");
  });

  it("快照缺失时从实时解析卡恢复身份", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab(),
      resolvedTool: agentCard("live-session", "live-request"),
    });

    expect(identity).toEqual({
      childSessionId: "live-session",
      childRequestId: "live-request",
      toolCallId: "call-1",
    });
  });

  it("快照与实时卡都缺失时从 fallbackTool 恢复", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({ fallbackTool: agentCard("fallback-session") }),
    });

    expect(identity.childSessionId).toBe("fallback-session");
  });

  it("身份来自子会话 fallback 卡时，来源会话也必须跟着子会话走", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({
        fallbackTool: agentCard("child-session", "child-request"),
        fallbackChat: {
          sessionId: "child-host-session",
          requestId: "child-host-request",
        } as CHAT.ChatItem,
      }),
      resolvedChat: {
        sessionId: "main-session",
        requestId: "main-request",
      } as CHAT.ChatItem,
    });

    expect(identity).toEqual({
      childSessionId: "child-session",
      childRequestId: "child-request",
      toolCallId: "call-1",
      sourceSessionId: "child-host-session",
      sourceRequestId: "child-host-request",
    });
  });

  it("从子会话预览继续打开孙 Agent 时使用子会话作为 fallback 宿主", () => {
    expect(
      resolveAgentPreviewFallbackSessionId("main-session", "child-session")
    ).toBe("child-session");
    expect(
      resolveAgentPreviewFallbackSessionId("main-session", "")
    ).toBe("main-session");
  });

  it("最后从当前会话中同 toolCallId 的卡恢复", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab(),
      resolvedChat: {
        sessionId: "host-session",
        multiAgent: { tasks: [[agentCard("chat-session", "chat-request")]] },
      } as unknown as CHAT.ChatItem,
    });

    expect(identity).toEqual({
      childSessionId: "chat-session",
      childRequestId: "chat-request",
      toolCallId: "call-1",
      sourceSessionId: "host-session",
      sourceRequestId: undefined,
    });
  });

  it("子轮次 chat 没有 multiAgent 分组时仍能按身份找到卡", () => {
    const nested = agentCard("nested-session", "nested-request") as unknown as Record<string, unknown>;
    nested.id = "call-1";
    nested.messageId = "call-1";
    const identity = resolveAgentPreviewIdentity({
      tab: createTab(),
      resolvedChat: {
        sessionId: "child-session",
        toolCallId: "call-1",
      } as unknown as CHAT.ChatItem,
      resolvedTool: nested as unknown as CHAT.Task,
    });

    expect(identity).toEqual({
      childSessionId: "nested-session",
      childRequestId: "nested-request",
      toolCallId: "call-1",
      sourceSessionId: "child-session",
      sourceRequestId: undefined,
    });
  });

  it("所有来源都没有身份时才返回空", () => {
    const identity = resolveAgentPreviewIdentity({ tab: createTab() });

    expect(identity).toEqual({
      childSessionId: undefined,
      childRequestId: undefined,
      toolCallId: "call-1",
    });
  });
});
