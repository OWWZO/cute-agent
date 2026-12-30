import { describe, expect, it } from "vitest";

import {
  IncrementalMarkdownArtifactRewriter,
  isAbsoluteOrSpecialMarkdownUrl,
  normalizeMarkdownArtifactRef,
  resolveMarkdownArtifactHref,
  resolveMarkdownMediaExtension,
  resolveMarkdownMediaKind,
  rewriteMarkdownArtifactRefs,
} from "./markdownArtifacts";

const sampleFile = (
  name: string,
  url: string,
  extra?: Partial<CHAT.TFile>
): CHAT.TFile => ({
  name,
  url,
  type: name.split(".").pop() || "",
  size: 1,
  downloadUrl: url.replace("/preview/", "/download/"),
  ...extra,
});

describe("markdownArtifacts", () => {
  it("detects media kind from extension", () => {
    expect(resolveMarkdownMediaKind("demo.mp4")).toBe("video");
    expect(resolveMarkdownMediaKind("./clip.webm?v=1")).toBe("video");
    expect(resolveMarkdownMediaKind("http://x/a.mp3")).toBe("audio");
    expect(resolveMarkdownMediaKind("tone.wav")).toBe("audio");
    expect(resolveMarkdownMediaKind("chart.png")).toBe("image");
    expect(resolveMarkdownMediaExtension("http://x/v1/file_tool/preview/s/a.MP4")).toBe(
      "mp4"
    );
  });

  it("与独立文件预览共用同一份扩展名判定", () => {
    expect(resolveMarkdownMediaKind("clip.ogv")).toBe("video");
    expect(resolveMarkdownMediaKind("tone.weba")).toBe("audio");
    // 裸 AAC 浏览器支持差：独立预览按二进制下载，Markdown 也不再当音频内嵌。
    expect(resolveMarkdownMediaKind("tone.aac")).toBe("other");
    expect(resolveMarkdownMediaKind("icon.ico")).toBe("image");
    expect(resolveMarkdownMediaKind("anim.apng")).toBe("image");
  });

  it("detects absolute and special urls", () => {
    expect(isAbsoluteOrSpecialMarkdownUrl("https://a.com/x.png")).toBe(true);
    expect(isAbsoluteOrSpecialMarkdownUrl("http://a.com/x.png")).toBe(true);
    expect(isAbsoluteOrSpecialMarkdownUrl("//cdn/x.png")).toBe(true);
    expect(isAbsoluteOrSpecialMarkdownUrl("#section")).toBe(true);
    expect(isAbsoluteOrSpecialMarkdownUrl("data:image/png;base64,aa")).toBe(
      true
    );
    expect(isAbsoluteOrSpecialMarkdownUrl("mailto:a@b.com")).toBe(true);
    expect(isAbsoluteOrSpecialMarkdownUrl("chart.png")).toBe(false);
    expect(isAbsoluteOrSpecialMarkdownUrl("./report.md")).toBe(false);
  });

  it("normalizes relative refs and keeps directories", () => {
    expect(normalizeMarkdownArtifactRef("./outputs/chart.png")).toBe(
      "outputs/chart.png"
    );
    expect(normalizeMarkdownArtifactRef("report.md?v=1#top")).toBe("report.md");
    expect(normalizeMarkdownArtifactRef("https://a.com/x.png")).toBe("");
  });

  it("resolves relative markdown href via artifact files", () => {
    const files = [
      sampleFile(
        "chart.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png"
      ),
      sampleFile(
        "report.md",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
      ),
    ];

    expect(resolveMarkdownArtifactHref("chart.png", files)).toBe(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png"
    );
    expect(resolveMarkdownArtifactHref("./report.md", files)).toBe(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
    );
    expect(
      resolveMarkdownArtifactHref("https://cdn.example/keep.png", files)
    ).toBe("https://cdn.example/keep.png");
    expect(resolveMarkdownArtifactHref("missing.png", files)).toBe(
      "missing.png"
    );
  });

  it("resolves colliding basenames by relative path", () => {
    const files = [
      sampleFile("style.css", "http://x/preview/a/style.css", {
        relativePath: "theme-a/style.css",
      }),
      sampleFile("style.css", "http://x/preview/b/style.css", {
        relativePath: "theme-b/style.css",
      }),
    ];
    expect(resolveMarkdownArtifactHref("theme-a/style.css", files)).toBe(
      "http://x/preview/a/style.css"
    );
    expect(resolveMarkdownArtifactHref("theme-b/style.css", files)).toBe(
      "http://x/preview/b/style.css"
    );
  });

  it("prefers workspace-relative path for nested markdown docs", () => {
    const files = [
      sampleFile("cat03.jpg", "http://x/preview/s1/assets/cat03.jpg", {
        relativePath: "assets/cat03.jpg",
      }),
    ];

    expect(
      rewriteMarkdownArtifactRefs(
        "![一只猫](assets/cat03.jpg)",
        files,
        "http://x/preview/s1/notes/%E8%A7%82%E5%AF%9F%E7%AC%94%E8%AE%B0.md"
      )
    ).toBe("![一只猫](http://x/preview/s1/assets/cat03.jpg)");
  });

  it("prefers the document-relative file when both candidates exist", () => {
    const files = [
      sampleFile("cat03.jpg", "http://x/preview/s1/assets/cat03.jpg", {
        relativePath: "assets/cat03.jpg",
      }),
      sampleFile(
        "cat03.jpg",
        "http://x/preview/s1/notes/assets/cat03.jpg",
        {
          relativePath: "notes/assets/cat03.jpg",
        }
      ),
    ];

    expect(
      rewriteMarkdownArtifactRefs(
        "![一只猫](assets/cat03.jpg)",
        files,
        "http://x/preview/s1/notes/%E8%A7%82%E5%AF%9F%E7%AC%94%E8%AE%B0.md"
      )
    ).toBe("![一只猫](http://x/preview/s1/notes/assets/cat03.jpg)");
  });

  it("falls back to document-relative url when the catalog misses", () => {
    const files = [
      sampleFile("other.png", "http://x/preview/s1/assets/other.png", {
        relativePath: "assets/other.png",
      }),
    ];

    expect(
      rewriteMarkdownArtifactRefs(
        "![一只猫](assets/missing.jpg)",
        files,
        "http://x/preview/s1/notes/%E8%A7%82%E5%AF%9F%E7%AC%94%E8%AE%B0.md"
      )
    ).toBe(
      "![一只猫](http://x/preview/s1/notes/assets/missing.jpg)"
    );
  });

  it("matches document-relative file when only download url is registered", () => {
    const files: CHAT.TFile[] = [
      {
        name: "cat03.jpg",
        url: "",
        downloadUrl: "http://x/download/s1/notes/assets/cat03.jpg",
        type: "jpg",
        size: 1,
        relativePath: "notes/assets/cat03.jpg",
      },
    ];

    expect(
      rewriteMarkdownArtifactRefs(
        "![一只猫](assets/cat03.jpg)",
        files,
        "http://x/preview/s1/notes/%E8%A7%82%E5%AF%9F%E7%AC%94%E8%AE%B0.md"
      )
    ).toBe("![一只猫](http://x/preview/s1/notes/assets/cat03.jpg)");
  });

  it("can keep bare prose paths for document previews", () => {
    const files = [
      sampleFile("cat03.jpg", "http://x/preview/s1/assets/cat03.jpg", {
        relativePath: "assets/cat03.jpg",
      }),
    ];
    const content = "图片在 assets/cat03.jpg 里";

    expect(
      rewriteMarkdownArtifactRefs(content, files, undefined, {
        rewriteBareRefs: false,
      })
    ).toBe(content);
    expect(rewriteMarkdownArtifactRefs(content, files)).toContain(
      "![](http://x/preview/s1/assets/cat03.jpg)"
    );
  });

  it("rewrites bare remote image urls for final answers", () => {
    expect(
      rewriteMarkdownArtifactRefs(
        "示例图片：https://cdn.example.com/cats/cat.png?size=large"
      )
    ).toBe("示例图片：![](https://cdn.example.com/cats/cat.png?size=large)");
  });

  it("does not rewrite image urls already inside markdown or code", () => {
    const markdown = "![猫](https://cdn.example.com/cat.png)";
    expect(rewriteMarkdownArtifactRefs(markdown)).toBe(markdown);

    const code = "```\nhttps://cdn.example.com/cat.png\n```";
    expect(rewriteMarkdownArtifactRefs(code)).toBe(code);
  });

  it("keeps ordinary web links as links", () => {
    const content = "请看 https://example.com/article?id=1";
    expect(rewriteMarkdownArtifactRefs(content)).toBe(content);
  });

  it("prefers later non-missing file when names collide", () => {
    const files = [
      sampleFile("chart.png", "http://old/preview/chart.png"),
      sampleFile("chart.png", "http://new/preview/chart.png"),
      sampleFile("gone.png", "", {
        missing: true,
        url: "",
      }),
    ];

    expect(resolveMarkdownArtifactHref("chart.png", files)).toBe(
      "http://new/preview/chart.png"
    );
    expect(resolveMarkdownArtifactHref("gone.png", files)).toBe("gone.png");
  });

  it("会话产物清单直接作为解析输入（不再从任务树聚合）", () => {
    const files = [
      sampleFile(
        "chart.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png"
      ),
      sampleFile(
        "report.md",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
      ),
      sampleFile(
        "extra.html",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/extra.html"
      ),
    ];

    expect(files.map((file) => file.name).sort()).toEqual([
      "chart.png",
      "extra.html",
      "report.md",
    ]);
    expect(resolveMarkdownArtifactHref("report.md", files)).toBe(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
    );
  });

  it("用户上传的文件同样走同一份产物清单", () => {
    const files = [
      sampleFile(
        "upload-photo.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/upload-photo.png"
      ),
    ];

    expect(resolveMarkdownArtifactHref("upload-photo.png", files)).toBe(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/upload-photo.png"
    );
    expect(
      rewriteMarkdownArtifactRefs("见图 ![](upload-photo.png)", files)
    ).toContain(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/upload-photo.png"
    );
  });

  it("rewrites relative markdown links and images in source text", () => {
    const files = [
      sampleFile(
        "report.md",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
      ),
      sampleFile(
        "chart.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png"
      ),
    ];

    const rewritten = rewriteMarkdownArtifactRefs(
      "见 [报告](report.md)\n\n![图](./chart.png)\n\n外链 [x](https://a.com/x)\n\n```md\n[别动](report.md)\n```",
      files
    );

    expect(rewritten).toContain(
      "[报告](http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md)"
    );
    expect(rewritten).toContain(
      "![图](http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png)"
    );
    expect(rewritten).toContain("[x](https://a.com/x)");
    expect(rewritten).toContain("```md\n[别动](report.md)\n```");
  });

  it("resolves relative refs against the document url when no artifact matches", () => {
    const baseUrl =
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/output/report.md";

    const rewritten = rewriteMarkdownArtifactRefs(
      [
        "![同目录](equity_curve.png)",
        "",
        "![子目录](./charts/a.png)",
        "",
        "![上级目录](../shared/b.png)",
        "",
        "[外链](https://a.com/x)",
        "",
        "```md",
        "![代码块内别动](equity_curve.png)",
        "```",
      ].join("\n"),
      undefined,
      baseUrl
    );

    expect(rewritten).toContain(
      "![同目录](http://127.0.0.1:1601/v1/file_tool/preview/s1/output/equity_curve.png)"
    );
    expect(rewritten).toContain(
      "![子目录](http://127.0.0.1:1601/v1/file_tool/preview/s1/output/charts/a.png)"
    );
    expect(rewritten).toContain(
      "![上级目录](http://127.0.0.1:1601/v1/file_tool/preview/s1/shared/b.png)"
    );
    expect(rewritten).toContain("[外链](https://a.com/x)");
    expect(rewritten).toContain(
      "```md\n![代码块内别动](equity_curve.png)\n```"
    );
  });

  it("prefers artifact table hits over the document base url", () => {
    const files = [
      sampleFile(
        "equity_curve.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/generated/equity_curve.png"
      ),
    ];

    const rewritten = rewriteMarkdownArtifactRefs(
      "![图](equity_curve.png)",
      files,
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/output/report.md"
    );

    expect(rewritten).toContain(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/generated/equity_curve.png"
    );
  });

  it("turns bare workspace filenames into preview links", () => {
    const files = [
      sampleFile(
        "notes-competitor-canvas.html",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/notes-competitor-canvas.html"
      ),
      sampleFile(
        "style.css",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/site/css/style.css",
        { relativePath: "site/css/style.css" }
      ),
    ];

    const rewritten = rewriteMarkdownArtifactRefs(
      "成品是 notes-competitor-canvas.html，样式在 site/css/style.css。\n\n```txt\nnotes-competitor-canvas.html\n```",
      files
    );

    expect(rewritten).toContain(
      "[notes-competitor-canvas.html](http://127.0.0.1:1601/v1/file_tool/preview/s1/notes-competitor-canvas.html)"
    );
    expect(rewritten).toContain(
      "[site/css/style.css](http://127.0.0.1:1601/v1/file_tool/preview/s1/site/css/style.css)"
    );
    expect(rewritten).toContain("```txt\nnotes-competitor-canvas.html\n```");
  });

  it("does not rewrite relative paths inside raw HTML image tags", () => {
    const files = [
      sampleFile(
        "test-agent/index.html",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/test-agent/index.html",
        { relativePath: "test-agent/index.html" }
      ),
    ];

    const source = '<img src="test-agent/index.html" />';

    expect(rewriteMarkdownArtifactRefs(source, files)).toBe(source);
  });

  it("embeds bare images and videos instead of turning them into preview links", () => {
    const files = [
      sampleFile(
        "chart.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png"
      ),
      sampleFile(
        "clip.mp4",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/clip.mp4"
      ),
    ];

    const rewritten = rewriteMarkdownArtifactRefs(
      "见图 chart.png，视频 clip.mp4。",
      files
    );

    expect(rewritten).toContain(
      "![](http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png)"
    );
    expect(rewritten).toContain(
      "[clip.mp4](http://127.0.0.1:1601/v1/file_tool/preview/s1/clip.mp4)"
    );
    expect(rewritten).not.toContain("[chart.png](");
  });

  it("相对图片未命中清单时截取 Home 相对路径补预览前缀", () => {
    const files = [
      sampleFile(
        "old.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/old.png"
      ),
    ];

    // 王的设计：截取相对路径补预览前缀直接请求。
    expect(
      resolveMarkdownArtifactHref(
        "workspace/output/cat_on_moon.jpg",
        files,
        undefined,
        "session-1"
      )
    ).toContain(
      "/api/agent/workspace/session-1/content?path=workspace%2Foutput%2Fcat_on_moon.jpg"
    );
    expect(
      rewriteMarkdownArtifactRefs(
        "![猫](workspace/output/cat_on_moon.jpg)",
        files,
        undefined,
        { sessionId: "session-1" }
      )
    ).toContain("content?path=workspace%2Foutput%2Fcat_on_moon.jpg");

  });

  it("清单为空时存量 output/ 引用补 workspace 前缀拼预览，越界维持原样", () => {
    expect(
      resolveMarkdownArtifactHref("output/report.md", [], undefined, "session-1")
    ).toContain("content?path=workspace%2Foutput%2Freport.md");
    expect(
      resolveMarkdownArtifactHref("../secret.png", [], undefined, "session-1")
    ).toBe("../secret.png");
    expect(
      resolveMarkdownArtifactHref("output/cat.png", [], undefined, undefined)
    ).toBe("output/cat.png");
  });

  it("有文档 baseUrl 时不拼会话根路径，仍按文档目录解析", () => {
    const resolved = resolveMarkdownArtifactHref(
      "assets/a.png",
      [],
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/notes/report.md",
      "session-1"
    );
    expect(resolved).toBe(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/notes/assets/a.png"
    );
  });

  it("命中清单时优先清单 URL，不走兜底", () => {
    const files = [
      sampleFile(
        "cat.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/cat.png",
        { relativePath: "output/cat.png" }
      ),
    ];

    expect(
      resolveMarkdownArtifactHref("output/cat.png", files, undefined, "session-1")
    ).toBe("http://127.0.0.1:1601/v1/file_tool/preview/s1/cat.png");
  });

  it("会话级清单就是全部产物：多次重写不改变解析结果", () => {
    const files = [
      sampleFile(
        "report.md",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
      ),
      sampleFile(
        "chart.png",
        "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png"
      ),
    ];

    const first = rewriteMarkdownArtifactRefs(
      "见 [报告](report.md) 和 ![](chart.png)",
      files
    );
    const second = rewriteMarkdownArtifactRefs(
      "见 [报告](report.md) 和 ![](chart.png)",
      files
    );
    expect(second).toBe(first);
    expect(first).toContain(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
    );
    expect(first).toContain(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png"
    );
  });
});

