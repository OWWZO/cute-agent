import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

const chatViewMock = vi.fn((props: any) => (
  <div
    data-chat-view="true"
    data-read-only={String(Boolean(props.readOnly))}
    data-turn-count={String(props.readOnlyProjection?.turns?.length ?? 0)}
  >
    {props.readOnlyProjection?.turns?.[0]?.userInput?.payload?.text || "empty"}
  </div>
));

vi.mock("@/components/ChatView", () => ({default: (props: any) => chatViewMock(props),}));

import { FeaturedConversationDetailView } from "./view";
import type { ConversationProjectionView } from "@/conversation/data/useConversationProjection";

function featuredProjection(): ConversationProjectionView {
  return {
    sessionId: "session-detail-001",
    rows: [],
    turns: [
      {
        key: "turn-detail-001",
        turnId: "turn-detail-001",
        runId: "req-detail-001",
        userInput: {
          protocolVersion: "3.0",
          rowId: "user:req-detail-001",
          entityId: "user:req-detail-001",
          sessionId: "session-detail-001",
          runId: "req-detail-001",
          turnId: "turn-detail-001",
          kind: "userInput",
          status: "COMPLETED" as const,
          orderKey: 1,
          createdAt: "2026-07-06T10:00:00Z",
          updatedAt: "2026-07-06T10:00:00Z",
          payload: { text: "请给我一个示例", accepted: true },
        },
        rows: [],
        runStatus: "COMPLETED" as const,
        status: "COMPLETED" as const,
        outcome: "success" as const,
      },
    ],
    state: undefined,
    sessionState: null,
    ready: true,
    hasRows: true,
    streaming: false,
    connection: "live",
    error: null,
    hasOlder: false,
    loadingOlder: false,
    reload: () => undefined,
    loadOlder: () => undefined,
    loadingTurnIds: new Set<string>(),
    loadTurnRows: async () => undefined,
  };
}

describe("FeaturedConversationDetailView", () => {
  beforeEach(() => {
    chatViewMock.mockClear();
  });

  it("removes the top meta card and maximizes the read-only transcript area", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationDetailView
          loading={false}
          projection={featuredProjection()}
          detail={{
            featuredId: "featured-detail-001",
            sessionId: "session-detail-001",
            title: "精品详情",
            summary: "只读案例",
            tags: ["研究"],
            coverUrl: "",
            publishedAt: "2026-07-06T10:00:00",
            contentLastActiveAt: "2026-07-06T11:00:00",
            contentAvailable: true,
            contentUnavailableReason: "",
            history: {
              sessionId: "session-detail-001",
              title: "原会话",
              status: "SUCCESS",
              collaborationMode: "normal",
              runCount: 1,
              finishedRunCount: 1,
              failedRunCount: 0,
              latestRequestId: "req-detail-001",
              startedAt: "2026-07-06T10:00:00",
              lastActiveAt: "2026-07-06T11:00:00",
              runs: [
                {
                  requestId: "req-detail-001",
                  status: "SUCCESS",
                  queryPreview: "请给我一个示例",
                  finalSummaryText: "这是最终结论",
                  startedAt: "2026-07-06T10:00:00",
                  finishedAt: "2026-07-06T11:00:00",
                  hasReplay: true,
                },
              ],
            },
          }}
        />
      </MemoryRouter>
    );

    expect(html).not.toContain("内容最近更新");
    expect(html).not.toContain("只读回放");
    expect(html).toContain("返回");
    expect(html).toContain('data-chat-view="true"');
    expect(html).toContain('data-read-only="true"');
    expect(html).toContain("请给我一个示例");
    expect(html).toContain('data-turn-count="1"');
    expect(chatViewMock).toHaveBeenCalledTimes(1);
    expect(chatViewMock.mock.calls[0]?.[0]).toMatchObject({
      readOnly: true,
      readOnlyProjection: expect.objectContaining({
        sessionId: "session-detail-001",
      }),
      conversation: expect.objectContaining({
        sessionId: "session-detail-001",
        productType: "task",
      }),
    });
  });

  it("renders a readable fallback when live content is unavailable", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationDetailView
          loading={false}
          detail={{
            featuredId: "featured-detail-002",
            sessionId: "session-detail-002",
            title: "异常案例",
            summary: "正文暂不可用",
            tags: [],
            coverUrl: "",
            publishedAt: "2026-07-06T10:00:00",
            contentLastActiveAt: "",
            contentAvailable: false,
            contentUnavailableReason: "session_history_missing",
            history: null,
          }}
        />
      </MemoryRouter>
    );

    expect(html).toContain("正文暂不可用");
    expect(html).toContain("历史记录已不存在");
    expect(html).not.toContain("session_history_missing");
    expect(chatViewMock).not.toHaveBeenCalled();
  });

  it("首次加载骨架占位；返回同标签导航不新开页", () => {
    const loadingHtml = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationDetailView loading detail={null} />
      </MemoryRouter>
    );
    expect(loadingHtml).toContain('data-featured-detail-skeleton="true"');
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationDetailView loading={false} detail={null} />
      </MemoryRouter>
    );
    expect(html).toContain("返回精品对话");
    expect(html).not.toContain('target="_blank"');
  });
});
