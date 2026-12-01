import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import MarkdownRenderer from "./MarkdownRenderer";

const renderMarkdown = (content: string, baseUrl?: string) =>
  renderToStaticMarkup(
    <MarkdownRenderer
      markDownContent={content}
      baseUrl={
        baseUrl ||
        "https://files.example/preview/s1/notes/%E8%A7%82%E5%AF%9F%E7%AC%94%E8%AE%B0.md"
      }
    />
  );

describe("MarkdownRenderer — 图片语法的媒体分流", () => {
  it("图片仍然是 img", () => {
    const html = renderMarkdown("![猫](cat.png)");

    expect(html).toContain("<img");
    expect(html).toContain(
      'src="https://files.example/preview/s1/notes/cat.png"'
    );
    expect(html).not.toContain("markdown-file-card");
  });

  it("视频仍然是 video", () => {
    const html = renderMarkdown("![演示](demo.mp4)");

    expect(html).toContain("<video");
    expect(html).toContain(
      'src="https://files.example/preview/s1/notes/demo.mp4"'
    );
  });

  it("音频仍然是 audio", () => {
    const html = renderMarkdown("![旁白](voice.mp3)");

    expect(html).toContain("<audio");
    expect(html).toContain(
      'src="https://files.example/preview/s1/notes/voice.mp3"'
    );
  });

  it("指向 PDF 时降级为文件卡，而不是裂图", () => {
    const html = renderMarkdown("![报告](report.pdf)");

    expect(html).not.toContain("<img");
    expect(html).toContain("报告");
    expect(html).toContain(
      'href="https://files.example/preview/s1/notes/report.pdf"'
    );
  });

  it("指向 Office / 压缩包时同样降级为文件卡", () => {
    for (const name of ["report.docx", "sheet.xlsx", "bundle.zip"]) {
      const html = renderMarkdown(`![附件](${name})`);
      expect(html).not.toContain("<img");
      expect(html).toContain("附件");
    }
  });

  it("远程无扩展名图片仍按图片渲染", () => {
    const html = renderMarkdown("![远程](https://cdn.example.com/no-extension)");

    expect(html).toContain("<img");
    expect(html).toContain('src="https://cdn.example.com/no-extension"');
  });

  it("未知扩展名仍按图片渲染，不误降级成文件卡", () => {
    for (const name of ["photo.heic", "photo.jfif"]) {
      const html = renderMarkdown(`![图片](${name})`);
      expect(html).toContain("<img");
      expect(html).not.toContain("markdown-file-card");
    }
  });
});
