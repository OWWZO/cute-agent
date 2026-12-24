import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "./collapsible";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

describe("Collapsible WAAPI 单路径（动效批次 B）", () => {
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

  it("CSS 高度 keyframes 已删，只留静态 closed 落定态（单路径）", () => {
    const motionCss = read("../../styles/motion-utilities.css");
    const toolRowsCss = read("../Dialogue/tools/tool-rows.css");
    // 双套高度动画根源已除：无 cuteCollapsible* keyframes、无 open 态动画规则
    expect(motionCss).not.toContain("cuteCollapsibleOpen");
    expect(motionCss).not.toContain("cuteCollapsibleClose");
    expect(motionCss).not.toContain(
      '.cute-collapsible-content[data-state="open"]'
    );
    // closed 只剩静态 0 高（forceMount 消费方收起落定），不播 CSS 动画
    expect(motionCss).toContain(
      '.cute-collapsible-content[data-state="closed"]'
    );
    const closedRule = motionCss.slice(
      motionCss.indexOf('.cute-collapsible-content[data-state="closed"]')
    );
    expect(closedRule.slice(0, closedRule.indexOf("}"))).toContain(
      "height: 0"
    );
    expect(closedRule.slice(0, closedRule.indexOf("}"))).not.toContain(
      "animation"
    );
    expect(toolRowsCss).not.toContain("timelineCollapseOpen");
    expect(toolRowsCss).not.toContain(".chat-process-collapse");
  });

  it("延迟卸载手动控制：closing forceMount + onfinish finishClose", () => {
    const source = read("./collapsible.tsx");
    // Root 渲染期同步 closing，Content 以 forceMount 留 DOM 播收起 WAAPI
    expect(source).toContain("setClosing(!open && !prefersReducedMotion())");
    expect(source).toContain("forceMount={forceMount || closing ? true : undefined}");
    expect(source).toContain("finishClose");
    // 不再靠 MutationObserver 监听 data-state 触发动画（React 状态驱动）
    expect(source).not.toContain("attributeFilter");
    // 切换先进场 cancel 清干净，至多一条高度动画
    expect(source).toContain("el.getAnimations?.()");
    expect(source).toContain("animation.cancel()");
  });

  it("离屏/折叠不测高不动画，展开态流式帧合并改目标不重开", () => {
    const source = read("./collapsible.tsx");
    // 离屏整块直接落终态
    expect(source).toContain("rect.top > viewportHeight");
    // 流式跟随：帧合并 + setKeyframes 改目标保留进度，不重开固定时长
    expect(source).toContain("createFrameCoalescer");
    expect(source).toContain("effect.setKeyframes");
    // 子内容异步挂载等首个非零高度再起动画
    expect(source).toContain("initialTarget <= 0");
    // ResizeObserver 只在展开动画进行中装（opening 分支内）
    expect(source).toContain("if (!opening || typeof ResizeObserver");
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
    expect(source).toContain("getBoundingClientRect()");
  });
});

describe("Collapsible 速度连续（动效批3）", () => {
  it("反向时长按剩余距离比例缩放，曲线共用 EASE_SPRING", async () => {
    const { proportionalExpandDurationMs, EASE_SPRING, EASE_SPRING_CSS } =
      await import("@/lib/motion");
    // 全程 200px、已走一半反向：只花一半时长
    expect(
      proportionalExpandDurationMs({
        baseMs: 220,
        fromHeight: 100,
        targetHeight: 0,
        fullHeight: 200,
      })
    ).toBe(110);
    expect(
      proportionalExpandDurationMs({
        baseMs: 220,
        fromHeight: 0,
        targetHeight: 200,
        fullHeight: 200,
      })
    ).toBe(220);
    // 贴近终点反向保留最短 40ms，不瞬切
    expect(
      proportionalExpandDurationMs({
        baseMs: 220,
        fromHeight: 198,
        targetHeight: 200,
        fullHeight: 200,
      })
    ).toBe(40);
    expect(
      proportionalExpandDurationMs({
        baseMs: 220,
        fromHeight: 100,
        targetHeight: 100,
        fullHeight: 200,
      })
    ).toBe(0);
    expect(EASE_SPRING).toEqual([0.32, 0.72, 0, 1]);
    expect(EASE_SPRING_CSS).toBe("cubic-bezier(0.32, 0.72, 0, 1)");
    const source = read("./collapsible.tsx");
    expect(source).toContain("EASE_SPRING_CSS");
    expect(source).toContain("proportionalExpandDurationMs");
    expect(source).not.toContain('easing: "cubic-bezier');
    // 流式目标校正：ResizeObserver 盯子元素，展开中帧合并改目标
    expect(source).toContain("ResizeObserver");
    expect(source).toContain("nextTarget - targetHeightRef.current");
  });
});