/**
 * 性能回归护栏。
 *
 * `rewriteMarkdownArtifactRefs` 在 `MarkdownRenderer` 里**每次渲染都跑**，流式期间
 * 每帧一次。原实现有两个 O(文件数 × 内容量) 的陷阱：
 * 1. 每个裸文件引用单独建一个 `RegExp`、单独扫一遍全文；
 * 2. `resolveMarkdownArtifactHref` 每解析一个链接就重建整张 lookup 表。
 *
 * 修好前实测 32KB 内容 + 200 个文件要 **741ms**（单帧预算 16ms），修好后 3.8ms。
 *
 * 阈值取 60ms 而不是 4ms：CI 机器比开发机慢、且这个量级仍然远在单帧预算内，
 * 留足余量避免偶发红测。真正要守的是「别退化回 O(文件 × 内容)」—— 那会是
 * 数百毫秒，远超阈值。
 */
describe("rewriteMarkdownArtifactRefs 性能", () => {
  it("200 个文件 + 32KB 内容应远低于单帧预算", () => {
    const files = Array.from({ length: 200 }, (_, index) => ({
      name: `report-${index}.md`,
      url: `https://cdn.example.com/report-${index}.md`,
      relativePath: `out/report-${index}.md`,
      type: "md",
    })) as unknown as CHAT.TFile[];

    const lines: string[] = [];
    for (let index = 0; index < 600; index += 1) {
      lines.push(
        `第 ${index} 行，引用 out/report-${index % 10}.md 与 [链接](out/report-${(index + 1) % 10}.md)。`
      );
      if (index % 30 === 0) {
        lines.push("```ts\nconst x = 1;\n```");
      }
    }
    const content = lines.join("\n");

    // 预热：让 JIT 与正则缓存进入稳态，避免首调用噪声。
    rewriteMarkdownArtifactRefs(content, files);

    const startedAt = performance.now();
    rewriteMarkdownArtifactRefs(content, files);
    const elapsed = performance.now() - startedAt;

    expect(elapsed).toBeLessThan(60);
  });
});

