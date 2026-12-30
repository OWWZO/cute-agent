import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";
import { ItemDetailContent } from "./index";
import { itemDetail } from "../fixtures";

describe("Hotspot ItemDetailContent", () => {
  it("渲染中文正文、事件归属、日报与导出入口", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ItemDetailContent item={itemDetail()} />
      </MemoryRouter>
    );
    expect(html).toContain("OpenAI 发布 GPT-5.2");
    expect(html).toContain("这是完整的中文正文");
    expect(html).toContain("导出 Markdown");
    expect(html).toContain("/api/hotspot/site/items/item-1/markdown");
    expect(html).toContain("/hotspot/story/story-1");
    expect(html).toContain("/hotspot/daily/2026-12-22");
    expect(html).toContain("OpenAI / ChatGPT");
  });

  it("仅摘要条目不会渲染正文并提示查看原文", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ItemDetailContent
          item={itemDetail({
            readingMode: "summary-only",
            body: null,
            markdownAvailable: false,
            summary: "只有一段摘要",
          })}
        />
      </MemoryRouter>
    );
    expect(html).toContain("只有一段摘要");
    expect(html).toContain("仅摘要");
    expect(html).not.toContain("导出 Markdown");
  });

  it("提供深度调研入口，带标题与原文链接回工作台", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ItemDetailContent item={itemDetail()} />
      </MemoryRouter>
    );
    expect(html).toContain("深度调研这条热点");
    expect(html).toContain("deepResearch=1");
    expect(html).toContain(encodeURIComponent("OpenAI 发布 GPT-5.2"));
    expect(html).toContain(encodeURIComponent("https://source.test/item-1"));
  });
});
