import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Expandable } from "./expandable";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

describe("Expandable 共享展开容器（动效批3）", () => {
  it("初始 open 直接展开不播进场，初始 closed 不挂载内容", () => {
    const openHtml = renderToStaticMarkup(
      <Expandable open>
        <p>展开内容</p>
      </Expandable>
    );
    expect(openHtml).toContain("展开内容");
    expect(openHtml).toContain('data-state="open"');
    expect(openHtml).toContain("grid-template-rows:1fr");
    const closedHtml = renderToStaticMarkup(
      <Expandable open={false}>
        <p>展开内容</p>
      </Expandable>
    );
    expect(closedHtml).not.toContain("展开内容");
  });

  it("grid 0fr↔1fr + 延迟卸载 + reduced 收口，时长走 token", () => {
    const source = read("./expandable.tsx");
    expect(source).toContain('"1fr"');
    expect(source).toContain('"0fr"');
    expect(source).toContain("var(--duration-dropdown)");
    expect(source).toContain("var(--duration-base)");
    expect(source).toContain("var(--ease-spring)");
    expect(source).toContain("usePrefersReducedMotion()");
    expect(source).toContain("DURATION.reduced");
    expect(source).toContain("setMounted(false)");
    expect(source).toContain("inert");
  });

  it("cute-expand-enter 已被 Expandable 替换干净", () => {
    for (const rel of [
      "../ChatView/SessionQueueBar.tsx",
      "../ChatView/SessionTaskComposerBar.tsx",
      "../ActionView/WorkspaceFileTree.tsx",
      "../ChatView/index.tsx",
      "../ActionPanel/DeepSearchChapterPanel.tsx",
      "../../pages/Home/ConversationSidebar.tsx",
    ]) {
      const source = read(rel);
      expect(source).not.toContain("cute-expand-enter");
      expect(source).toContain("Expandable");
    }
    expect(read("../../global.css")).not.toContain(".cute-expand-enter");
  });
});
