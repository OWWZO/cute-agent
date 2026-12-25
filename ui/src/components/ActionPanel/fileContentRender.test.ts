import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import type { ToolDisplay } from "@/conversation/protocol/rows";
import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import { toPanelItemModel } from "./panelItemModel";
import { resolveMarkdownContent } from "./panelContent";
import { resolvePanelView } from "./panelResolver";
import { useMsgTypes, type PanelMessageTypes } from "./useMsgTypes";

function workspaceItem(
  display: ToolDisplay,
  overrides: Partial<WorkspaceItem> = {}
): WorkspaceItem {
  const outputText = display.kind === "text" ? display.text ?? "" : "";
  return {
    key: "row-tool",
    toolCallId: "call-1",
    toolName: "workspace_read",
    status: "ok",
    inputText: "",
    outputText,
    output: outputText ? outputText.split("\n") : [],
    display,
    errorMessage: "",
    truncated: false,
    kind: "generic",
    files:
      display.kind === "artifacts"
        ? (display.files ?? []).map((file) => ({
            name: file.name ?? "",
            path: file.path,
            mime: file.mime,
            size: file.size,
          }))
        : [],
    ...overrides,
  };
}

function fileItem(name: string, path = `out/${name}`): WorkspaceItem {
  return workspaceItem({
    kind: "artifacts",
    summary: name,
    files: [{ name, path }],
  });
}

function primaryFileFor(name: string, url = `https://example.com/${name}`) {
  return {
    name,
    url,
    type: "file",
    size: 1024,
    downloadUrl: `https://example.com/dl/${name}`,
  };
}

/** 在真实 hook 环境里取一次 msgTypes，避免手写派生规则。 */
function msgTypesOf(item: WorkspaceItem): PanelMessageTypes | undefined {
  let captured: PanelMessageTypes | undefined;
  const HookProbe = () => {
    captured = useMsgTypes(item);
    return null;
  };
  renderToStaticMarkup(createElement(HookProbe));
  return captured;
}

function panelViewOf(
  item: WorkspaceItem,
  primaryName?: string,
  chapterId?: string
) {
  const model = toPanelItemModel(item);
  return resolvePanelView({
    item,
    model,
    msgTypes: msgTypesOf(item),
    markDownContent: resolveMarkdownContent(model),
    primaryFile: primaryName ? primaryFileFor(primaryName) : undefined,
    chapterId,
  });
}

