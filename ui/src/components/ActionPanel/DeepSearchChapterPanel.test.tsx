import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import type { DeepSearchChapterWorkspaceModel } from "@/types/deepSearch";
import DeepSearchChapterPanel from "./DeepSearchChapterPanel";

function renderPanel(model: DeepSearchChapterWorkspaceModel) {
  return renderToStaticMarkup(<DeepSearchChapterPanel model={model} />);
}

describe("DeepSearchChapterPanel", () => {
  it("默认展开最新一轮，并渲染缺口、补搜与编辑片段", () => {
    const html = renderPanel({
      title: "第一章",
      summary: "章节总结",
      sources: [],
      order: 1,
      iterations: [
        {
          round: 1,
          sufficient: false,
          gaps: ["旧缺口"],
          queries: ["旧查询"],
          addedSources: [],
          droppedSourceIds: [],
          ops: [],
        },
        {
          round: 2,
          sufficient: false,
          gaps: ["缺少 2025 年数据"],
          queries: ["2025 年产量"],
          addedSources: [
            { id: "R2-S1", title: "统计公报", url: "https://example.com/a" },
          ],
          droppedSourceIds: ["R2-S2"],
          editApplied: true,
          baseVersion: 1,
          summaryVersion: 2,
          ops: [
            {
              action: "replace",
              reason: "补充数据",
              before: "旧句",
              after: "新句",
            },
          ],
        },
      ],
      stopReason: "MAX_ROUNDS",
    });

    expect(html).toContain("研究过程");
    expect(html).toContain("已迭代 2 轮");
    expect(html).toContain("缺少 2025 年数据");
    expect(html).toContain("2025 年产量");
    expect(html).toContain("统计公报");
    expect(html).toContain("补充数据");
    expect(html).toContain("达到轮次上限");
    // 历史轮次默认折叠，只保留摘要行。
    expect(html).toContain("第 1 轮");
    expect(html).not.toContain("旧缺口");
  });

  it("没有迭代时只渲染章节总结，无来源不渲染来源入口", () => {
    const html = renderPanel({
      title: "第一章",
      summary: "章节总结",
      sources: [],
      order: 1,
    });

    expect(html).not.toContain("研究过程");
    expect(html).toContain("章节总结");
    expect(html).not.toContain("deep-search-sources-button");
    // 来源不再以列表段堆在总结下面。
    expect(html).not.toContain("章节来源");
    expect(html).not.toContain("暂无本章来源");
    expect(html.indexOf("第一章")).toBeLessThan(html.indexOf("章节总结"));
  });

  it("有来源时右上角渲染来源入口，不在正文下方列来源", () => {
    const html = renderPanel({
      title: "第一章",
      summary: "章节总结",
      sources: [
        {
          name: "统计公报",
          pageContent: "摘要",
          url: "https://example.com/a",
        },
      ],
      order: 1,
    });

    expect(html).toContain("deep-search-sources-button");
    expect(html).toContain("来源 · 1");
    // 侧边栏关闭态不渲染条目，来源标题不出现在章节正文里。
    expect(html).not.toContain("统计公报");
    expect(html).not.toContain("章节来源");
  });

  it("未知停止原因原样显示，不崩溃", () => {
    const html = renderPanel({
      title: "第一章",
      summary: "章节总结",
      sources: [],
      iterations: [
        {
          round: 1,
          gaps: [],
          queries: [],
          addedSources: [],
          droppedSourceIds: [],
          ops: [],
        },
      ],
      stopReason: "FUTURE_REASON",
    });

    expect(html).toContain("FUTURE_REASON");
  });
});
