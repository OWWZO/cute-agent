import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";

import WelcomeView from "./WelcomeView";

describe("WelcomeView featured cards", () => {
  it("renders featured section and view-all link when cards are provided", () => {
    const baseProps = {
      currentConversation: {
        id: "conversation-1",
        sessionId: "session-1",
        title: "新对话",
        productType: "task",
        collaborationMode: "normal",
        mainAgentKey: "general-purpose",
        mainAgentDisplayName: "通用助手",
        createdAt: 0,
        updatedAt: 0,
        chatTitle: "",
      } as unknown as CHAT.ConversationHistory,
      product: {
        type: "task",
        name: "通用任务",
        placeholder: "请输入问题",
        img: "icon-chat",
        color: "text-[#4040FF]",
      } as unknown as CHAT.Product,
      videoModalOpen: undefined,
      onCollaborationModeChange: () => {},
      onSend: () => {},
      onSendQuestion: () => {},
      onOpenVideo: () => {},
      onCloseVideo: () => {},
    };

    const html = renderToStaticMarkup(
      <MemoryRouter>
        <WelcomeView
          featuredCards={[
            {
              featuredId: "featured-home-001",
              sessionId: "session-featured-001",
              title: "精品案例",
              summary: "公开展示的会话",
              coverUrl: "https://file.example.com/cover.png",
              tags: ["研究"],
              publishedAt: "2026-07-06T10:00:00",
              contentLastActiveAt: "2026-07-06T11:00:00",
            },
          ]}
          {...baseProps}
        />
      </MemoryRouter>
    );

    // 未下发首发窗口身份时，欢迎输入框不参与 shared layout。
    expect(html).not.toContain("data-composer-layout-id");
    expect(html).toContain("精品对话");
    expect(html).toContain("查看全部");
    expect(html).toContain("精品案例");
  });
});

describe("WelcomeView 首发 FLIP 武装", () => {
  it("下发 composerFlipLayoutId 时输入框带 shared layout 身份", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <WelcomeView
          featuredCards={[]}
          composerFlipLayoutId="composer-session-1"
          currentConversation={
            {
              id: "conversation-1",
              sessionId: "session-1",
              title: "新对话",
              productType: "task",
              collaborationMode: "normal",
              mainAgentKey: "general-purpose",
              mainAgentDisplayName: "通用助手",
              createdAt: 0,
              updatedAt: 0,
              chatTitle: "",
            } as unknown as CHAT.ConversationHistory
          }
          product={
            {
              type: "task",
              name: "通用任务",
              placeholder: "请输入问题",
              img: "icon-chat",
              color: "text-[#4040FF]",
            } as unknown as CHAT.Product
          }
          onCollaborationModeChange={() => {}}
          onSend={() => {}}
          onSendQuestion={() => {}}
          onOpenVideo={() => {}}
          onCloseVideo={() => {}}
        />
      </MemoryRouter>
    );

    expect(html).toContain('data-composer-layout-id="composer-session-1"');
  });
});

describe("WelcomeView 首屏构图稳定（动效计划 4.1/4.2）", () => {
  function renderWelcome(featuredCards: unknown[]) {
    return renderToStaticMarkup(
      <MemoryRouter>
        <WelcomeView
          featuredCards={featuredCards as never}
          currentConversation={
            {
              id: "conversation-1",
              sessionId: "session-1",
              title: "新对话",
              productType: "task",
              collaborationMode: "normal",
              mainAgentKey: "general-purpose",
              mainAgentDisplayName: "通用助手",
              createdAt: 0,
              updatedAt: 0,
              chatTitle: "",
            } as unknown as CHAT.ConversationHistory
          }
          product={
            {
              type: "task",
              name: "通用任务",
              placeholder: "请输入问题",
              img: "icon-chat",
              color: "text-[#4040FF]",
            } as unknown as CHAT.Product
          }
          onCollaborationModeChange={() => {}}
          onSend={() => {}}
          onSendQuestion={() => {}}
          onOpenVideo={() => {}}
          onCloseVideo={() => {}}
        />
      </MemoryRouter>
    );
  }

  it("精品卡晚到只在输入框下方追加，不改变上方布局与顶部间距", () => {
    const withoutCards = renderWelcome([]);
    const withCards = renderWelcome([
      {
        featuredId: "featured-home-001",
        sessionId: "session-featured-001",
        title: "精品案例",
        summary: "公开展示的会话",
        coverUrl: "https://file.example.com/cover.png",
        tags: ["研究"],
        publishedAt: "2026-07-06T10:00:00",
        contentLastActiveAt: "2026-07-06T11:00:00",
      },
    ]);

    for (const html of [withoutCards, withCards]) {
      // 确定构图：不随精品数据在居中/顶对齐之间切换，顶部间距恒定。
      expect(html).not.toMatch(/flex-col items-center justify-center/);
      expect(html).toContain("justify-start");
      expect(html).toContain("pt-6 md:pt-8 lg:pt-10");
    }
    expect(withCards).toContain("精品对话");
  });

  it("分类横滚超宽时首项可达：容器不居中挤压，胶囊组靠 auto margin 居中", () => {
    const html = renderWelcome([]);
    expect(html).not.toMatch(/justify-center[^"]*overflow-x-auto/);
    expect(html).toMatch(
      /overflow-x-auto[^>]*>\s*<div class="[^"]*\bmx-auto\b/
    );
  });
});
