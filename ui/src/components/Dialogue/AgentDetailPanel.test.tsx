import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";

import { buildTurnRenderUnits } from "@/conversation/render/buildTurnRenderUnits";
import type { ConversationRow } from "@/conversation/protocol/rows";
import type { ConversationProjectionView } from "@/conversation/data/useConversationProjection";
import {
  toAgentToolCardModel,
  toToolCardModel,
} from "@/conversation/render/toolCardModel";
import { toolPreviewRefFromModel } from "@/conversation/render/toolPreviewRef";
import { AgentDetailPanel } from "./AgentDetailPanel";

// 本文件每个用例都会 resetModules + 重新动态导入，全量并行跑时单条会超过默认 5s。
vi.setConfig({ testTimeout: 20_000 });

type SubagentRow = Extract<ConversationRow, { kind: "subagent" }>;

const childSessionPayload: SubagentRow["payload"] = {
  toolCallId: "agent-1",
  agentId: "agent-1",
  childSessionId: "sub_agent-1",
  childRequestId: "child-req-1",
  description: "research",
  agentName: "Explore",
  subAgentPhase: "running",
  input: { prompt: "research", subagent_type: "Explore" },
};

function subagentRow(
  payload: SubagentRow["payload"] = childSessionPayload,
  overrides: Partial<SubagentRow> = {}
): SubagentRow {
  return {
    protocolVersion: "3.0",
    rowId: "row-agent",
    entityId: "row-agent",
    sessionId: "s1",
    runId: "r1",
    turnId: "r1",
    kind: "subagent",
    status: "RUNNING",
    orderKey: 2,
    createdAt: "2026-12-08T10:00:00.000Z",
    updatedAt: "2026-12-08T10:00:00.000Z",
    payload,
    ...overrides,
  };
}

function agentProps(payload: SubagentRow["payload"], overrides?: Partial<SubagentRow>) {
  const model = toAgentToolCardModel(toToolCardModel(subagentRow(payload, overrides)));
  if (!model) {
    throw new Error("expected agent model");
  }
  return { model, previewRef: toolPreviewRefFromModel(model) };
}

function projection(
  overrides: Partial<ConversationProjectionView> = {}
): ConversationProjectionView {
  const rows = overrides.rows ?? [];
  return {
    sessionId: "sub_agent-1",
    rows,
    turns: overrides.turns ?? [],
    state: undefined,
    sessionState: null,
    ready: false,
    hasRows: rows.length > 0,
    streaming: false,
    connection: "idle",
    error: null,
    hasOlder: false,
    loadingOlder: false,
    reload: vi.fn(),
    loadOlder: vi.fn(),
    loadingTurnIds: new Set(),
    loadTurnRows: vi.fn(),
    ...overrides,
  };
}

function row(overrides: Record<string, unknown> = {}): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "llm:1",
    entityId: "llm:1",
    sessionId: "sub_agent-1",
    runId: "child-req-1",
    turnId: "child-req-1",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 10,
    createdAt: "2026-12-08T10:00:00.000Z",
    updatedAt: "2026-12-08T10:00:00.000Z",
    payload: { text: "final answer", phase: "final" },
    ...overrides,
  } as unknown as ConversationRow;
}

function rowsView(rows: ConversationRow[]): ConversationProjectionView {
  return projection({
    rows,
    turns: buildTurnRenderUnits(rows),
    ready: true,
    hasRows: true,
  });
}

async function mockProjection(view: ConversationProjectionView) {
  const module = await import(
    "@/conversation/data/useConversationProjection"
  );
  return vi.spyOn(module, "useConversationProjection").mockReturnValue(view);
}

