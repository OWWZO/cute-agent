import { describe, expect, it } from "vitest";

import {
  buildDeepSearchPreviewModel,
  buildDeepSearchTimelineCardModel,
  buildDeepSearchChapterWorkspaceModel,
  buildDeepSearchExtendMarkdown,
  buildDeepSearchResultItems,
  deepSearchChapterIterationStats,
  deepSearchDomainStats,
  formatDeepSearchQueryText,
  resolveDeepSearchActionText,
  resolveDeepSearchStage,
  resolveDeepSearchTitle,
  shouldRenderDeepSearchPreview,
  shouldRenderDeepSearchTimelineCard,
  shouldRenderDeepSearchWorkspace,
} from "./deepSearch";
type DeepSearchPreviewTask = {
  messageType?: string;
  stage?: { messageType?: string };
  chapterTitle?: string;
  chapterContent?: string;
  chapterOrder?: number;
  chapterSummary?: string;
  chapterStreaming?: boolean;
  answer?: string;
  query?: string;
  isFinal?: boolean;
  searchResult?: {
    query?: string[];
    docs?: MESSAGE.Doc[];
  };
};
type DeepSearchPreviewSearchResult = NonNullable<
  DeepSearchPreviewTask["searchResult"]
>;

function createDoc(link: string, title: string, content: string): MESSAGE.Doc {
  return {
    link,
    doc_type: "web",
    title,
    content,
  };
}

function createPreviewTask(
  stage: "extend" | "search" | "chapter_summary" | "report",
  searchResult: DeepSearchPreviewSearchResult,
  extra?: Partial<DeepSearchPreviewTask>
): DeepSearchPreviewTask {
  return {
    messageType: "deep_search",
    stage: { messageType: stage },
    searchResult,
    ...extra,
  };
}

