import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it, vi } from "vitest";

import { FeaturedConversationsView } from "./view";

describe("FeaturedConversationsView", () => {
  it("renders page title and featured conversation cards", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationsView
          page={{
            total: 1,
            list: [
              {
                featuredId: "featured-list-001",
                sessionId: "session-list-001",
                title: "公开案例",
                summary: "用于列表页渲染",
                coverUrl: "",
                tags: ["写作"],
                publishedAt: "2026-07-06T10:00:00",
                contentLastActiveAt: "2026-07-06T11:00:00",
              },
            ],
          }}
          loading={false}
          pageNo={1}
          pageSize={20}
          onPageChange={vi.fn()}
        />
      </MemoryRouter>
    );

    expect(html).toContain("精品对话");
    expect(html).toContain("公开案例");
    expect(html).toContain("用于列表页渲染");
  });

  it("同名标题多卡时用日期/序号区分，不一排重名", () => {
    const card = (featuredId: string, publishedAt: string) => ({
      featuredId, sessionId: featuredId, title: "生成报告", summary: "生成报告",
      coverUrl: "", tags: [], publishedAt, contentLastActiveAt: publishedAt,
    });
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationsView
          page={{ total: 3, list: [card("a", "2026-07-01T10:00:00"), card("b", "2026-07-02T10:00:00"), card("c", "2026-07-02T10:00:00")] }}
          loading={false} pageNo={1} pageSize={20} onPageChange={vi.fn()}
        />
      </MemoryRouter>
    );
    expect(html).toContain("生成报告 · 2026-07-01");
    expect(html).toContain("生成报告 · 2026-07-02");
    expect(html).toContain("生成报告 · 2026-07-02（2）");
  });

  it("超长同名标题截断后带日期，区分后缀不被 line-clamp 吞掉", () => {
    const longTitle =
      "围绕 Notion、Obsidian 等 4 到 5 款代表产品做一次竞品调研，从功能、用户口碑比较到差异分析，最后产出一份竞品对比的表格";
    const card = (featuredId: string, publishedAt: string) => ({
      featuredId, sessionId: featuredId, title: longTitle, summary: longTitle,
      coverUrl: "", tags: [], publishedAt, contentLastActiveAt: publishedAt,
    });
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationsView
          page={{ total: 2, list: [card("a", "2026-09-02T20:50:01"), card("b", "2026-09-01T21:57:44")] }}
          loading={false} pageNo={1} pageSize={20} onPageChange={vi.fn()}
        />
      </MemoryRouter>
    );
    expect(html).toContain("… · 2026-09-02");
    expect(html).toContain("… · 2026-09-01");
    expect(html).not.toContain(longTitle);
  });

  it("加载失败显示错误+重试，不伪装成暂无精品对话", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationsView
          page={{ total: 0, list: [] }}
          loading={false}
          loadError="网络异常"
          onRetry={vi.fn()}
          pageNo={1}
          pageSize={20}
          onPageChange={vi.fn()}
        />
      </MemoryRouter>
    );
    expect(html).toContain("精品对话加载失败");
    expect(html).toContain("网络异常");
    expect(html).toContain("重试");
    expect(html).not.toContain("暂无已发布的精品对话");
  });

  it("首次加载用同网格骨架占位，不用居中转圈", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <FeaturedConversationsView
          page={{ total: 0, list: [] }}
          loading
          pageNo={1}
          pageSize={20}
          onPageChange={vi.fn()}
        />
      </MemoryRouter>
    );
    expect(html).toContain('data-featured-skeleton="true"');
    expect(html).toContain("aspect-[16/6]");
  });
});
