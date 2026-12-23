import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import { ResultImageCardView } from "./ResultImageCard";

function renderCard(
  loadFailed: boolean,
  extra: { prompt?: string; onRegenerate?: () => void } = {}
) {
  return renderToStaticMarkup(
    <ResultImageCardView
      url="https://example.com/images/lost.png"
      label="lost.png"
      downloadUrl="https://example.com/images/lost.png?download=1"
      onPreview={vi.fn()}
      loadFailed={loadFailed}
      onLoadFailed={vi.fn()}
      {...extra}
    />
  );
}

describe("ResultImageCardView", () => {
  it("正常图渲染预览按钮与下载链接，不出失效占位", () => {
    const html = renderCard(false);

    expect(html).toContain('aria-label="预览 lost.png"');
    expect(html).toContain('aria-label="下载图片"');
    expect(html).toContain("https://example.com/images/lost.png?download=1");
    expect(html).not.toContain("图片已失效");
  });

  it("加载失败切占位：图标 + 文件名 + 图片已失效，无棋盘格", () => {
    const html = renderCard(true);

    expect(html).toContain("lost.png");
    expect(html).toContain("图片已失效");
    expect(html).toContain("<svg");
    expect(html).not.toContain("linear-gradient");
  });

  it("加载失败禁用预览与下载，不留死链接入口", () => {
    const html = renderCard(true);

    expect(html).not.toContain("<button");
    expect(html).not.toContain("<a ");
    expect(html).not.toContain("下载图片");
    expect(html).not.toContain("download=1");
  });

  it("正常图底部只留提示词摘要，hover 动作含放大与下载", () => {
    const html = renderCard(false, { prompt: "一只奶蛙在月亮上" });
    expect(html).toContain("一只奶蛙在月亮上");
    expect(html).toContain('aria-label="放大预览"');
    expect(html).toContain("cute-frosted-button");
  });

  it("过期卡有原提示词时给重新生成，无删除假动作", () => {
    const html = renderCard(true, { onRegenerate: vi.fn() });
    expect(html).toContain("重新生成");
    expect(html).not.toContain("删除");
    expect(html).not.toContain('aria-label="下载图片"');
  });
});