describe("AgentDetailPanel shared conversation renderer", () => {
  it("卡片内容直接来自 subagent 行，不再二次解析", async () => {
    await mockProjection(rowsView([]));
    const props = agentProps({
      ...childSessionPayload,
      childSessionId: "sub_model",
      childRequestId: "child-model",
      agentName: "ModelType",
      description: "model prompt",
    });

    const html = renderToStaticMarkup(
      <AgentDetailPanel {...props} onClose={vi.fn()} />
    );

    expect(html).toContain("ModelType");
    expect(html).not.toContain("TaskType");
  });

  it("running 且 childSessionId 尚未到达时显示建立中", () => {
    const html = renderToStaticMarkup(
      <AgentDetailPanel
        {...agentProps({
          ...childSessionPayload,
          childSessionId: undefined,
          childRequestId: undefined,
          subAgentPhase: "running",
        })}
        onClose={vi.fn()}
      />
    );

    expect(html).toContain("正在建立子会话");
    expect(html).not.toContain("历史身份缺失");
    expect(html).not.toContain("query");
  });

  it("终态且账本没有 childSessionId 时显示历史轨迹不可用", () => {
    const html = renderToStaticMarkup(
      <AgentDetailPanel
        {...agentProps({
          ...childSessionPayload,
          childSessionId: undefined,
          childRequestId: undefined,
          subAgentPhase: "completed",
        }, { status: "COMPLETED" })}
        onClose={vi.fn()}
      />
    );

    expect(html).toContain("历史轨迹不可用");
    expect(html).not.toContain("历史身份缺失");
  });

  it("并发上限拒绝的派发显示未创建子会话，而不是身份缺失", () => {
    const html = renderToStaticMarkup(
      <AgentDetailPanel
        {...agentProps({
          ...childSessionPayload,
          childSessionId: undefined,
          childRequestId: undefined,
          subAgentPhase: "failed",
          errorMsg: "同时运行的子 Agent 已超过 10 个",
        }, { status: "FAILED" })}
        onClose={vi.fn()}
      />
    );

    expect(html).toContain("本次派发未创建子会话");
    expect(html).not.toContain("历史身份缺失");
  });
});

describe("AgentDetailPanel conversation projection", () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.restoreAllMocks();
    vi.resetModules();
  });

  it("有 childSessionId 时先显示连接中，不塞旧轨迹", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(projection({ connection: "connecting" }));
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    const html = renderToStaticMarkup(
      <Panel {...agentProps(childSessionPayload)} onClose={vi.fn()} />
    );

    expect(html).toContain("正在加载会话轨迹");
    expect(html).not.toContain("搜索完成");
    expect(html).not.toContain("历史身份缺失");
  });

  it("订阅键是 childSessionId，不钉在 spawn 时的 childRequestId", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const spy = await mockProjection(projection());
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    renderToStaticMarkup(
      <Panel {...agentProps(childSessionPayload)} onClose={vi.fn()} />
    );

    expect(spy.mock.calls[0]?.[0]).toBe("sub_agent-1");
    expect(spy.mock.calls[0]?.[1]).toBe(true);
  });

  it("面板未打开时不订阅子会话轨迹", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const spy = await mockProjection(projection());
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    renderToStaticMarkup(
      <Panel
        {...agentProps(childSessionPayload)}
        panelOpen={false}
        onClose={vi.fn()}
      />
    );

    expect(spy.mock.calls[0]?.[0]).toBe("sub_agent-1");
    expect(spy.mock.calls[0]?.[1]).toBe(false);
  });

  it("终态子会话没有行时显示无轨迹空态", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(projection({ ready: true }));
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    const html = renderToStaticMarkup(
      <Panel
        {...agentProps(
          { ...childSessionPayload, subAgentPhase: "completed" },
          { status: "COMPLETED" }
        )}
        onClose={vi.fn()}
      />
    );

    expect(html).toContain("没有可用的独立会话轨迹");
    expect(html).not.toContain("正在读取子会话轨迹");
  });

  it("连接失败且没有行时显示读取失败，不伪装成空轨迹", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(
      projection({
        ready: true,
        connection: "error",
        error: "session not found",
      })
    );
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    const html = renderToStaticMarkup(
      <Panel
        {...agentProps(
          { ...childSessionPayload, subAgentPhase: "completed" },
          { status: "COMPLETED" }
        )}
        onClose={vi.fn()}
      />
    );

    expect(html).toContain("会话轨迹读取失败");
    expect(html).not.toContain("没有可用的独立会话轨迹");
  });

  it("渲染提示词与终答各一次", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(
      rowsView([
        row({
          rowId: "turn:child-req-1",
          kind: "userInput",
          orderKey: 1,
          status: "COMPLETED",
          payload: { text: "sub agent prompt" },
        }),
        row({ rowId: "llm:1", orderKey: 2 }),
      ])
    );
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    const html = renderToStaticMarkup(
      <Panel {...agentProps(childSessionPayload)} onClose={vi.fn()} />
    );

    expect(html.split("sub agent prompt").length - 1).toBe(1);
    expect(html.split("final answer").length - 1).toBe(1);
  });

  it("预览面板里点开嵌套子 Agent 使用显式传入的身份", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const spy = await mockProjection(projection());
    spy.mockReturnValue(projection({ sessionId: "sub_host_session" }));
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    const html = renderToStaticMarkup(
      <Panel
        {...agentProps({
          ...childSessionPayload,
          description: "二级子任务",
          childSessionId: undefined,
        })}
        previewChildSessionId="sub_host_session"
        onClose={vi.fn()}
      />
    );

    expect(spy.mock.calls[0]?.[0]).toBe("sub_host_session");
    expect(html).not.toContain("历史身份缺失");
  });

  it("已有只读投影时不订阅实时子会话，也不显示输入框", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const spy = await mockProjection(projection({ connection: "connecting" }));
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");
    const childRows = [row({ rowId: "llm:readonly", orderKey: 2 })];
    const readOnlyProjection = rowsView(childRows);

    const html = renderToStaticMarkup(
      <Panel
        {...agentProps(childSessionPayload)}
        previewProjection={readOnlyProjection}
        readOnly
        onClose={vi.fn()}
      />
    );

    expect(spy.mock.calls[0]?.[1]).toBe(false);
    expect(html).toContain("final answer");
    expect(html).not.toContain("正在加载会话轨迹");
    expect(html).not.toContain("在这个会话里继续对话");
  });

  it("flag 关闭时只显示关闭状态，不重新启用合成投影", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "0");
    vi.resetModules();
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");
    const html = renderToStaticMarkup(
      <Panel {...agentProps(childSessionPayload)} onClose={vi.fn()} />
    );

    expect(html).toContain("子 Agent 详情已关闭");
    expect(html).not.toContain("加载子会话");
    expect(html).not.toContain("query");
  });

  it("重连中保留已收到的行，不切回空态", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const view = rowsView([
      row({ rowId: "llm:1", orderKey: 2, payload: { text: "kept answer" } }),
    ]);
    await mockProjection({
      ...view,
      connection: "reconnecting",
      error: "network",
    });
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");

    const html = renderToStaticMarkup(
      <Panel {...agentProps(childSessionPayload)} onClose={vi.fn()} />
    );

    expect(html).toContain("kept answer");
  });
});

