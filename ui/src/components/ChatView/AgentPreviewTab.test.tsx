import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import type { WorkspaceAgentTab } from "@/components/ActionView/workspaceFiles";
import {
  toAgentToolCardModel,
  toToolCardModelFromTask,
} from "@/conversation/render/toolCardModel";
import { toolPreviewRefFromModel } from "@/conversation/render/toolPreviewRef";

const projectionSpies = vi.hoisted(() => ({
  live: vi.fn(),
  existing: vi.fn(),
}));

const detailSpy = vi.hoisted(() => ({
  props: null as Record<string, unknown> | null,
}));

vi.mock("@/conversation/data/useConversationProjection", () => ({
  useConversationProjection: (...args: unknown[]) => {
    projectionSpies.live(...args);
    return { turns: [] };
  },
  useExistingConversationProjection: (sessionId: string) => {
    projectionSpies.existing(sessionId);
    return { turns: [] };
  },
}));

vi.mock("@/components/Dialogue/AgentDetailPanel", () => ({
  AgentDetailPanel: (props: Record<string, unknown>) => {
    detailSpy.props = props;
    return <div data-agent-detail="true" />;
  },
}));

import { AgentPreviewTab } from "./index";

function buildTab(): WorkspaceAgentTab {
  const task = {
    id: "nested-agent",
    messageId: "nested-agent",
    messageType: "tool_call",
    toolName: "Agent",
    childSessionId: "grandchild",
    childRequestId: "grandchild-req",
    input: { description: "孙 Agent", subagent_type: "Explore" },
  } as unknown as CHAT.Task;
  const model = toAgentToolCardModel(toToolCardModelFromTask(task));
  if (!model) {
    throw new Error("expected agent model");
  }
  return {
    kind: "agent",
    key: "agent:nested-agent",
    toolCallId: "nested-agent",
    title: "孙 Agent",
    previewIdentity: {
      previewKind: "agent",
      sourceSessionId: "child-parent",
      sourceRequestId: "parent-req",
      toolCallId: "nested-agent",
      childSessionId: "grandchild",
      childRequestId: "grandchild-req",
    },
    previewRef: toolPreviewRefFromModel(model),
    fallbackModel: model,
    fallbackChat: {
      sessionId: "child-parent",
      requestId: "parent-req",
    } as CHAT.SessionTurnSummary,
  };
}

describe("AgentPreviewTab 来源会话读取", () => {
  it("只读已存在的来源会话投影，不为来源会话建立实时连接", () => {
    projectionSpies.live.mockClear();
    projectionSpies.existing.mockClear();
    detailSpy.props = null;
    const tab = buildTab();

    const html = renderToStaticMarkup(
      <AgentPreviewTab
        tab={tab}
        currentSource={null}
        currentSessionId="root-session"
        scrollScope="root-conversation"
        onChangeFile={vi.fn()}
        onChangeTask={vi.fn()}
        onChangePlan={vi.fn()}
        onOpenToolDiff={vi.fn()}
        onOpenAgent={vi.fn()}
      />
    );

    expect(html).toContain("data-agent-detail");
    expect(projectionSpies.existing).toHaveBeenCalledWith("child-parent");
    expect(projectionSpies.live).not.toHaveBeenCalled();
    const detailProps = detailSpy.props as Record<string, unknown> | null;
    expect(detailProps?.model).toBe(tab.fallbackModel);
    expect(detailProps?.previewChildSessionId).toBe("grandchild");
  });
});
