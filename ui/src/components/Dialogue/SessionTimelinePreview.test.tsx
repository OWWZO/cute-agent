import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";

import type { ConversationProjectionView } from "@/conversation/data/useConversationProjection";
import type { ConversationRow } from "@/conversation/protocol/rows";
import { buildTurnRenderUnits } from "@/conversation/render/buildTurnRenderUnits";

function row(overrides: Record<string, unknown> = {}): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "turn:req-0",
    entityId: "turn:req-0",
    sessionId: "root-session",
    runId: "req-0",
    turnId: "req-0",
    kind: "userInput",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-08T10:00:00.000Z",
    updatedAt: "2026-12-08T10:00:00.000Z",
    payload: { text: "问题0" },
    ...overrides,
  } as unknown as ConversationRow;
}

function view(rows: ConversationRow[] = []): ConversationProjectionView {
  return {
    sessionId: "root-session",
    rows,
    turns: buildTurnRenderUnits(rows),
    state: undefined,
    sessionState: null,
    ready: true,
    hasRows: rows.length > 0,
    streaming: false,
    connection: "live",
    error: null,
    hasOlder: false,
    loadingOlder: false,
    reload: vi.fn(),
    loadOlder: vi.fn(),
    loadingTurnIds: new Set(),
    loadTurnRows: vi.fn(),
  };
}

async function loadWithProjection(projection: ConversationProjectionView) {
  const module = await import(
    "@/conversation/data/useConversationProjection"
  );
  vi.spyOn(module, "useConversationProjection").mockReturnValue(projection);
  return import("./SessionTimelinePreview");
}

describe("SessionTimelinePreview", () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.restoreAllMocks();
    vi.resetModules();
  });

  it("根节点会话显示会话轨迹语义并可发送消息", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const { SessionTimelinePreview } = await loadWithProjection(view());

    const html = renderToStaticMarkup(
      <SessionTimelinePreview sessionId="root-session" sessionTitle="主会话" />
    );

    expect(html).toContain("会话轨迹");
    expect(html).toContain("主会话");
    expect(html).toContain("在这个会话里继续对话…");
    expect(html).not.toContain("子智能体");
    expect(html).not.toContain("正在建立子会话");
  // 首条用例要冷启动整棵会话渲染图（含 OpenUI 官方组件库与两份 spec），
  // 并行跑全量测试时 60s 仍可能不够；这里只放宽超时，不改变断言。
  }, 120000);

  it("接收 Agent 卡打开回调，供右侧会话轨迹下钻", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const onOpenAgent = vi.fn();
    const { SessionTimelinePreview } = await loadWithProjection(view());

    const html = renderToStaticMarkup(
      <SessionTimelinePreview
        sessionId="root-session"
        onOpenAgent={onOpenAgent}
      />
    );

    expect(html).toContain("会话轨迹");
    expect(onOpenAgent).not.toHaveBeenCalled();
  }, 60000);

  it("渲染投影返回的全部轮次，不再按 8 轮截断", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const rows = Array.from({ length: 9 }, (_, index) =>
      row({
        rowId: `turn:req-${index}`,
        entityId: `turn:req-${index}`,
        runId: `req-${index}`,
        turnId: `req-${index}`,
        orderKey: index * 10,
        payload: { text: `问题${index}` },
      })
    );
    const { SessionTimelinePreview } = await loadWithProjection(view(rows));

    const html = renderToStaticMarkup(
      <SessionTimelinePreview sessionId="root-session" sessionTitle="主会话" />
    );

    expect(html).toContain("问题0");
    expect(html).toContain("问题8");
    expect(html).not.toContain("显示更早的");
  }, 60000);
});