describe("deepSearch utils", () => {
  it("优先使用显式阶段，并在缺失时回退到事件子类型", () => {
    expect(resolveDeepSearchStage("extend", "search")).toBe("extend");
    expect(resolveDeepSearchStage(undefined, "report")).toBe("report");
    expect(resolveDeepSearchStage("chapter_summary")).toBe("chapter_summary");
    expect(resolveDeepSearchStage(undefined, "unknown")).toBe("search");
  });

  it("统一格式化查询分解文本和标题", () => {
    expect(formatDeepSearchQueryText([" 子问题A ", "", "子问题B "])).toBe(
      "子问题A / 子问题B"
    );
    expect(resolveDeepSearchTitle("extend", ["子问题A", "子问题B"])).toBe(
      "搜索中：子问题A / 子问题B"
    );
    expect(resolveDeepSearchTitle("chapter_summary", ["子问题A"])).toBe(
      "章节：子问题A"
    );
  });

  it("为 extend 阶段生成可直接展示的 Markdown 内容", () => {
    const markdown = buildDeepSearchExtendMarkdown(["问题A", "问题B"]);

    expect(markdown).toContain("已完成查询分解");
    expect(markdown).toContain("- 问题A");
    expect(markdown).toContain("- 问题B");
  });

  it("快照态的 extend 阶段仍保持正在搜索文案", () => {
    expect(resolveDeepSearchActionText("extend", true)).toBe("正在搜索");
    expect(resolveDeepSearchActionText("chapter_summary", true)).toBe("章节完成");
  });

  it("区分左侧预览阶段和右侧工作区阶段", () => {
    expect(shouldRenderDeepSearchPreview("extend")).toBe(true);
    expect(shouldRenderDeepSearchPreview("search")).toBe(true);
    expect(shouldRenderDeepSearchPreview("chapter_summary")).toBe(true);
    expect(shouldRenderDeepSearchPreview("report")).toBe(false);
    expect(shouldRenderDeepSearchWorkspace("extend")).toBe(false);
    expect(shouldRenderDeepSearchWorkspace("search")).toBe(true);
    expect(shouldRenderDeepSearchWorkspace("chapter_summary")).toBe(true);
    expect(shouldRenderDeepSearchWorkspace("report")).toBe(true);
  });

  it("为 extend 阶段构建左侧紧凑查询预览模型", () => {
    const model = buildDeepSearchPreviewModel(
      createPreviewTask("extend", {
        query: ["问题A"],
        docs: [],
      })
    );

    expect(model).toMatchObject({
      stage: "extend",
      query: "问题A",
      statusLabel: "正在搜索",
      loading: true,
      interactive: false,
      resultCount: 0,
    });
    expect(model?.description).toContain("查询分解");
  });

  it("为 search 阶段构建左侧完成态预览，并为右侧工作区去重来源", () => {
    const duplicateDoc = createDoc("https://example.com/a", "来源A", "内容A");
    const model = buildDeepSearchPreviewModel(
      createPreviewTask("search", {
        query: ["问题A"],
        docs: [
          duplicateDoc,
          duplicateDoc,
          createDoc("https://example.com/b", "来源B", "内容B"),
        ],
      }),
    );
    const resultItems = buildDeepSearchResultItems([
      duplicateDoc,
      duplicateDoc,
      createDoc("https://example.com/b", "来源B", "内容B"),
    ]);

    expect(model).toMatchObject({
      stage: "search",
      query: "问题A",
      statusLabel: "搜索完成",
      loading: false,
      interactive: true,
      resultCount: 2,
    });
    expect(model?.description).toContain("点击查看右侧详情");
    expect(resultItems).toHaveLength(2);
  });

  it("来源透传 faviconUrl 与 publishedDate，且忽略 unknown", () => {
    const doc: MESSAGE.Doc = {
      ...createDoc("https://example.com/a", "来源A", "内容A"),
      faviconUrl: "https://example.com/favicon.ico",
      publishedDate: "2026-12-18",
      author: "不应进入一级卡片",
    };
    const unknownDateDoc: MESSAGE.Doc = {
      ...createDoc("https://example.com/b", "来源B", "内容B"),
      publishedDate: "unknown",
    };
    const task = createPreviewTask("search", {
      query: ["问题A"],
      docs: [doc, unknownDateDoc],
    });
    const preview = buildDeepSearchPreviewModel(task);
    const workspace = buildDeepSearchChapterWorkspaceModel(task);
    expect(preview?.sources?.[0]).toMatchObject({
      name: "来源A",
      faviconUrl: "https://example.com/favicon.ico",
      publishedDate: "2026-12-18",
    });
    expect(preview?.sources?.[0]).not.toHaveProperty("author");
    expect(workspace?.sources[1].publishedDate).toBeUndefined();
  });

  it("章节完成后预览可点击，并生成章节工作区模型", () => {
    const doc = createDoc("https://example.com/a", "来源A", "内容A");
    const task = createPreviewTask(
      "chapter_summary",
      {
        query: ["问题A"],
        docs: [doc],
      },
      {
        chapterTitle: "问题A",
        chapterOrder: 1,
        chapterSummary: "这是章节总结",
      }
    );

    const preview = buildDeepSearchPreviewModel(task);
    const workspace = buildDeepSearchChapterWorkspaceModel(task);

    expect(preview).toMatchObject({
      stage: "chapter_summary",
      statusLabel: "章节完成",
      interactive: true,
      hasSummary: true,
    });
    expect(workspace).toMatchObject({
      title: "问题A",
      summary: "这是章节总结",
      order: 1,
      isStreaming: false,
    });
    expect(workspace?.sources).toHaveLength(1);
  });

  it("章节流式总结时预览展示正在生成状态", () => {
    const preview = buildDeepSearchPreviewModel(
      createPreviewTask(
        "chapter_summary",
        {
          query: ["问题A"],
          docs: [createDoc("https://example.com/a", "来源A", "内容A")],
        },
        {
          chapterTitle: "问题A",
          chapterSummary: "部分总结",
          chapterStreaming: true,
        }
      )
    );

    expect(preview).toMatchObject({
      statusLabel: "正在总结章节",
      summaryStreaming: true,
      loading: true,
    });
    expect(preview?.description).toContain("点击查看右侧详情");
  });

  it("章节工作区归一化迭代轨迹并保留未知停止原因", () => {
    const task = createPreviewTask(
      "chapter_summary",
      {
        query: ["问题A"],
        docs: [createDoc("https://example.com/a", "来源A", "内容A")],
      },
      {
        chapterTitle: "问题A",
        chapterSummary: "这是章节总结",
      }
    );
    const workspace = buildDeepSearchChapterWorkspaceModel({
      ...task,
      iterations: [
        {
          round: 2,
          review: { sufficient: false, gaps: ["缺少 2025 年数据"] },
          search: {
            queries: ["2025 数据"],
            addedSources: [
              { id: "R2-S1", title: "来源B", url: "https://example.com/b" },
            ],
            droppedSourceIds: ["R2-S2"],
          },
          edit: {
            applied: true,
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
        },
        { round: 1, review: { sufficient: true } },
      ],
      stopReason: "FUTURE_REASON",
      summaryVersion: 2,
    });

    expect(workspace?.iterations?.map((item) => item.round)).toEqual([1, 2]);
    expect(workspace?.iterations?.[1]).toMatchObject({
      sufficient: false,
      gaps: ["缺少 2025 年数据"],
      queries: ["2025 数据"],
      editApplied: true,
      summaryVersion: 2,
    });
    expect(workspace?.iterations?.[1].addedSources[0].url).toBe(
      "https://example.com/b"
    );
    expect(workspace?.stopReason).toBe("FUTURE_REASON");
  });

  it("report 阶段不会继续生成查询预览模型或报告工作区模型", () => {
    const model = buildDeepSearchPreviewModel(
      createPreviewTask("report", {
        query: ["问题A"],
        docs: [],
      })
    );
    expect(model).toBeUndefined();
  });

  it("extend 阶段进入终态后不再保持加载中", () => {
    const model = buildDeepSearchPreviewModel({
      ...createPreviewTask("extend", {
        query: ["问题A"],
        docs: [],
      }),
      status: "cancelled",
      isFinal: true,
    });

    expect(model).toMatchObject({
      stage: "extend",
      statusLabel: "已停止",
      loading: false,
    });
  });

  it("report 阶段复用同一时间线卡片，不切换组件树", () => {
    const task = {
      ...createPreviewTask("report", {
        query: ["问题A"],
        docs: [],
      }),
      isFinal: true,
    };

    expect(shouldRenderDeepSearchTimelineCard("report")).toBe(true);
    expect(buildDeepSearchTimelineCardModel(task)).toMatchObject({
      stage: "report",
      query: "问题A",
      statusLabel: "报告完成",
      loading: false,
      interactive: true,
    });
  });

  it("report 阶段只有顶层 query 时也能显示真实查询方向", () => {
    const task = {
      messageType: "deep_search",
      isFinal: true,
      stage: { messageType: "report" },
      query: "React 19 的主要新特性",
      answer: "报告正文",
    };

    expect(buildDeepSearchTimelineCardModel(task)).toMatchObject({
      stage: "report",
      query: "React 19 的主要新特性",
      statusLabel: "报告完成",
    });
  });

  it("report 阶段保留累计来源、章节和查询方向", () => {
    const task = {
      messageType: "deep_search",
      isFinal: true,
      stage: { messageType: "report" },
      query: "研究主题",
      answer: "最终报告",
      chapters: [
        {
          chapterId: "C1",
          title: "第一章",
          summary: "章节总结",
        },
      ],
      searchResult: {
        query: ["查询A", "查询B"],
        docs: [
          {
            ...createDoc("https://example.com/a", "来源A", "摘要A"),
            publishedDate: "2026-12-18",
          },
          createDoc("https://example.com/b", "来源B", "摘要B"),
        ] as unknown as MESSAGE.Doc[],
      },
    };

    const model = buildDeepSearchTimelineCardModel(task);

    expect(model).toMatchObject({
      stage: "report",
      statusLabel: "报告完成",
      summary: "最终报告",
      hasSummary: true,
    });
    expect(model?.queries).toEqual(["查询A", "查询B"]);
    expect(model?.chapters?.[0]).toMatchObject({
      title: "第一章",
      summary: "章节总结",
    });
    expect(model?.sources).toHaveLength(2);
    expect(model?.sources?.[0]).toMatchObject({
      name: "来源A",
      url: "https://example.com/a",
      publishedDate: "2026-12-18",
    });
  });
  it("域名统计按首次出现顺序并计数，非法 URL 跳过", () => {
    expect(
      deepSearchDomainStats([
        "https://www.reuters.com/a",
        "https://bloomberg.com/b",
        "https://reuters.com/c",
        "not a url ::",
        "",
      ])
    ).toEqual([
      { host: "reuters.com", count: 2 },
      { host: "bloomberg.com", count: 1 },
    ]);
  });

  it("章节迭代计数去重新增与筛除，无迭代时为 0 不编数", () => {
    expect(
      deepSearchChapterIterationStats({ title: "章" })
    ).toEqual({ rounds: 0, addedSources: 0, droppedSources: 0 });
    expect(
      deepSearchChapterIterationStats({
        title: "章",
        iterations: [
          {
            round: 1,
            gaps: [],
            queries: [],
            addedSources: [
              { id: "s1", title: "甲", url: "https://a.com/1" },
              { id: "s1", title: "甲", url: "https://a.com/1" },
            ],
            droppedSourceIds: ["x", "x"],
            ops: [],
          },
        ],
      })
    ).toEqual({ rounds: 1, addedSources: 1, droppedSources: 1 });
  });
});
