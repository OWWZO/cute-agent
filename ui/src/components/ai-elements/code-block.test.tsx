import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { CodeBlock } from "./code-block";

describe("CodeBlock", () => {
  it("renders the complete code on the first frame without a loading placeholder", () => {
    const code = '{\n  "name": "cute",\n  "count": 2\n}';
    const html = renderToStaticMarkup(
      createElement(CodeBlock, { code, language: "json", wrapLongLines: true })
    );

    expect(html).toContain('data-testid="code-block-body"');
    expect(html).toContain("&quot;name&quot;: &quot;cute&quot;");
    expect(html).toContain("&quot;count&quot;: 2");
    expect(html).toContain("whitespace-pre-wrap");
    expect(html).not.toContain("Loading");
  });

  it("keeps horizontal scrolling layout when wrapping is disabled", () => {
    const html = renderToStaticMarkup(
      createElement(CodeBlock, {
        code: "const a = 1;",
        language: "typescript",
        wrapLongLines: false,
      })
    );

    expect(html).toContain("whitespace-pre");
    expect(html).not.toContain("whitespace-pre-wrap");
  });
});