describe("ActionPanel file content rendering", () => {
  it("display.files 决定主文件，面板只认 canonical 事实", () => {
    const item = fileItem("风险日报.md");
    const panelView = panelViewOf(item, "风险日报.md");

    expect(panelView.type).toBe("file");
    if (panelView.type === "file") {
      expect(panelView.fileName).toBe("风险日报.md");
      expect(panelView.fileUrl).toBe("https://example.com/风险日报.md");
    }
  });

  it("没有主文件时正文走 canonical display.text", () => {
    const item = workspaceItem({
      kind: "text",
      summary: "读取完成",
      text: "file contents",
    });

    expect(panelViewOf(item)).toEqual({
      type: "markdown",
      content: "file contents",
      isStreaming: false,
    });
  });

  it("运行中的文本面板标记为流式", () => {
    const item = workspaceItem(
      { kind: "text", text: "## 流式报告\n\n正文" },
      { status: "running" }
    );

    expect(panelViewOf(item)).toEqual({
      type: "markdown",
      content: "## 流式报告\n\n正文",
      isStreaming: true,
    });
  });

  it("deep_search 的来源列表映射到 search 面板", () => {
    const item = workspaceItem({
      kind: "deep_search",
      query: "深度研究",
      stage: "search",
      queries: ["深度研究"],
      sources: [
        {
          title: "来源 A",
          link: "https://example.com/a",
          summary: "摘要 A",
        },
      ],
    });

    const msgTypes = msgTypesOf(item);
    expect(msgTypes?.searchList).toEqual([
      {
        name: "来源 A",
        pageContent: "摘要 A",
        url: "https://example.com/a",
      },
    ]);
    expect(panelViewOf(item).type).toBe("search");
  });

  it("deep_search 没有来源时回退到报告正文", () => {
    const item = workspaceItem({
      kind: "deep_search",
      stage: "report",
      answer: "最终章节合并总结",
      sources: [],
    });

    expect(panelViewOf(item)).toEqual({
      type: "markdown",
      content: "最终章节合并总结",
      isStreaming: false,
      sources: [],
      activity: {
        query: undefined,
        stage: "report",
        queries: undefined,
        chapters: [],
        reportState: "done",
        isStreaming: false,
      },
    });
  });

  it("deep_search 报告阶段有正文时优先流式展示正文，不被来源列表占位", () => {
    const item = workspaceItem(
      {
        kind: "deep_search",
        stage: "report",
        answer: "第一段报告",
        sources: [
          {
            title: "来源 A",
            link: "https://example.com/a",
            summary: "摘要 A",
          },
        ],
      },
      { status: "running" }
    );

    // 正文优先展示，引用随 sources 走右侧分栏来源页。
    expect(panelViewOf(item)).toEqual({
      type: "markdown",
      content: "第一段报告",
      isStreaming: true,
      sources: [
        {
          name: "来源 A",
          pageContent: "摘要 A",
          url: "https://example.com/a",
        },
      ],
      activity: {
        query: undefined,
        stage: "report",
        queries: undefined,
        chapters: [],
        reportState: "generating",
        isStreaming: true,
      },
    });
  });

  it("deep_search 报告尾部参考文献段剥离，引用进 sources", () => {
    const item = workspaceItem({
      kind: "deep_search",
      stage: "report",
      answer:
        "报告正文[1]。\n\n## 参考文献\n\n1. [来源 A](https://example.com/a)",
      sources: [
        {
          title: "来源 A",
          link: "https://example.com/a",
          summary: "摘要 A",
        },
      ],
    });

    expect(panelViewOf(item)).toEqual({
      type: "markdown",
      content: "报告正文[1]。",
      isStreaming: false,
      sources: [
        {
          name: "来源 A",
          pageContent: "摘要 A",
          url: "https://example.com/a",
        },
      ],
      activity: {
        query: undefined,
        stage: "report",
        queries: undefined,
        chapters: [],
        reportState: "done",
        isStreaming: false,
      },
    });
  });

  it("deep_search 尚无来源和总结时展示进度面板，而不是暂无内容", () => {
    const item = workspaceItem({
      kind: "deep_search",
      stage: "extend",
      query: "深度研究",
      queries: ["检索方向一", "检索方向二"],
    });

    expect(panelViewOf(item)).toEqual({
      type: "deep-search-progress",
      stage: "extend",
      query: "深度研究",
      queries: ["检索方向一", "检索方向二"],
    });
  });

  it("deep_search 报告开始但正文未到时展示生成报告进度", () => {
    const item = workspaceItem({
      kind: "deep_search",
      stage: "report",
      query: "深度研究",
      queries: ["检索方向一"],
      sources: [
        {
          title: "来源 A",
          link: "https://example.com/a",
          summary: "摘要 A",
        },
      ],
    });

    expect(panelViewOf(item)).toEqual({
      type: "deep-search-progress",
      stage: "report",
      query: "深度研究",
      queries: ["检索方向一"],
    });
  });

  it("deep_search 报告阶段缺正文但已有章节时展示章节面板，不永久转圈", () => {
    const item = workspaceItem(
      {
        kind: "deep_search",
        stage: "report",
        query: "深度研究",
        chapters: [
          { chapterId: "C1", title: "第一章", summary: "第一章总结" },
          { chapterId: "C2", title: "第二章", summary: "第二章总结" },
        ],
      },
      { status: "ok" }
    );

    expect(panelViewOf(item)).toMatchObject({
      type: "deep-search-chapter",
      model: {
        chapterId: "C2",
        title: "第二章",
        summary: "第二章总结",
      },
    });
  });

  it("deep_search 章节 tab 按 chapterId 展示指定章节", () => {
    const item = workspaceItem({
      kind: "deep_search",
      stage: "report",
      query: "深度研究",
      answer: "最终报告",
      chapters: [
        {
          chapterId: "C1",
          title: "第一章",
          summary: "第一章总结",
        },
        {
          chapterId: "C2",
          title: "第二章",
          summary: "第二章总结",
        },
      ],
      sources: [
        {
          title: "来源 A",
          link: "https://example.com/a",
          summary: "摘要 A",
        },
      ],
    });

    const view = panelViewOf(item, undefined, "C2");
    expect(view.type).toBe("deep-search-chapter");
    if (view.type === "deep-search-chapter") {
      expect(view.model.title).toBe("第二章");
      expect(view.model.summary).toBe("第二章总结");
      expect(view.model.sources).toHaveLength(1);
      expect(view.model.order).toBe(2);
      // 章节页活动时间线只含本章，不带全局规划与报告节点。
      expect(view.model.activity?.chapters).toHaveLength(1);
      expect(view.model.activity?.chapters?.[0].title).toBe("第二章");
      expect(view.model.activity?.query).toBeUndefined();
      expect(view.model.activity?.reportState).toBeUndefined();
    }
  });

  it("deep_search 报告视图带活动时间线数据（规划与全部章节）", () => {
    const item = workspaceItem({
      kind: "deep_search",
      stage: "report",
      query: "深度研究",
      queries: ["方向一", "方向二"],
      answer: "最终报告",
      chapters: [
        { chapterId: "C1", title: "第一章", summary: "第一章总结" },
        { chapterId: "C2", title: "第二章", summary: "第二章总结" },
      ],
      sources: [],
    });

    const view = panelViewOf(item);
    expect(view.type).toBe("markdown");
    if (view.type === "markdown") {
      expect(view.activity?.query).toBe("深度研究");
      expect(view.activity?.queries).toEqual(["方向一", "方向二"]);
      expect(view.activity?.reportState).toBe("done");
      expect(view.activity?.chapters?.map((chapter) => chapter.title)).toEqual(
        ["第一章", "第二章"]
      );
      expect(view.activity?.chapters?.[0].hasSummary).toBe(true);
    }
  });

  it("空工具结果不落成结构化数据面板", () => {
    const item = workspaceItem({ kind: "text", summary: "", text: "" });

    expect(msgTypesOf(item)?.useJSON).toBe(false);
    expect(panelViewOf(item)).toEqual({ type: "empty" });
  });

  it("browser display 汇总成 Markdown 正文", () => {
    const item = workspaceItem({
      kind: "browser",
      url: "https://example.com",
      title: "示例站点",
      summary: "打开首页",
      steps: [{ goal: "点击登录", status: "done" }],
    });

    const panelView = panelViewOf(item);
    expect(panelView.type).toBe("markdown");
    if (panelView.type === "markdown") {
      expect(panelView.content).toContain("示例站点");
      expect(panelView.content).toContain("点击登录");
    }
  });

  it.each([
    ["报告.pdf", "pdf"],
    ["方案.docx", "docx"],
    ["旧稿.doc", "legacy-doc"],
    ["路演.pptx", "pptx"],
    ["图表.png", "image"],
  ])("%s 走 %s 渲染器", (name, expected) => {
    expect(panelViewOf(fileItem(name), name).type).toBe(expected);
  });

  it("扩展名与 MIME 共同决定媒体类型", () => {
    const item = workspaceItem({
      kind: "artifacts",
      files: [{ name: "演示", path: "out/演示", mime: "video/mp4" }],
    });

    const msgTypes = msgTypesOf(item);
    expect(msgTypes?.useMedia).toBe(true);
    expect(msgTypes?.mediaKind).toBe("video");
  });
});
