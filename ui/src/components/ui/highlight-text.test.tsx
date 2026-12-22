import { describe, expect, it } from "vitest";
import { renderToStaticMarkup } from "react-dom/server";

import { HighlightText, highlightSegments } from "./highlight-text";

describe("highlightSegments", () => {
  it("大小写不敏感切分命中段", () => {
    expect(highlightSegments("Hello World hello", "hello")).toEqual([
      { text: "Hello", hit: true },
      { text: " World ", hit: false },
      { text: "hello", hit: true },
    ]);
  });

  it("多词逐个高亮，空 query 原样", () => {
    expect(highlightSegments("技能包 MCP 连接器", "技能 mcp")).toEqual([
      { text: "技能", hit: true },
      { text: "包 ", hit: false },
      { text: "MCP", hit: true },
      { text: " 连接器", hit: false },
    ]);
    expect(highlightSegments("abc", "  ")).toEqual([
      { text: "abc", hit: false },
    ]);
  });

  it("HighlightText 命中段包 mark", () => {
    const html = renderToStaticMarkup(
      <HighlightText text="模型配置" query="模型" />
    );
    expect(html).toContain("<mark");
    expect(html).toContain("模型</mark>配置");
  });
});
