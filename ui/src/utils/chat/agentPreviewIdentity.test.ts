import { describe, expect, it } from "vitest";

import type { WorkspaceAgentTab } from "@/components/ActionView/workspaceFiles";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";
import {
  buildAgentPreviewIdentity,
  resolveAgentPreviewFallbackSessionId,
  resolveAgentPreviewIdentity,
} from "./agentPreviewIdentity";

function previewRef(
  overrides: Partial<ToolPreviewRef> = {}
): ToolPreviewRef {
  return {
    rowId: "row-1",
    toolCallId: "call-1",
    toolName: "Agent",
    messageType: "tool_call",
    status: "running",
    ...overrides,
  };
}

function createTab(
  overrides: Partial<WorkspaceAgentTab> = {}
): WorkspaceAgentTab {
  return {
    kind: "agent",
    key: "agent:call-1",
    toolCallId: "call-1",
    title: "Explore",
    previewRef: previewRef(),
    fallbackModel: {} as WorkspaceAgentTab["fallbackModel"],
    ...overrides,
  } as WorkspaceAgentTab;
}

describe("resolveAgentPreviewIdentity", () => {
  it("所有入口共用同一套身份快照生成", () => {
    const snapshot = buildAgentPreviewIdentity({
      ref: previewRef({
        childSessionId: "shared-session",
        childRequestId: "shared-request",
      }),
      sessionId: "host-session",
      requestId: "host-request",
    });

    expect(snapshot).toEqual({
      childSessionId: "shared-session",
      childRequestId: "shared-request",
      toolCallId: "call-1",
      sourceSessionId: "host-session",
      sourceRequestId: "host-request",
    });
    expect(
      resolveAgentPreviewIdentity({
        tab: createTab({
          previewIdentity: { previewKind: "agent", ...snapshot },
        }),
      })
    ).toEqual(snapshot);
  });

  it("来源会话实时 ref 优先于打开时的快照", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({
        previewIdentity: {
          previewKind: "agent",
          childSessionId: "snapshot-session",
          childRequestId: "snapshot-request",
        },
      }),
      resolvedRef: previewRef({
        childSessionId: "live-session",
        childRequestId: "live-request",
      }),
    });

    expect(identity).toEqual({
      childSessionId: "live-session",
      childRequestId: "live-request",
      toolCallId: "call-1",
    });
  });

  it("快照只做最后兜底，不与实时 ref 跨候选拼字段", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({
        previewIdentity: {
          previewKind: "agent",
          childSessionId: "snapshot-session",
          childRequestId: "snapshot-request",
        },
      }),
      resolvedRef: previewRef({ childSessionId: "live-session" }),
    });

    expect(identity).toEqual({
      childSessionId: "live-session",
      childRequestId: undefined,
      toolCallId: "call-1",
    });
    expect(identity.childRequestId).not.toBe("snapshot-request");
  });

  it("快照缺失时从 tab 的 previewRef 恢复身份", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({
        previewRef: previewRef({
          childSessionId: "tab-session",
          childRequestId: "tab-request",
        }),
      }),
    });

    expect(identity).toEqual({
      childSessionId: "tab-session",
      childRequestId: "tab-request",
      toolCallId: "call-1",
      sourceSessionId: undefined,
      sourceRequestId: undefined,
    });
  });

  it("身份来自 tab 兜底时，来源会话跟着快照走", () => {
    const identity = resolveAgentPreviewIdentity({
      tab: createTab({
        previewRef: previewRef({
          childSessionId: "child-session",
          childRequestId: "child-request",
        }),
        previewIdentity: {
          previewKind: "agent",
          sourceSessionId: "child-host-session",
          sourceRequestId: "child-host-request",
        },
      }),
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
    expect(resolveAgentPreviewFallbackSessionId("main-session", "")).toBe(
      "main-session"
    );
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
