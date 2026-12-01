import { describe, expect, it } from "vitest";

import {
  collectChatArtifactFiles,
  collectSessionArtifactFiles,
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

  it("collects artifact files from chat tasks and conclusion", () => {
    const chat = {
      tasks: [
        [
          {
            messageType: "file",
            artifactRefs: [
              {
                fileName: "chart.png",
                previewUrl:
                  "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png",
                downloadUrl:
                  "http://127.0.0.1:1601/v1/file_tool/download/s1/chart.png",
              },
            ],
          },
        ],
      ],
      conclusion: {
        messageType: "result",
        fileInfo: [
          {
            fileName: "report.md",
            domainUrl:
              "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md",
            ossUrl: "http://127.0.0.1:1601/v1/file_tool/download/s1/report.md",
          },
        ],
      },
      generatedFiles: [
        sampleFile(
          "extra.html",
          "http://127.0.0.1:1601/v1/file_tool/preview/s1/extra.html"
        ),
      ],
      multiAgent: { tasks: [] },
    } as unknown as CHAT.ChatItem;

    const files = collectChatArtifactFiles(chat);
    const names = files.map((file) => file.name).sort();
    expect(names).toEqual(["chart.png", "extra.html", "report.md"]);
  });

  it("includes user-uploaded chat.files for markdown resolve", () => {
    const chat = {
      files: [
        sampleFile(
          "upload-photo.png",
          "http://127.0.0.1:1601/v1/file_tool/preview/s1/upload-photo.png"
        ),
      ],
      tasks: [],
      multiAgent: { tasks: [] },
    } as unknown as CHAT.ChatItem;

    const files = collectChatArtifactFiles(chat);
    expect(files.map((file) => file.name)).toEqual(["upload-photo.png"]);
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

  it("collects nested children files under agent timeline containers", () => {
    const chat = {
      tasks: [
        [
          {
            messageType: "task",
            task: "写报告",
            children: [
              {
                messageType: "file",
                fileInfo: [
                  {
                    fileName: "report.md",
                    domainUrl:
                      "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md",
                    ossUrl:
                      "http://127.0.0.1:1601/v1/file_tool/download/s1/report.md",
                  },
                ],
              },
            ],
          },
        ],
      ],
      multiAgent: { tasks: [] },
    } as unknown as CHAT.ChatItem;

    const files = collectChatArtifactFiles(chat);
    expect(files.map((file) => file.name)).toEqual(["report.md"]);
    expect(resolveMarkdownArtifactHref("report.md", files)).toBe(
      "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md"
    );
  });

  it("collects session-level artifacts across chat turns", () => {
    const chatList = [
      {
        tasks: [
          [
            {
              messageType: "file",
              fileInfo: [
                {
                  fileName: "report.md",
                  domainUrl:
                    "http://127.0.0.1:1601/v1/file_tool/preview/s1/report.md",
                  ossUrl:
                    "http://127.0.0.1:1601/v1/file_tool/download/s1/report.md",
                },
              ],
            },
          ],
        ],
        multiAgent: { tasks: [] },
      },
      {
        tasks: [
          [
            {
              messageType: "file",
              fileInfo: [
                {
                  fileName: "chart.png",
                  domainUrl:
                    "http://127.0.0.1:1601/v1/file_tool/preview/s1/chart.png",
                  ossUrl:
                    "http://127.0.0.1:1601/v1/file_tool/download/s1/chart.png",
                },
              ],
            },
          ],
        ],
        multiAgent: { tasks: [] },
      },
    ] as unknown as CHAT.ChatItem[];

    const files = collectSessionArtifactFiles(chatList);
    expect(files.map((file) => file.name).sort()).toEqual([
      "chart.png",
      "report.md",
    ]);
  });

  it("repeat collection reuses historical chat projections", () => {
    let historicalReads = 0;
    const historical = {
      get tasks() {
        historicalReads += 1;
        return [];
      },
      multiAgent: { tasks: [] },
      files: [],
    };
    const active = {
      tasks: [],
      multiAgent: { tasks: [] },
      files: [],
    };
    const cache = new WeakMap<object, CHAT.TFile[]>();
    const chatList = [historical, active] as unknown as CHAT.ChatItem[];

    const first = collectSessionArtifactFiles(chatList, cache);
    expect(historicalReads).toBe(1);

    const second = collectSessionArtifactFiles(chatList, cache);
    // 活动轮每帧重算，历史轮按引用复用；否则流式每帧重扫全部历史产物。
    expect(historicalReads).toBe(1);
    expect(second).toEqual(first);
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
