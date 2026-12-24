import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { ContentSwap } from "./content-swap";

const source = readFileSync(
  resolve(import.meta.dirname, "content-swap.tsx"),
  "utf8"
);

describe("ContentSwap（动效批5 共享 swap）", () => {
  it("渲染当前态内容并标注 stateKey", () => {
    const html = renderToStaticMarkup(
      <ContentSwap stateKey="content">
        <p>真实内容</p>
      </ContentSwap>
    );
    expect(html).toContain('data-slot="content-swap"');
    expect(html).toContain('data-swap-state="content"');
    expect(html).toContain("真实内容");
  });

  it("popLayout 交叉互换，feedback 160ms + translateY(4px)，reduced 只 opacity 120ms", () => {
    expect(source).toContain('mode="popLayout"');
    expect(source).toContain("initial={false}");
    expect(source).toContain("DURATION.feedback");
    expect(source).toContain("DURATION.reduced");
    expect(source).toContain("y: reduce ? 0 : 4");
  });

  it("列表增删 props：layout position + stagger 封顶走 staggerDelay", () => {
    expect(source).toContain("useListItemMotion");
    expect(source).toContain('"position"');
    expect(source).toContain("staggerDelay(index)");
  });
});
