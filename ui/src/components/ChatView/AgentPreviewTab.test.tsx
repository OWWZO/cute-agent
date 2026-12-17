import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import type { WorkspaceAgentTab } from "@/components/ActionView/workspaceFiles";
import {
  toAgentToolCardModel,
  toToolCardModel,
} from "@/conversation/render/toolCardModel";
import { toolPreviewRefFromModel } from "@/conversation/render/toolPreviewRef";

const projectionSpies = vi.hoisted(() => ({
  live: vi.fn(),
  existing: vi.fn(),
  readOnly: vi.fn(),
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
  useReadOnlyConversationProjection: (sessionId: string, enabled: boolean, ...rest: unknown[]) => {
    projectionSpies.readOnly(sessionId, enabled, ...rest);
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
  const model = toAgentToolCardModel(
    toToolCardModel({
      protocolVersion: "1.0",
      rowId: "row-nested-agent",
      entityId: "row-nested-agent",
      sessionId: "child-parent",
      runId: "parent-req",
      turnId: "parent-req",
      kind: "subagent",
      status: "RUNNING",
      orderKey: 1,
      createdAt: "2026-12-17T09:00:00Z",
      updatedAt: "2026-12-17T09:00:00Z",
      payload: {
        toolCallId: "nested-agent",
        childSessionId: "grandchild",
        childRequestId: "grandchild-req",
        description: "孙 Agent",
        agentName: "Explore",
        subAgentPhase: "running",
      },
    } as unknown as Parameters<typeof toToolCardModel>[0])
  );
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
  };
}

describe("AgentPreviewTab 来源会话读取", () => {
  it("只读已存在的来源会话投影，不为来源会话建立实时连接", () => {
    projectionSpies.live.mockClear();
    projectionSpies.existing.mockClear();
    projectionSpies.readOnly.mockClear();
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
        onOpenToolDiff={vi.fn()}
        onOpenAgent={vi.fn()}
      />
    );

    expect(html).toContain("data-agent-detail");
    expect(projectionSpies.existing).toHaveBeenCalledWith("child-parent");
    expect(projectionSpies.live).not.toHaveBeenCalled();
    expect(projectionSpies.readOnly).toHaveBeenCalledWith("", false, 8, "full", "");
    const detailProps = detailSpy.props as Record<string, unknown> | null;
    expect(detailProps?.model).toBe(tab.fallbackModel);
    expect(detailProps?.previewChildSessionId).toBe("grandchild");
  });

  it("只读模式按子会话 ID 加载 canonical 投影，并关闭实时订阅与输入框", () => {
    projectionSpies.live.mockClear();
    projectionSpies.readOnly.mockClear();
    detailSpy.props = null;

    renderToStaticMarkup(
      <AgentPreviewTab
        tab={buildTab()}
        currentSource={null}
        currentSessionId="root-session"
        readOnly
        scrollScope="root-conversation"
        onChangeFile={vi.fn()}
        onChangeTask={vi.fn()}
        onOpenToolDiff={vi.fn()}
        onOpenAgent={vi.fn()}
      />
    );

    expect(projectionSpies.readOnly).toHaveBeenCalledWith(
      "grandchild",
      true,
      8,
      "full",
      ""
    );
    expect(projectionSpies.live).not.toHaveBeenCalled();
    const detailProps = detailSpy.props as Record<string, unknown> | null;
    expect(detailProps?.readOnly).toBe(true);
  });
});
