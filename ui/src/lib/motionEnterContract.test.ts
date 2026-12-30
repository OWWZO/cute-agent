import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

const globalCss = read("../global.css");

/** 抽出全部 @starting-style 块体（括号配平），供进场契约断言。 */
function startingStyleBlocks(css: string): string[] {
  const blocks: string[] = [];
  let from = 0;
  for (;;) {
    const start = css.indexOf("@starting-style", from);
    if (start === -1) return blocks;
    const open = css.indexOf("{", start);
    let depth = 0;
    let end = open;
    for (; end < css.length; end += 1) {
      if (css[end] === "{") depth += 1;
      else if (css[end] === "}") {
        depth -= 1;
        if (depth === 0) break;
      }
    }
    blocks.push(css.slice(open, end + 1));
    from = end + 1;
  }
}

describe("浮层进场契约（动效批1）", () => {
  it("starting-style 禁止 translate(-50%)：居中已由 TW4 独立 translate 属性承担，重复写会双倍位移", () => {
    const blocks = startingStyleBlocks(globalCss);
    expect(blocks.length).toBeGreaterThan(0);
    for (const block of blocks) {
      expect(block).not.toContain("translate(-50%");
    }
  });

  it("Dialog 进场只 scale(.97)，命令面板去位移只极短淡入（问题 9）", () => {
    expect(globalCss).toContain(
      ".apple-dialog-enter { opacity: 0; transform: scale(0.97); }"
    );
    // 高频召唤不位移不缩放：进场 fast 淡入、退出 layer-exit，
    // 保活关闭态 visibility 隐藏，列表不重建。
    expect(globalCss).not.toContain("translateY(-8px) scale(0.98)");
    expect(globalCss).toContain(
      "transition: opacity var(--duration-fast) var(--ease-out);"
    );
    expect(globalCss).toContain(
      ".cute-command-dialog.apple-dialog-enter[data-state=\"closed\"]"
    );
    expect(globalCss).toContain(".cute-command-overlay");
  });

  it("reduced 进场收口在无 layer 区，只 opacity 120ms，不被进场 transition 压掉", () => {
    const reducedAt = globalCss.indexOf(
      ".cute-agent-tree-dialog.apple-dialog-enter {\n    transition: opacity var(--duration-reduced) ease;"
    );
    expect(reducedAt).toBeGreaterThan(-1);
    // 收口块必须出现在 @layer base 之前（无 layer 区），且 starting 变体特异性对齐
    expect(reducedAt).toBeLessThan(globalCss.indexOf("@layer base {\n  /* Native"));
    expect(globalCss).toContain(
      '.cute-model-menu.apple-layer-enter[data-side="bottom"],'
    );
    expect(globalCss).toContain(".apple-layer-enter[data-side],");
    // @layer base 内不再留浮层 reduced 规则
    const baseLayer = globalCss.slice(
      globalCss.indexOf("@layer base {\n  /* Native")
    );
    expect(baseLayer).not.toContain(".apple-layer-enter, .apple-dialog-enter");
  });

  it("AgentTreeDialog width/height 过渡并入 dialog transition，reduced 瞬时到达", () => {
    const source = read("../pages/Home/AgentTreeDialog.tsx");
    expect(source).toContain("cute-agent-tree-dialog");
    expect(source).not.toContain("transition-[width,height]");
    expect(globalCss).toContain("width var(--duration-panel) var(--ease-spring),");
    expect(globalCss).toContain("height var(--duration-panel) var(--ease-spring);");
  });

  it("TW4 独立 translate 属性必须单列进 transition（抽屉/pill/侧栏行操作钮）", () => {
    const mrag = read("../pages/WorkspaceMRag/view.tsx");
    expect(mrag).toContain("transition-[translate,opacity]");
    expect(mrag).not.toContain("transition-[transform,opacity]");
    // 抽屉关闭走 panelClose 档，不借 dropdown
    expect(mrag).toContain("duration-[var(--duration-panel-close)]");

    const conversation = read("../components/ai-elements/conversation.tsx");
    expect(conversation).toContain(
      "transition-[opacity,translate,transform,visibility]"
    );

    const pillCss = read("../components/Dialogue/thinking-detail.css");
    expect(pillCss).toContain(
      "translate var(--duration-dropdown) var(--ease-spring),"
    );
    // visibility 同列 transition：隐藏延迟到淡出结束才翻转
    expect(pillCss).toContain("visibility var(--duration-dropdown) linear,");

    const sidebar = read("../pages/Home/ConversationSidebar.tsx");
    expect(sidebar).toContain("transition-[opacity,translate,transform,color]");
    expect(sidebar).toContain("transition-[opacity,translate,transform]");
    expect(sidebar).toContain("transition-[opacity,transform,translate]");
  });

  it("Select animate-none 只挂 open 态，退出 animate-out 不被杀", () => {
    const source = read("../components/ui/select.tsx");
    expect(source).toContain(
      "data-[state=open]:data-[align-trigger=true]:animate-none"
    );
    expect(source).not.toContain(" data-[align-trigger=true]:animate-none");
    expect(source).toContain("data-closed:animate-out");
  });

  it("skin 层给 transition-colors 按钮兜底按压过渡（transform press 100ms）", () => {
    const css = read("../styles/motion-utilities.css");
    expect(css).toContain('button[class~="transition-colors"]');
    expect(css).toContain("transform var(--duration-press) ease-out;");
    expect(css).toContain(
      "box-shadow var(--duration-feedback) var(--ease-out-quart),"
    );
    // 兜底必须在 @layer skin 内（排在 utilities 之后才压得过 transition-colors）
    expect(css.indexOf('button[class~="transition-colors"]')).toBeGreaterThan(
      css.indexOf("@layer skin {")
    );
  });

  it("模型菜单起始方向朝触发器（bottom -4px / top +4px），与浮层同向", () => {
    expect(globalCss).toContain(
      '.cute-model-menu.apple-layer-enter[data-side="bottom"] {\n    opacity: 0;\n    transform: scale(0.96) translateY(-4px);'
    );
    expect(globalCss).toContain(
      '.cute-model-menu.apple-layer-enter[data-side="top"] {\n    opacity: 0;\n    transform: scale(0.96) translateY(4px);'
    );
  });

  it("Toast transition 对齐 dropdown 220ms spring，swiping 不受影响", () => {
    expect(globalCss).toContain(
      '[data-sonner-toast]:not([data-swiping="true"])'
    );
    expect(globalCss).toContain(
      "transform var(--duration-dropdown) var(--ease-spring),\n    opacity var(--duration-dropdown) var(--ease-spring),\n    height var(--duration-dropdown) var(--ease-spring),"
    );
  });

  it("Dialog/AlertDialog 退出 zoom 与进场同档 .97，不再 .95", () => {
    for (const rel of [
      "../components/ui/dialog.tsx",
      "../components/ui/alert-dialog.tsx",
    ]) {
      const source = read(rel);
      expect(source, rel).toContain("data-closed:zoom-out-97");
      expect(source, rel).not.toContain("zoom-out-95");
    }
  });
});