describe("IncrementalMarkdownArtifactRewriter", () => {
  it("逐段追加时与全量改写一致，且只改写尾部", () => {
    const files = Array.from({ length: 20 }, (_, index) =>
      sampleFile(
        `report-${index}.md`,
        `https://cdn.example.com/report-${index}.md`,
        { relativePath: `out/report-${index}.md` }
      )
    );
    const doc = Array.from({ length: 40 }, (_, i) =>
      [
        `## 小节 ${i}`,
        "",
        `正文引用 out/report-${i % 20}.md 与 [报告](out/report-${(i + 1) % 20}.md)，外链 https://example.com/${i}，行内代码 \`x${i}\`。`.repeat(2),
        "",
        "```ts",
        `const v${i} = "out/report-0.md";`,
        "```",
        "",
      ].join("\n")
    ).join("\n");
    const rewriter = new IncrementalMarkdownArtifactRewriter();
    let content = "";
    for (const chunk of doc.match(/[\s\S]{1,900}/g) ?? []) {
      content += chunk;
      expect(
        rewriter.rewrite(content, files, undefined, { sessionId: "s1" })
      ).toBe(
        rewriteMarkdownArtifactRefs(content, files, undefined, {
          sessionId: "s1",
        })
      );
    }
    expect(content.length).toBeGreaterThan(6000);
    expect(rewriter.lastRewrittenChars).toBeLessThan(content.length / 2);
  });

  it("产物表变化时全量重算", () => {
    const rewriter = new IncrementalMarkdownArtifactRewriter();
    const content = "参见 out/report-0.md。\n\n".repeat(400);
    const filesA = [
      sampleFile("report-0.md", "https://cdn.example.com/a.md", {
        relativePath: "out/report-0.md",
      }),
    ];
    const filesB = [
      sampleFile("report-0.md", "https://cdn.example.com/b.md", {
        relativePath: "out/report-0.md",
      }),
    ];
    expect(rewriter.rewrite(content, filesA)).toContain("a.md");
    expect(rewriter.rewrite(content, filesB)).toContain("b.md");
    expect(rewriter.lastRewrittenChars).toBe(content.length);
  });

  it("正文裸写 Home 相对路径截取补前缀，图片嵌图文件变链接", () => {
    const rewritten = rewriteMarkdownArtifactRefs(
      "图在 workspace/your_files/cat.png，报告见 workspace/reports/a.md。",
      [],
      undefined,
      { sessionId: "session-1" }
    );
    expect(rewritten).toContain("![](");
    expect(rewritten).toContain(
      "content?path=workspace%2Fyour_files%2Fcat.png"
    );
    expect(rewritten).toContain(
      "[workspace/reports/a.md]("
    );
    expect(rewritten).toContain("content?path=workspace%2Freports%2Fa.md");
  });

  it("代码块与行内代码里的相对路径不截取，外链不动", () => {
    const code = "```\nworkspace/your_files/cat.png\n```";
    expect(
      rewriteMarkdownArtifactRefs(code, [], undefined, {
        sessionId: "session-1",
      })
    ).toBe(code);
    const inline = "`workspace/your_files/cat.png`";
    expect(
      rewriteMarkdownArtifactRefs(inline, [], undefined, {
        sessionId: "session-1",
      })
    ).toBe(inline);
    const external = "![外](https://example.com/workspace/cat.png)";
    expect(
      rewriteMarkdownArtifactRefs(external, [], undefined, {
        sessionId: "session-1",
      })
    ).toBe(external);
  });

  it("无会话不补前缀，有会话存量相对路径补 workspace 前缀", () => {
    expect(
      resolveMarkdownArtifactHref(
        "workspace/your_files/cat.png",
        [],
        undefined,
        undefined
      )
    ).toBe("workspace/your_files/cat.png");
    expect(
      resolveMarkdownArtifactHref(
        "output/cat.png",
        [],
        undefined,
        "session-1"
      )
    ).toContain("content?path=workspace%2Foutput%2Fcat.png");
  });
});