describe("AgentDetailPanel turn replay projection", () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.restoreAllMocks();
    vi.resetModules();
  });

  it("回放子 Agent 时复用 SessionPane 渲染回放 projection 并隐藏输入框", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(rowsView([]));
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");
    const { TurnReplayContext } = await import(
      "@/conversation/replay/TurnReplayContext"
    );
    const childRows = [
      row({
        rowId: "turn:child-turn:header",
        kind: "turnHeader",
        sessionId: "sub_agent-1",
        turnId: "child-turn",
        runId: "child-req-1",
        orderKey: 1,
        payload: {
          state: "COMPLETED",
          status: "COMPLETED",
          runOutcome: "success",
          closed: true,
          conclusionRowId: "llm:child-final",
          runIds: ["child-req-1"],
        },
      }),
      row({
        rowId: "llm:child-final",
        sessionId: "sub_agent-1",
        turnId: "child-turn",
        runId: "child-req-1",
        orderKey: 2,
        payload: { text: "回放子会话回复", phase: "final" },
      }),
    ];
    const childProjection = projection({
      sessionId: "sub_agent-1",
      rows: childRows,
      turns: buildTurnRenderUnits(childRows),
      ready: true,
      hasRows: true,
    });
    const rootProjection = projection({ sessionId: "s1", ready: true });

    const html = renderToStaticMarkup(
      <TurnReplayContext.Provider
        value={{
          active: true,
          status: "playing",
          instanceId: "replay-1",
          rootSessionId: "s1",
          turnId: "r1",
          turnIds: { s1: "r1", "sub_agent-1": "child-turn" },
          turnRunIds: {
            s1: ["r1"],
            "sub_agent-1": ["child-req-1"],
          },
          projections: {
            s1: rootProjection,
            "sub_agent-1": childProjection,
          },
          missingSessionIds: new Set(),
        }}
      >
        <Panel
          {...agentProps(childSessionPayload)}
          hostSessionId="s1"
          sourceRequestId="r1"
          onClose={vi.fn()}
        />
      </TurnReplayContext.Provider>
    );

    expect(html).toContain("回放子会话回复");
    expect(html).not.toContain("在这个会话里继续对话");
    expect(html).not.toContain("正在加载会话轨迹");
  });

  it("回放树缺少子会话时显示明确占位", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(rowsView([]));
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");
    const { TurnReplayContext } = await import(
      "@/conversation/replay/TurnReplayContext"
    );

    const html = renderToStaticMarkup(
      <TurnReplayContext.Provider
        value={{
          active: true,
          status: "playing",
          instanceId: "replay-1",
          rootSessionId: "s1",
          turnId: "r1",
          turnIds: { s1: "r1", "sub_agent-1": "child-turn" },
          turnRunIds: { s1: ["r1"] },
          projections: { s1: projection({ sessionId: "s1", ready: true }) },
          missingSessionIds: new Set(["sub_agent-1"]),
        }}
      >
        <Panel
          {...agentProps(childSessionPayload)}
          hostSessionId="s1"
          sourceRequestId="r1"
          onClose={vi.fn()}
        />
      </TurnReplayContext.Provider>
    );

    expect(html).toContain("子会话回放数据不可用");
    expect(html).not.toContain("在这个会话里继续对话");
  });

  it("同会话的其他轮次仍然读取真实投影，不串用回放数据", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(
      rowsView([
        row({
          rowId: "llm:live",
          sessionId: "sub_agent-1",
          orderKey: 2,
          payload: { text: "实时子会话回复", phase: "final" },
        }),
      ])
    );
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");
    const { TurnReplayContext } = await import(
      "@/conversation/replay/TurnReplayContext"
    );
    const replayChildRows = [
      row({
        rowId: "llm:replay",
        sessionId: "sub_agent-1",
        orderKey: 2,
        payload: { text: "回放子会话回复", phase: "final" },
      }),
    ];

    const html = renderToStaticMarkup(
      <TurnReplayContext.Provider
        value={{
          active: true,
          status: "playing",
          instanceId: "replay-1",
          rootSessionId: "s1",
          turnId: "r1",
          turnIds: { s1: "r1", "sub_agent-1": "child-turn" },
          turnRunIds: { s1: ["r1"], "sub_agent-1": ["child-req-1"] },
          projections: {
            s1: projection({ sessionId: "s1", ready: true }),
            "sub_agent-1": projection({
              sessionId: "sub_agent-1",
              rows: replayChildRows,
              turns: buildTurnRenderUnits(replayChildRows),
              ready: true,
              hasRows: true,
            }),
          },
          missingSessionIds: new Set(),
        }}
      >
        <Panel
          {...agentProps(childSessionPayload)}
          hostSessionId="s1"
          sourceRequestId="other-turn"
          onClose={vi.fn()}
        />
      </TurnReplayContext.Provider>
    );

    expect(html).toContain("实时子会话回复");
    expect(html).not.toContain("回放子会话回复");
  });

  it("legacy sourceRequestId holding childRequestId still uses replay projection", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    await mockProjection(rowsView([]));
    const { AgentDetailPanel: Panel } = await import("./AgentDetailPanel");
    const { TurnReplayContext } = await import(
      "@/conversation/replay/TurnReplayContext"
    );
    const childRows = [
      row({
        rowId: "llm:child-final",
        sessionId: "sub_agent-1",
        turnId: "child-turn",
        runId: "child-req-1",
        orderKey: 2,
        payload: { text: "replay child answer", phase: "final" },
      }),
    ];
    const html = renderToStaticMarkup(
      <TurnReplayContext.Provider
        value={{
          active: true,
          status: "completed",
          instanceId: "replay-1",
          rootSessionId: "s1",
          turnId: "r1",
          turnIds: { s1: "r1", "sub_agent-1": "child-turn" },
          turnRunIds: { s1: ["r1"], "sub_agent-1": ["child-req-1"] },
          projections: {
            s1: projection({ sessionId: "s1", ready: true }),
            "sub_agent-1": projection({
              sessionId: "sub_agent-1",
              rows: childRows,
              turns: buildTurnRenderUnits(childRows),
              ready: true,
              hasRows: true,
            }),
          },
          missingSessionIds: new Set(),
        }}
      >
        <Panel
          {...agentProps(childSessionPayload)}
          hostSessionId="s1"
          sourceRequestId="child-req-1"
          onClose={vi.fn()}
        />
      </TurnReplayContext.Provider>
    );
    expect(html).toContain("replay child answer");
  });
});
