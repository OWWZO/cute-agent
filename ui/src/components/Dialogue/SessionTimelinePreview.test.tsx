import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";

describe("SessionTimelinePreview", () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.resetModules();
  });

  it("根节点会话显示会话轨迹语义并可发送消息", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const sessionModule = await import("@/hooks/useSessionTimeline");
    vi.spyOn(sessionModule, "useSessionTimeline").mockReturnValue({
      ready: true,
      loading: false,
      error: "",
      history: null,
      runs: {},
      activeRequestId: "",
      source: "idle",
      reconnectAttempts: 0,
      reconnectExhausted: false,
      loadingMore: false,
      reload: vi.fn(),
      loadRun: vi.fn(),
      loadMore: vi.fn(),
      observeRun: vi.fn(),
    });
    const { SessionTimelinePreview } = await import("./SessionTimelinePreview");

    const html = renderToStaticMarkup(
      <SessionTimelinePreview
        sessionId="root-session"
        sessionTitle="主会话"
      />
    );

    expect(html).toContain("会话轨迹");
    expect(html).toContain("主会话");
    expect(html).toContain("在这个会话里继续对话…");
    expect(html).not.toContain("子智能体");
    expect(html).not.toContain("正在建立子会话");
  }, 30000);

  it("接收 Agent 卡打开回调，供右侧会话轨迹下钻", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const sessionModule = await import("@/hooks/useSessionTimeline");
    vi.spyOn(sessionModule, "useSessionTimeline").mockReturnValue({
      ready: true,
      loading: false,
      error: "",
      history: null,
      runs: {},
      activeRequestId: "",
      source: "idle",
      reconnectAttempts: 0,
      reconnectExhausted: false,
      loadingMore: false,
      reload: vi.fn(),
      loadRun: vi.fn(),
      loadMore: vi.fn(),
      observeRun: vi.fn(),
    });
    const { SessionTimelinePreview } = await import("./SessionTimelinePreview");
    const onOpenAgent = vi.fn();
    const html = renderToStaticMarkup(
      <SessionTimelinePreview
        sessionId="root-session"
        onOpenAgent={onOpenAgent}
      />
    );

    expect(html).toContain("会话轨迹");
    expect(onOpenAgent).not.toHaveBeenCalled();
  });

  it("渲染当前已加载的全部轮次，不再只取最后 8 轮", async () => {
    vi.stubEnv("VITE_SUBAGENT_CHILD_SESSION", "1");
    vi.resetModules();
    const viewModule = await import("@/hooks/useSessionTimelineView");
    const turns = Array.from({ length: 9 }, (_, index) => ({
      key: `turn-${index}`,
      chat: {
        sessionId: "root-session",
        requestId: `req-${index}`,
        query: `问题${index}`,
        files: [],
        responseType: "txt",
        loading: false,
        forceStop: false,
        tasks: [],
        thought: "",
        response: "",
        taskStatus: 0,
        tip: "",
        multiAgent: { tasks: [] },
        timeline: [],
        replayLoaded: true,
        replayAvailable: true,
        metrics: { status: "SUCCESS" },
      } as never,
    }));
    vi.spyOn(viewModule, "useSessionTimelineView").mockReturnValue({
      ready: true,
      loading: false,
      loadingMore: false,
      error: "",
      history: {
        sessionId: "root-session",
        title: "主会话",
        status: "SUCCESS",
        runs: [],
        hasMore: false,
        nextCursor: null,
      } as never,
      runs: {},
      activeRequestId: "",
      source: "history",
      reconnectAttempts: 0,
      reconnectExhausted: false,
      reload: vi.fn(),
      loadRun: vi.fn(),
      loadMore: vi.fn(),
      observeRun: vi.fn(),
      pendingRun: null,
      setPendingRun: vi.fn(),
      rounds: [],
      turns,
    });
    const { SessionTimelinePreview } = await import("./SessionTimelinePreview");

    const html = renderToStaticMarkup(
      <SessionTimelinePreview sessionId="root-session" sessionTitle="主会话" />
    );

    expect(html).toContain("问题0");
    expect(html).toContain("问题8");
    expect(html).not.toContain("显示更早的");
  });
});