describe("同名不同目录隔离与路径展示规范化（accept-1230 回归）", () => {
  const oldChart = sampleFile(
    "chart.png",
    "/api/agent/workspace/s1/content?path=workspace%2Fe2e-flow%2Fchart.png&v=old1",
    {
      homePath: "workspace/e2e-flow/chart.png",
      relativePath: "workspace/e2e-flow/chart.png",
      version: "old1",
    }
  );

  it("带目录引用未命中清单时不按同名旧图顶替，走本次 homePath 预览", () => {
    const resolved = resolveMarkdownArtifactHref(
      "workspace/accept-1230/chart.png",
      [oldChart],
      undefined,
      "s1"
    );
    expect(resolved).toContain(
      "content?path=workspace%2Faccept-1230%2Fchart.png"
    );
    expect(resolved).not.toContain("e2e-flow");
  });

  it("清单含本次文件时按 homePath+version 精确命中，不串旧图", () => {
    const newChart = sampleFile(
      "chart.png",
      "/api/agent/workspace/s1/content?path=workspace%2Faccept-1230%2Fchart.png&v=new2",
      {
        homePath: "workspace/accept-1230/chart.png",
        relativePath: "workspace/accept-1230/chart.png",
        version: "new2",
      }
    );
    expect(
      resolveMarkdownArtifactHref(
        "workspace/accept-1230/chart.png",
        [oldChart, newChart],
        undefined,
        "s1"
      )
    ).toContain("accept-1230%2Fchart.png&v=new2");
    expect(
      rewriteMarkdownArtifactRefs(
        "![](workspace/accept-1230/chart.png)",
        [oldChart, newChart],
        undefined,
        { sessionId: "s1" }
      )
    ).not.toContain("e2e-flow");
  });

  it("沙箱绝对路径图片引用同样按 homePath 解析，不串旧图", () => {
    const resolved = resolveMarkdownArtifactHref(
      "/home/user/workspace/home/workspace/accept-1230/chart.png",
      [oldChart],
      undefined,
      "s1"
    );
    expect(resolved).toContain(
      "content?path=workspace%2Faccept-1230%2Fchart.png"
    );
    expect(resolved).not.toContain("e2e-flow");
  });

  it("回复里沙箱绝对路径展示为 Home 相对路径，不重复嵌套", () => {
    const rewritten = rewriteMarkdownArtifactRefs(
      "报告在 /home/user/workspace/home/workspace/accept-1230/report.md，图见 /home/user/workspace/home/workspace/accept-1230/chart.png。",
      [],
      undefined,
      { sessionId: "s1" }
    );
    expect(rewritten).not.toContain("/home/user");
    expect(rewritten).toContain("[workspace/accept-1230/report.md](");
    expect(rewritten).toContain(
      "content?path=workspace%2Faccept-1230%2Freport.md"
    );
    expect(rewritten).toContain("![](");
    expect(rewritten).toContain(
      "content?path=workspace%2Faccept-1230%2Fchart.png"
    );
    expect(rewritten.endsWith("。")).toBe(true);
  });

  it("行内代码里的沙箱绝对路径也只展示 Home 相对路径", () => {
    const rewritten = rewriteMarkdownArtifactRefs(
      "路径：`/home/user/workspace/home/workspace/accept-1230/report.md`",
      [],
      undefined,
      { sessionId: "s1" }
    );
    expect(rewritten).toBe("路径：`workspace/accept-1230/report.md`");
  });
});

