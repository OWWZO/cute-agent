import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

const previewState = vi.hoisted(() => ({
  content: "# 深度研究报告\n\n正文内容",
}));

vi.mock("ahooks", () => ({
  useRequest: () => ({
    data: previewState.content,
    loading: false,
    error: undefined,
  }),
}));

import MarkdownFileRenderer from "./MarkdownFileRenderer";

describe("MarkdownFileRenderer", () => {
  it("Markdown 预览复用聊天终答的 Markdown 排版入口", () => {
    const html = renderToStaticMarkup(
      <MarkdownFileRenderer
        fileUrl="https://example.com/report.md"
        fileName="研究报告.md"
        hideChrome
      />
    );

    expect(html).toContain("chat-dialogue");
    expect(html).toContain("markdown-body");
    expect(html).toContain('data-theme="light"');
    expect(html).toContain("chat-markdown");
    expect(html).toContain("conclusion-markdown");
    expect(html).toContain("cute-markdown");
    expect(html).toContain("<h1>深度研究报告</h1>");
    expect(html).toContain("正文内容");
  });

  it("按文档自身地址解析同目录图片引用", () => {
    previewState.content = "# 报告\n\n![净值曲线](equity_curve.png)";

    const html = renderToStaticMarkup(
      <MarkdownFileRenderer
        fileUrl="https://files.example/preview/s1/output/report.md"
        fileName="report.md"
        hideChrome
      />
    );

    expect(html).toContain(
      'src="https://files.example/preview/s1/output/equity_curve.png"'
    );

    previewState.content = "# 深度研究报告\n\n正文内容";
  });

  it("有工作区文件清单时优先按工作区相对路径解析嵌套文档图片", () => {
    previewState.content = "# 笔记\n\n![一只猫](assets/cat03.jpg)";

    const html = renderToStaticMarkup(
      <MarkdownFileRenderer
        fileUrl="https://files.example/preview/s1/notes/%E8%A7%82%E5%AF%9F%E7%AC%94%E8%AE%B0.md"
        fileName="观察笔记.md"
        artifactFiles={[
          {
            name: "cat03.jpg",
            url: "https://files.example/preview/s1/assets/cat03.jpg",
            type: "jpg",
            size: 1,
            relativePath: "assets/cat03.jpg",
          },
        ]}
        hideChrome
      />
    );

    expect(html).toContain(
      'src="https://files.example/preview/s1/assets/cat03.jpg"'
    );

    previewState.content = "# 深度研究报告\n\n正文内容";
  });

  it("文档预览保留正文里的裸文件路径", () => {
    previewState.content = "# 笔记\n\n图片在 assets/cat03.jpg 里";

    const html = renderToStaticMarkup(
      <MarkdownFileRenderer
        fileUrl="https://files.example/preview/s1/notes/%E8%A7%82%E5%AF%9F%E7%AC%94%E8%AE%B0.md"
        fileName="观察笔记.md"
        artifactFiles={[
          {
            name: "cat03.jpg",
            url: "https://files.example/preview/s1/assets/cat03.jpg",
            type: "jpg",
            size: 1,
            relativePath: "assets/cat03.jpg",
          },
        ]}
        hideChrome
      />
    );

    expect(html).toContain("图片在 assets/cat03.jpg 里");
    expect(html).not.toContain("<img");

    previewState.content = "# 深度研究报告\n\n正文内容";
  });
});
