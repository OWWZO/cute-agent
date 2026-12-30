import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import AttachmentList from "./index";

const htmlFile: CHAT.TFile = {
  name: "notes-competitor-canvas.html",
  url: "https://example.com/preview/notes-competitor-canvas.html",
  type: "html",
  size: 1,
  resourceKey: "call_xyz::notes-competitor-canvas.html",
};

describe("AttachmentList workspace entry", () => {
  it("renders featured html without extra workspace files", () => {
    const html = renderToStaticMarkup(
      <AttachmentList files={[htmlFile]} preview />
    );
    expect(html).toContain("notes-competitor-canvas.html");
    expect(html).toContain("打开");
    expect(html).toContain("rounded-xl");
    expect(html).toContain("shadow-sm");
    expect(html).not.toContain("全部文件");
  });

  it("renders the all-files card under the featured file", () => {
    const html = renderToStaticMarkup(
      <AttachmentList
        files={[htmlFile]}
        preview
        showWorkspaceFilesEntry
        onOpenWorkspaceFiles={() => undefined}
      />
    );
    expect(html).toContain("notes-competitor-canvas.html");
    expect(html).toContain("全部文件");
    expect(html).toContain("查看或下载文件");
    expect(html).toContain("预览");
    expect(html).not.toContain("style.css");
  });

  it("图片缩略图优先预览地址而非下载地址，缺失图不渲染破图", () => {
    const imageFile: CHAT.TFile = {
      name: "chart.png",
      url: "https://files.test/download/chart.png",
      previewUrl: "/api/agent/workspace/s1/content?path=workspace%2Fchart.png",
      downloadUrl: "https://files.test/download/chart.png",
      type: "png",
      size: 1,
    };
    const html = renderToStaticMarkup(
      <AttachmentList files={[imageFile]} preview />
    );
    expect(html).toContain("content?path=workspace%2Fchart.png");
    expect(html).not.toContain("files.test/download");
    const missingHtml = renderToStaticMarkup(
      <AttachmentList files={[{ ...imageFile, missing: true }]} preview />
    );
    expect(missingHtml).not.toContain("<img");
  });

  it("keeps the remove control focusable instead of display:none", () => {
    const html = renderToStaticMarkup(
      <AttachmentList files={[htmlFile]} remove={() => undefined} />
    );

    expect(html).toContain('aria-label="移除附件"');
    expect(html).toContain("group-focus-within:opacity-100");
    expect(html).not.toMatch(/class="[^"]*\bhidden\b[^"]*"/);
  });
});

describe("交付卡副标题（P3）", () => {
  it("副标题给类型与所在目录，不重复文件名也不截断路径", () => {
    const report: CHAT.TFile = {
      name: "report.md",
      url: "https://files.test/report.md",
      previewUrl: "https://files.test/report.md",
      type: "md",
      size: 2048,
      homePath: "workspace/accept-1230/report.md",
      relativePath: "workspace/accept-1230/report.md",
      originFileName: "workspace/accept-1230/report.md",
    };
    const chart: CHAT.TFile = {
      name: "chart.png",
      url: "https://files.test/chart.png",
      previewUrl: "https://files.test/chart.png",
      type: "png",
      size: 4096,
      homePath: "workspace/your_files/chart.png",
      relativePath: "workspace/your_files/chart.png",
      originFileName: "workspace/your_files/chart.png",
    };
    const html = renderToStaticMarkup(
      <AttachmentList files={[report, chart]} preview />
    );
    expect(html).toContain("Document · MD · accept-1230");
    expect(html).toContain("Image · PNG · your_files");
    expect(html).not.toContain(">report<");
    expect(html).not.toContain("workspace/your_files/chart.png");
  });
});

describe("交付入场去叠加（5.2）", () => {
  it("整组只播一次入场，主卡与次卡不再各自上浮错峰", () => {
    const files = ["a.html", "b.md", "c.txt"].map((name) => ({
      ...htmlFile, name, resourceKey: name,
      url: `https://example.com/preview/${name}`,
    }));
    const html = renderToStaticMarkup(<AttachmentList files={files} preview />);
    expect(html.match(/cute-delivery-in/g)).toHaveLength(1);
    expect(html).not.toContain("animation-delay");
    expect(html).toContain("b.md");
    expect(html).toContain("c.txt");
  });
});
describe("交付卡尺寸统一（B组）", () => {
  it("主卡/次卡/全部文件同壳同高同缩略图尺寸，次卡不再小一号窄一截", () => {
    const files = ["a.png", "b.png", "c.png"].map((name) => ({
      name, url: `https://files.test/${name}`, previewUrl: `https://files.test/${name}`,
      type: "png", size: 1, resourceKey: name,
    }));
    const html = renderToStaticMarkup(
      <AttachmentList files={files} preview showWorkspaceFilesEntry onOpenWorkspaceFiles={() => undefined} />
    );
    expect(html.match(/min-h-\[68px\]/g)?.length).toBeGreaterThanOrEqual(4);
    expect(html).not.toContain("size-7");
    expect(html).not.toContain("max-w-[calc(33.33%-6px)]");
    expect(html).not.toContain("flex-[1_1_140px]");
  });
});
