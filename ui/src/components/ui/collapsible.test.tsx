import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "./collapsible";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

describe("Collapsible 统一高度动画（④批去作用域洞 + 可打断）", () => {
  it("Content 自带 cute-collapsible-content 类，调用方 className 不被吞", () => {
    const html = renderToStaticMarkup(
      <Collapsible open>
        <CollapsibleTrigger>标题</CollapsibleTrigger>
        <CollapsibleContent className="extra-class">正文</CollapsibleContent>
      </Collapsible>
    );
    expect(html).toContain("cute-collapsible-content");
    expect(html).toContain("extra-class");
    expect(html).toContain('data-state="open"');
  });

  it("asChild 时类与 data-state 落到子元素（PlanContent 用法）", () => {
    const html = renderToStaticMarkup(
      <Collapsible open>
        <CollapsibleContent asChild>
          <section>计划正文</section>
        </CollapsibleContent>
      </Collapsible>
    );
    expect(html).toContain("cute-collapsible-content");
    expect(html).toContain("计划正文");
  });

  it("动画规则全局挂在原语类上，不再按 timeline 作用域维护", () => {
    const motionCss = read("../../styles/motion-utilities.css");
    const toolRowsCss = read("../Dialogue/tools/tool-rows.css");
    expect(motionCss).toContain('.cute-collapsible-content[data-state="open"]');
    expect(motionCss).toContain('.cute-collapsible-content[data-state="closed"]');
    expect(motionCss).toContain("@keyframes cuteCollapsibleOpen");
    expect(motionCss).toContain("@keyframes cuteCollapsibleClose");
    // 时长走镜像 token，不散写毫秒数
    expect(motionCss).toContain("var(--duration-dropdown)");
    expect(motionCss).toContain("var(--duration-base)");
    expect(toolRowsCss).not.toContain("timelineCollapseOpen");
    expect(toolRowsCss).not.toContain(".chat-process-collapse");
  });

  it("reduced-motion 关掉高度动画；WAAPI 接管尊重 reduced 且时长取 DURATION", () => {
    const motionCss = read("../../styles/motion-utilities.css");
    const reducedBlock = motionCss.slice(
      motionCss.indexOf("@media (prefers-reduced-motion: reduce)")
    );
    expect(reducedBlock).toContain(".cute-collapsible-content");
    const source = read("./collapsible.tsx");
    expect(source).toContain("prefersReducedMotion()");
    expect(source).toContain("DURATION.dropdown");
    expect(source).toContain("DURATION.base");
    expect(source).toContain("el.animate(");
    expect(source).toContain("getBoundingClientRect().height");
  });
});
