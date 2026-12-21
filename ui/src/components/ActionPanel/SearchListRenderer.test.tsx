import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import SearchListRenderer from "./SearchListRenderer";

describe("SearchListRenderer URL safety", () => {
  it.each([
    "javascript:alert(1)",
    "java\nscript:alert(1)",
    "data:text/html,<script>alert(1)</script>",
  ])("does not expose an unsafe result as a link: %s", (url) => {
    const html = renderToStaticMarkup(
      createElement(SearchListRenderer, {
        list: [{ name: "unsafe", pageContent: "content", url }],
      })
    );

    expect(html).not.toContain('role="link"');
    expect(html).not.toContain('tabindex="0"');
  });

  it("展示 favicon 回退与短日期，不展示 author 或 timeFilter", () => {
    const html = renderToStaticMarkup(
      createElement(SearchListRenderer, {
        list: [
          {
            name: "有图标来源",
            pageContent: "内容",
            url: "https://news.example.com/a",
            faviconUrl: "https://cdn.example.com/favicon.png",
            publishedDate: "2026-12-18",
          },
          {
            name: "无图标来源",
            pageContent: "内容",
            url: "https://fallback.example.com/b",
            publishedDate: "unknown",
          },
        ],
      })
    );
    expect(html).toContain('src="https://cdn.example.com/favicon.png"');
    expect(html).toContain("/api/agent/favicon?domain=fallback.example.com");
    expect(html).toContain('data-testid="search-source-date"');
    expect(html).toContain("2026-12-18");
    expect(html).not.toContain("unknown");
    expect(html).not.toContain("timeFilter");
  });
});