describe("旧会话嵌图存量兼容", () => {
  const catalogChart = sampleFile(
    "chart.png",
    "/api/agent/workspace/s1/content?path=workspace%2Foutput%2Fchart.png&v=9",
    { homePath: "workspace/output/chart.png", relativePath: "workspace/output/chart.png" }
  );

  it("旧 file_tool 预览 URL 按路径解析到当前预览，不再请求死端口", () => {
    const resolved = resolveMarkdownArtifactHref(
      "http://127.0.0.1:1601/v1/file_tool/preview/s-old/workspace/accept/chart.png",
      [catalogChart],
      undefined,
      "s1"
    );
    expect(resolved).toContain("content?path=workspace%2Faccept%2Fchart.png");
    expect(resolved).not.toContain("1601");
  });

  it("旧 file_tool 下载 URL 命中清单时用清单新地址", () => {
    expect(
      resolveMarkdownArtifactHref(
        "http://127.0.0.1:1601/v1/file_tool/download/s-old/output/chart.png",
        [catalogChart],
        undefined,
        "s1"
      )
    ).toContain("workspace%2Foutput%2Fchart.png&v=9");
  });

  it("旧 file_tool 裸文件名映射到 Home workspace 下同名路径", () => {
    expect(
      resolveMarkdownArtifactHref(
        "http://127.0.0.1:1601/v1/file_tool/preview/s-old/chart.png",
        [],
        undefined,
        "s1"
      )
    ).toContain("content?path=workspace%2Fchart.png");
  });

  it("Windows Home 物理绝对路径嵌图按 homePath 解析", () => {
    const resolved = resolveMarkdownArtifactHref(
      "D:\\home-data\\owner\\home\\workspace\\accept\\chart.png",
      [],
      undefined,
      "s1"
    );
    expect(resolved).toContain("content?path=workspace%2Faccept%2Fchart.png");
  });

  it("正文裸写旧 file_tool 图片 URL 也嵌当前预览图", () => {
    const rewritten = rewriteMarkdownArtifactRefs(
      "图 http://127.0.0.1:1601/v1/file_tool/preview/s-old/workspace/accept/chart.png",
      [],
      undefined,
      { sessionId: "s1" }
    );
    expect(rewritten).toContain("![](");
    expect(rewritten).toContain("content?path=workspace%2Faccept%2Fchart.png");
    expect(rewritten).not.toContain("1601");
  });
});

