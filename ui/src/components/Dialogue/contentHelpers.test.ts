import { describe, expect, it } from "vitest";

import {
  parseSummaryArtifactKeys,
  pickFeaturedDeliveryFiles,
  shouldShowWorkspaceFilesEntry,
  stripSummaryArtifactSection,
} from "./contentHelpers";

const file = (name: string, extra?: Partial<CHAT.TFile>): CHAT.TFile => {
  const path = extra?.relativePath || name;
  return {
    name,
    url: `https://example.com/preview/${path}`,
    type: name.split(".").pop() || "",
    size: 1,
    downloadUrl: `https://example.com/download/${path}`,
    ...extra,
  };
};

/** 终答正文 + 产物段：与线上 `assistantText.text` 同形。 */
function summary(text: string) {
  return { text, keys: parseSummaryArtifactKeys(text) };
}

describe("终答 $$$ 产物段", () => {
  it("剥掉协议段，只留用户可见正文", () => {
    const text = "已生成页面。$$$ notes-competitor-canvas.html";
    expect(stripSummaryArtifactSection(text)).toBe("已生成页面。");
    expect(parseSummaryArtifactKeys(text)).toEqual([
      "notes-competitor-canvas.html",
    ]);
  });

  it("只认最后一个合法的产物段，正文里的 `$$$` 只是文本", () => {
    const text = [
      "我上一条 `$$$` 里写的 `test-page/screens/*.png` 在当时已失效。",
      "",
      "**当前真实结构**：",
      "test-page/",
      "├── index.html          33 KB   交付物，单文件自包含",
      "",
      "$$$",
      "test-page/index.html",
      "test-page/README.md",
    ].join("\n");

    expect(stripSummaryArtifactSection(text)).toContain(
      "我上一条 `$$$` 里写的 `test-page/screens/*.png` 在当时已失效"
    );
    expect(parseSummaryArtifactKeys(text)).toEqual([
      "test-page/index.html",
      "test-page/README.md",
    ]);
  });

  it("只有散文提及、没有产物段时原样返回", () => {
    const text = [
      "我上一条 `$$$` 里写的 `test-page/screens/*.png` 在当时已失效，",
      "这是我未在交付前重新核对路径造成的，抱歉。",
    ].join("\n");
    expect(stripSummaryArtifactSection(text)).toBe(text);
    expect(parseSummaryArtifactKeys(text)).toEqual([]);
  });

  it("行内双美元数学公式不算产物段", () => {
    const text = "公式 $$x^2$$ 不代表文件清单";
    expect(stripSummaryArtifactSection(text)).toBe(text);
    expect(parseSummaryArtifactKeys(text)).toEqual([]);
  });

  it("结尾只剩分隔符时不制造文件", () => {
    expect(parseSummaryArtifactKeys("页面已生成。$$$\n$$$")).toEqual([]);
  });

  it("剥掉列表符号与结尾标点", () => {
    expect(parseSummaryArtifactKeys("请打开。$$$\n- simple-showcase.html。")).toEqual(
      ["simple-showcase.html"]
    );
  });
});

describe("交付文件筛选", () => {
  it("只挑 $$$ 点名的文件，类型不限", () => {
    const files = [
      file("index.html"),
      file("style.css", { relativePath: "css/style.css" }),
      file("report.json"),
    ];
    const keys = summary("请查看数据。$$$ report.json").keys;

    expect(pickFeaturedDeliveryFiles(keys, files)).toEqual([
      expect.objectContaining({ name: "report.json" }),
    ]);
    expect(shouldShowWorkspaceFilesEntry([], keys, files)).toBe(true);
  });

  it("优先按相对路径匹配，同名的多个文件不猜", () => {
    const html = file("index.html", { relativePath: "site/index.html" });
    const cssA = file("style.css", { relativePath: "site/css/style.css" });
    const cssB = file("style.css", { relativePath: "theme/style.css" });

    expect(
      pickFeaturedDeliveryFiles(
        summary("页面已生成。$$$ site/index.html、site/css/style.css").keys,
        [html, cssA, cssB]
      ).map((item) => item.relativePath)
    ).toEqual(["site/index.html", "site/css/style.css"]);

    expect(
      pickFeaturedDeliveryFiles(summary("样式如下。$$$ style.css").keys, [
        html,
        cssA,
        cssB,
      ])
    ).toEqual([]);
  });

  it("没有 $$$ 时不挑任何文件，也不生成交付入口", () => {
    const files = [file("report.json"), file("style.css")];
    const keys = summary("已完成。").keys;

    expect(pickFeaturedDeliveryFiles(keys, files)).toEqual([]);
    expect(shouldShowWorkspaceFilesEntry([], keys, files)).toBe(false);
  });

  it("唯一产物就是被点名文件时，不再多给一个入口", () => {
    const files = [file("notes-competitor-canvas.html")];
    const keys = summary("请查看页面。$$$ notes-competitor-canvas.html").keys;

    const featured = pickFeaturedDeliveryFiles(keys, files);
    expect(featured).toHaveLength(1);
    expect(shouldShowWorkspaceFilesEntry(featured, keys, files)).toBe(false);
  });

  it("点名文件不存在时不合成卡片", () => {
    const keys = summary("请打开附件。$$$ simple-showcase.html").keys;
    expect(pickFeaturedDeliveryFiles(keys, [])).toEqual([]);
  });

  it("结束分隔符不会被当成文件名", () => {
    const html = file("index.html", { relativePath: "test-page/index.html" });
    const keys = summary(
      "测试页已完成。$$$\ntest-page/index.html\n$$$"
    ).keys;

    expect(keys).toEqual(["test-page/index.html"]);
    expect(pickFeaturedDeliveryFiles(keys, [html]).map((item) => item.name)).toEqual(
      ["index.html"]
    );
  });
});

describe("带目录点名的同名隔离（accept-1230 回归）", () => {
  it("本次文件未进清单时不拿同名旧文件顶替", () => {
    const oldReport = file("report.md", {
      homePath: "workspace/e2e-flow/report.md",
      relativePath: "workspace/e2e-flow/report.md",
    });
    expect(
      pickFeaturedDeliveryFiles(
        ["workspace/accept-1230/report.md"],
        [oldReport]
      )
    ).toEqual([]);
  });

  it("清单刷新含本次文件后精确命中本次，不命中旧同名", () => {
    const oldReport = file("report.md", {
      homePath: "workspace/e2e-flow/report.md",
      relativePath: "workspace/e2e-flow/report.md",
    });
    const newReport = file("report.md", {
      homePath: "workspace/accept-1230/report.md",
      relativePath: "workspace/accept-1230/report.md",
    });
    expect(
      pickFeaturedDeliveryFiles(
        ["workspace/accept-1230/report.md"],
        [oldReport, newReport]
      ).map((item) => item.homePath)
    ).toEqual(["workspace/accept-1230/report.md"]);
  });
});
