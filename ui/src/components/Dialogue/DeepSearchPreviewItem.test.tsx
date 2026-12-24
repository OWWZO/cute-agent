import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import { DeepSearchPreviewItem } from "./DeepSearchPreviewItem";

function renderItem(view: DeepSearchTimelineCardModel) {
  return renderToStaticMarkup(
    <DeepSearchPreviewItem
      view={view}
      rowId="row-deep-search"
      running={Boolean(view.loading)}
      onOpen={vi.fn()}
      onOpenChapter={vi.fn()}
      animateEntrance={false}
    />
  );
}

describe("DeepSearchPreviewItem", () => {
  it("只保留工具卡，不内联搜索方向、来源或章节内容", () => {
    const html = renderItem({
      stage: "search",
      query: "OpenAI 动态",
      statusLabel: "正在检索",
      description: "正在并行检索多个搜索方向。",
      loading: true,
      interactive: true,
      resultCount: 2,
      queries: ["方向一", "方向二"],
      chapters: [],
      sources: [
        {
          name: "来源一",
          pageContent: "摘要",
          url: "https://example.com/a",
          kind: "result",
          interactive: true,
        },
      ],
    });

    expect(html).toContain('data-testid="deep-search-tool-card"');
    expect(html).toContain("OpenAI 动态");
    expect(html).toContain("正在检索");
    expect(html).not.toContain('data-testid="deep-search-timeline-queries"');
    expect(html).not.toContain('data-testid="deep-search-timeline-sources"');
    expect(html).not.toContain('data-testid="deep-search-timeline-summary"');
    expect(html).not.toContain("方向一");
    expect(html).not.toContain("来源一");
    // 过程可视化只露站点域名与真实计数，不内联来源标题/正文
    expect(html).toContain('data-testid="deep-search-stage-rail"');
    expect(html).toContain('data-testid="deep-search-domains"');
    expect(html).toContain("example.com");
    expect(html).toContain("并行检索");
  });

  it("章节收进一个分组列表，只显示标题和一行状态", () => {
    const html = renderItem({
      stage: "report",
      query: "OpenAI 动态",
      statusLabel: "报告完成",
      description: "点击查看生成的 Markdown 研究报告。",
      loading: false,
      interactive: true,
      resultCount: 1,
      queries: ["查询A"],
      chapters: [
        {
          chapterId: "C1",
          title: "第一章",
          summary: "章节总结正文",
        },
      ],
      summary: "最终报告正文",
      summaryStreaming: false,
      sources: [
        {
          name: "来源一",
          pageContent: "摘要",
          url: "https://example.com/a",
          kind: "result",
          interactive: true,
          publishedDate: "2026-12-18",
        },
      ],
    });

    expect(html).toContain('data-testid="deep-search-chapter-group"');
    expect(html).toContain('data-testid="deep-search-chapter-card"');
    expect(html).toContain("深度研究");
    expect(html).toContain("第一章");
    expect(html).toContain("已完成");
    expect(html).toContain("点击在右侧查看");
    expect(html).not.toContain("章节总结正文");
    expect(html).not.toContain("最终报告正文");
    expect(html).not.toContain('data-testid="deep-search-timeline-chapters"');
    expect(html).not.toContain('data-testid="deep-search-timeline-summary"');
    expect(html).not.toContain("来源一");
    expect(html).not.toContain("2026-12-18");
  });

  it("有迭代时显示轮次徽标与停止原因短标签", () => {
    const html = renderItem({
      stage: "report",
      query: "OpenAI 动态",
      statusLabel: "报告完成",
      description: "点击查看生成的 Markdown 研究报告。",
      loading: false,
      interactive: true,
      resultCount: 1,
      chapters: [
        {
          chapterId: "C1",
          title: "第一章",
          summary: "章节总结正文",
          stopReason: "MAX_ROUNDS",
          summaryVersion: 2,
          iterations: [
            {
              round: 1,
              sufficient: false,
              gaps: ["缺少数据"],
              queries: ["补搜"],
              addedSources: [
                { id: "s1", title: "来源甲", url: "https://a.example.com/1" },
                { id: "s2", title: "来源乙", url: "https://b.example.com/2" },
              ],
              droppedSourceIds: ["old-1"],
              ops: [],
            },
            {
              round: 2,
              sufficient: true,
              gaps: [],
              queries: [],
              addedSources: [],
              droppedSourceIds: [],
              ops: [],
            },
          ],
        },
      ],
    });

    expect(html).toContain("迭代 2 轮");
    expect(html).toContain("达到轮次上限");
    expect(html).toContain("迭代新增 2 条来源");
    expect(html).toContain("筛除 1 条");
    expect(html).toContain('role="progressbar"');
    expect(html).toContain('aria-valuenow="100"');
  });
});
