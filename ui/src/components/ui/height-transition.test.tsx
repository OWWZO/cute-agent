import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { HeightTransition } from "./height-transition";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

describe("HeightTransition dock 高度容器（动效批3）", () => {
  it("底边锚定渲染当前内容", () => {
    const html = renderToStaticMarkup(
      <HeightTransition contentKey="composer">
        <p>输入框</p>
      </HeightTransition>
    );
    expect(html).toContain("输入框");
    expect(html).toContain("justify-end");
    expect(html).toContain('data-content-key="composer"');
  });

  it("高度 WAAPI + 交叉淡入 + 旧快照 inert，reduced 不留快照", () => {
    const source = read("./height-transition.tsx");
    expect(source).toContain("proportionalExpandDurationMs");
    expect(source).toContain("EASE_SPRING_CSS");
    expect(source).toContain("keepExiting");
    expect(source).toContain("inert");
    expect(source).toContain("prefersReducedMotion()");
    expect(source).toContain("animateHeightChanges");
    expect(source).toContain("ResizeObserver");
  });

  it("队列/任务/计划条与 HITL 互换、附件区都接了高度容器", () => {
    expect(read("../ChatView/SessionQueueBar.tsx")).toContain(
      "HeightTransition"
    );
    expect(read("../ChatView/SessionTaskComposerBar.tsx")).toContain(
      "HeightTransition"
    );
    expect(read("../ChatView/PlanComposerBar.tsx")).toContain(
      "HeightTransition"
    );
    const chatView = read("../ChatView/index.tsx");
    expect(chatView).toContain("HeightTransition");
    // 审批时不留 composer 快照：旧 key 是 composer 时拒绝 keepExiting
    expect(chatView).toContain('previousKey !== "composer"');
    const generalInput = read("../GeneralInput/index.tsx");
    expect(generalInput).toContain("HeightTransition");
    expect(generalInput).toContain("animateHeightChanges");
  });
});
