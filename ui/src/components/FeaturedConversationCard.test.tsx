import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import { MemoryRouter } from "react-router-dom";

import FeaturedConversationCard from "./FeaturedConversationCard";

function renderCard(props: {
  title: string;
  summary: string;
  variant?: "grid" | "row";
}) {
  return renderToStaticMarkup(
    <MemoryRouter>
    <FeaturedConversationCard
      card={{
        featuredId: "featured-1",
        sessionId: "session-1",
        title: props.title,
        summary: props.summary,
        tags: [],
      }}
      variant={props.variant}
      onSelect={vi.fn()}
    />
    </MemoryRouter>
  );
}

describe("FeaturedConversationCard", () => {
  it.each(["grid", "row"] as const)(
    "%s 布局下摘要与标题重复时只渲染一次",
    (variant) => {
      const text = "围绕 Notion、Obsidian 等代表产品做一次竞品调研";
      const html = renderCard({ title: text, summary: `${text}。`, variant });

      expect(html.match(/竞品调研/g)).toHaveLength(1);
    }
  );

  it("默认当前页打开，仅小图标新窗口（动效批次 D）", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationCard
          card={{
            featuredId: "featured-1",
            sessionId: "session-1",
            title: "标题",
            summary: "摘要",
            tags: [],
          }}
        />
      </MemoryRouter>
    );
    const anchors = html.match(/<a [^>]*>/g) ?? [];
    expect(anchors).toHaveLength(2);
    // 主链接当前页：无 target；小图标显式新窗口。
    expect(anchors[0]).toContain('href="/featured-conversations/featured-1"');
    expect(anchors[0]).not.toContain("target=");
    expect(anchors[1]).toContain('aria-label="在新窗口打开"');
    expect(anchors[1]).toContain('target="_blank"');
    expect(anchors[1]).toContain('rel="noreferrer"');
  });

  it("摘要包含标题之外的信息时照常渲染", () => {
    const html = renderCard({
      title: "分析糖尿病患病率趋势",
      summary: "分析糖尿病患病率趋势，并绘制趋势图表。",
    });

    expect(html).toContain("并绘制趋势图表");
  });
});