describe("嵌图新票解析（P1 回归）", () => {
  it("只有 previewUrl 的清单文件也能解析嵌图，且优先 previewUrl", () => {
    const file: CHAT.TFile = {
      name: "chart.png",
      url: "",
      previewUrl: "https://files.test/signed/chart.png?ticket=new",
      downloadUrl: "https://files.test/download/chart.png?ticket=old",
      type: "png",
      size: 1,
      homePath: "workspace/output/chart.png",
      relativePath: "workspace/output/chart.png",
    };
    expect(
      resolveMarkdownArtifactHref("workspace/output/chart.png", [file], undefined, "s1")
    ).toBe("https://files.test/signed/chart.png?ticket=new");
    expect(
      rewriteMarkdownArtifactRefs("图 chart.png", [file], undefined, { sessionId: "s1" })
    ).toContain("![](https://files.test/signed/chart.png?ticket=new)");
  });

  it("旧无票 content URL 按 path 身份解析到清单新票，不直连 401 地址", () => {
    const file = sampleFile("chart.png", "https://files.test/signed/chart.png?ticket=new", {
      previewUrl: "https://files.test/signed/chart.png?ticket=new",
      homePath: "workspace/output/chart.png",
      relativePath: "workspace/output/chart.png",
    });
    expect(
      resolveMarkdownArtifactHref(
        "/api/agent/workspace/s-old/content?path=workspace%2Foutput%2Fchart.png&v=1",
        [file],
        undefined,
        "s1"
      )
    ).toBe("https://files.test/signed/chart.png?ticket=new");
  });

  it("相对引用缺 workspace 前缀时补前缀命中清单", () => {
    const file = sampleFile("chart.png", "https://files.test/signed/chart.png?ticket=new", {
      previewUrl: "https://files.test/signed/chart.png?ticket=new",
      homePath: "workspace/output/chart.png",
      relativePath: "workspace/output/chart.png",
    });
    expect(
      resolveMarkdownArtifactHref("output/chart.png", [file], undefined, "s1")
    ).toBe("https://files.test/signed/chart.png?ticket=new");
  });
});
