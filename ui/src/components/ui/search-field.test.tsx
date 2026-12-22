import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { SearchField } from "./search-field";

describe("SearchField", () => {
  it("有值时渲染清除钮与结果计数播报", () => {
    const html = renderToStaticMarkup(
      <SearchField
        value="模型"
        onValueChange={() => {}}
        placeholder="搜索会话… ⌘K"
        aria-label="搜索会话"
        resultCount={3}
      />
    );
    expect(html).toContain('role="searchbox"');
    expect(html).toContain("搜索会话… ⌘K");
    expect(html).toContain('aria-label="清除搜索"');
    expect(html).toContain("3 条结果");
  });

  it("空值时不渲染清除钮", () => {
    const html = renderToStaticMarkup(
      <SearchField value="" onValueChange={() => {}} placeholder="搜索工具" />
    );
    expect(html).not.toContain('aria-label="清除搜索"');
  });
});
