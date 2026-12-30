import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import { MemoryRouter } from "react-router-dom";

import FeaturedConversationCard from "./FeaturedConversationCard";

function renderCard(props: {
  title: string;
  summary: string;
  variant?: "grid" | "row";
  publishedAt?: string;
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
        publishedAt: props.publishedAt,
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

  it("摘要清洗 shell 命令，只保留人话结论", () => {
    const html = renderCard({
      title: "清理工作区",
      summary: "已整理交付文件。rm -rf /tmp/old && ls -la；git status --porcelain",
    });
    expect(html).toContain("已整理交付文件");
    expect(html).not.toContain("rm -rf");
    expect(html).not.toContain("git status");
  });

  it("摘要全是 shell 命令时给人话占位，不暴露命令", () => {
    const html = renderCard({
      title: "清理工作区",
      summary: "rm -rf build/output",
    });
    expect(html).not.toContain("rm -rf");
    expect(html).toContain("打开查看完整会话过程与结论");
  });

  it("无封面时占位有会话回放信息，不是整块灰空白", () => {
    const html = renderCard({ title: "竞品调研", summary: "对比三款产品" });
    expect(html).toContain("会话回放");
    expect(html).toContain("完整过程与结论");
  });

  it("摘要句中嵌的 rm 命令和 shell 引子一并清洗", () => {
    const html = renderCard({
      title: "删除后确认小目录",
      summary:
        "用 shell 工具执行：rm -rf e2e-tour-20261222，然后确认该目录已不存在并汇报结果。",
    });
    expect(html).not.toContain("rm -rf");
    expect(html).not.toContain("e2e-tour");
    expect(html).not.toContain("shell");
    expect(html).toContain("确认该目录已不存在");
  });

  it("无封面占位有明确标识和会话信息，不是空白块", () => {
    const html = renderCard({ title: "竞品调研", summary: "对比三款产品" });
    expect(html).toContain('data-testid="featured-cover-placeholder"');
    expect(html).toContain("会话回放");
  });

  it("无封面占位不是骨架条，副标题单行且不重复日期", () => {
    const html = renderCard({
      title: "竞品调研",
      summary: "对比三款产品",
      publishedAt: "2026-12-30T00:00:00Z",
    });
    expect(html).not.toContain("w-28 rounded-full bg-chat-surface");
    // 无封面/破图不占整块封面高：紧凑条，不留大面积浅灰空白
    expect(html).not.toContain("aspect-[16/6]");
    expect(html).toContain("h-11");
    expect(html).toContain("truncate whitespace-nowrap");
    expect(html).toContain("完整过程与结论");
    // 日期只在底部元信息出现一次，封面副标题不再带日期
    expect(html.match(/2026-12-30/g)).toHaveLength(1);
  });

  it("摘要包含标题之外的信息时照常渲染", () => {
    const html = renderCard({
      title: "分析糖尿病患病率趋势",
      summary: "分析糖尿病患病率趋势，并绘制趋势图表。",
    });

    expect(html).toContain("并绘制趋势图表");
  });

  it("grid 卡自然高度不拉伸出空白", () => {
    const html = renderCard({ title: "精品标题", summary: "精品标题" });
    // 等高拉伸+flex-1+mt-auto 拉出大面积空白
    expect(html).not.toContain("group relative h-full");
    expect(html).not.toContain("flex h-full w-full flex-col");
    expect(html).not.toContain("flex-1 flex-col gap-3");
    expect(html).not.toContain("mt-auto");
    // 无封面灰条单行紧凑
    expect(html).toContain("h-11");
    expect(html).not.toContain("h-14");
  });
});
