// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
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
    // 下载是按钮走 downloadFile 落盘，URL 不进 markup（master 旧断言已失效）。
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

describe("ResultImageCard 比例与失效（B组）", () => {
  it("按生成 size 保留 3:4 比例且 object-contain 不方形裁切", () => {
    const html = renderToStaticMarkup(
      <ResultImageCardView url="https://example.com/a.png" label="a.png" size="768x1024"
        onPreview={vi.fn()} loadFailed={false} onLoadFailed={vi.fn()} />
    );
    expect(html).toContain("aspect-ratio:768 / 1024");
    expect(html).toContain("object-contain");
    expect(html).not.toContain("object-cover");
    expect(html).not.toContain("aspect-square");
  });
  it("失效卡与正常卡同比例，不跳成方形", () => {
    const html = renderToStaticMarkup(
      <ResultImageCardView url="https://example.com/a.png" label="a.png" size="1536x864"
        onPreview={vi.fn()} loadFailed onLoadFailed={vi.fn()} />
    );
    expect(html).toContain("aspect-ratio:1536 / 864");
    expect(html).not.toContain("aspect-square");
  });
});

import { ResultImageCard } from "./ResultImageCard";
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe("ResultImageCard 失效兜底（B组）", () => {
  it("预览地址失效先试候选地址，全败才切失效占位", async () => {
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    await act(async () => {
      root.render(
        <ResultImageCard
          url="https://old.test/preview.png"
          fallbackUrls={["https://old.test/preview.png", "https://cdn.test/oss.png"]}
          label="a.png"
          size="768x1024"
          onPreview={vi.fn()}
        />
      );
    });
    expect(container.querySelector("img")?.getAttribute("src")).toBe("https://old.test/preview.png");
    await act(async () => {
      container.querySelector("img")!.dispatchEvent(new Event("error", { bubbles: true }));
    });
    expect(container.querySelector("img")?.getAttribute("src")).toBe("https://cdn.test/oss.png");
    expect(container.textContent).not.toContain("图片已失效");
    await act(async () => {
      container.querySelector("img")!.dispatchEvent(new Event("error", { bubbles: true }));
    });
    expect(container.textContent).toContain("图片已失效");
    await act(async () => root.unmount());
    container.remove();
  });
});

import { IMAGE_GENERATION, imageRevealStaggerMs } from "@/lib/motion";

describe("生图点阵揭示（§22.6）", () => {
  it("历史图不走揭示：无点阵层", () => {
    const html = renderCard(false);
    expect(html).not.toContain("image-dot-matrix");
  });

  it("新图揭示有 300ms 防闪：首帧不出点阵", () => {
    const html = renderToStaticMarkup(
      <ResultImageCardView
        url="https://example.com/new.png"
        label="new.png"
        onPreview={vi.fn()}
        loadFailed={false}
        onLoadFailed={vi.fn()}
        reveal
        revealIndex={1}
      />
    );
    expect(html).not.toContain("image-dot-matrix");
  });

  it("参数登记在 motion.ts：点距 20、半径上限间距 15%、防闪 300", () => {
    expect(IMAGE_GENERATION.dotSpacingPx).toBe(20);
    expect(IMAGE_GENERATION.dotMaxRadiusRatio).toBe(0.15);
    expect(IMAGE_GENERATION.antiFlashMs).toBe(300);
    expect(IMAGE_GENERATION.revealMs).toBeLessThanOrEqual(1400);
  });

  it("多图错峰间隔递增不等距", () => {
    const delays = [0, 1, 2, 3].map(imageRevealStaggerMs);
    expect(delays[0]).toBe(0);
    expect(delays[1] - delays[0]).toBeLessThan(delays[2] - delays[1]);
    expect(delays[2] - delays[1]).toBeLessThan(delays[3] - delays[2]);
  });
});
