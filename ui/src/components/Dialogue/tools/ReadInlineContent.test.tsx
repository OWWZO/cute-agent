import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { ReadInlineContent } from "./ReadInlineContent";

describe("ReadInlineContent", () => {
  it("渲染本次读取的正文，并按真实起始行标行号", () => {
    const html = renderToStaticMarkup(
      <ReadInlineContent
        content={"line120\nline121"}
        path="src/a.ts"
        startLine={120}
      />
    );

    expect(html).toContain("read-inline-content");
    expect(html).toContain("line120");
    expect(html).toContain("line121");
    // 读取范围用蓝色信息底，便于和新增/删除区分
    expect(html).toContain("is-read");
    // gutter 从真实起始行开始，而不是 1
    expect(html).toContain(">120<");
    expect(html).toContain(">121<");
  });

  it("每一行都按普通行渲染，不出现增删语义", () => {
    const html = renderToStaticMarkup(
      <ReadInlineContent content={"const a = 1;"} path="a.ts" startLine={1} />
    );

    expect(html).not.toContain("is-added");
    expect(html).not.toContain("is-removed");
    expect(html).not.toContain("新增");
    expect(html).not.toContain("删除");
  });

  it("传了 onExpand 才渲染展开按钮", () => {
    const withButton = renderToStaticMarkup(
      <ReadInlineContent content={"x"} path="a.ts" onExpand={() => undefined} />
    );
    const withoutButton = renderToStaticMarkup(
      <ReadInlineContent content={"x"} path="a.ts" />
    );

    expect(withButton).toContain("kimi-inline-diff-expand");
    expect(withButton).toContain('aria-label="在右侧展开这段内容"');
    expect(withoutButton).not.toContain("kimi-inline-diff-expand");
  });
});
