import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { SnippetCodeView } from "./SnippetCodeView";

describe("SnippetCodeView", () => {
  it("write 片段按新增着色，并保留真实起始行号", () => {
    const html = renderToStaticMarkup(
      <SnippetCodeView
        content={"第一行\n第二行"}
        path="src/a.ts"
        startLine={1}
        tone="added"
      />
    );

    expect(html).toContain("is-added");
    expect(html).not.toContain("is-read");
    expect(html).toContain("第一行");
  });

  it("read 片段按读取范围着色，不出现增删语义", () => {
    const html = renderToStaticMarkup(
      <SnippetCodeView
        content={"line120\nline121"}
        path="src/a.ts"
        startLine={120}
        tone="read"
      />
    );

    expect(html).toContain("is-read");
    expect(html).not.toContain("is-added");
    expect(html).not.toContain("is-removed");
    expect(html).toContain(">120<");
    expect(html).toContain(">121<");
  });
});
