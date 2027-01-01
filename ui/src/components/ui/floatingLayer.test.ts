import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

import { selectionAnchorRect } from "@/components/ActionPanel/MarkdownSelectionMenu";
import {
  HOVER_CARD_CLOSE_DELAY_MS,
  HOVER_CARD_OPEN_DELAY_MS,
} from "./hover-card";
import {
  TOOLTIP_DELAY_MS,
  TOOLTIP_SIDE_OFFSET,
  TOOLTIP_SKIP_DELAY_MS,
} from "./tooltip";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

const globalCss = read("../../global.css");

function durationToken(name: string): number {
  const match = globalCss.match(new RegExp(`--${name}:\\s*(\\d+)ms`));
  if (!match) throw new Error(`missing --${name}`);
  return Number(match[1]);
}

describe("浮层进场方向与退出时长", () => {
  it("apple-layer-enter 按 data-side 四向起始位移（朝向触发器）", () => {
    expect(globalCss).toContain(
      '.apple-layer-enter[data-side="top"] { transform: scale(0.97) translateY(4px); }'
    );
    expect(globalCss).toContain(
      '.apple-layer-enter[data-side="left"] { transform: scale(0.97) translateX(4px); }'
    );
    expect(globalCss).toContain(
      '.apple-layer-enter[data-side="right"] { transform: scale(0.97) translateX(-4px); }'
    );
    // 默认 / bottom：从触发器一侧（上方）落下，不再恒定 translateY(4px) 往上飘
    expect(globalCss).toContain(
      ".apple-layer-enter { opacity: 0; transform: scale(0.97) translateY(-4px); }"
    );
  });

  it("退出 140–160ms 且短于进场", () => {
    const exit = durationToken("duration-layer-exit");
    expect(exit).toBeGreaterThanOrEqual(140);
    expect(exit).toBeLessThanOrEqual(160);
    expect(exit).toBeLessThan(durationToken("duration-dropdown"));
    expect(globalCss).toContain('.apple-layer-enter[data-state="closed"]');
  });

  it("侧栏菜单 pop 走无 layer 语义类 180ms，工具类覆盖不算数", () => {
    // [transition-duration:...] 在 @layer utilities，会被无 layer 的
    // .apple-layer-enter 220ms 压掉（复验实测）；语义类必须在 global.css
    // 且排除 closed（退出仍 150ms）、登记进 reduced-motion 收口名单。
    expect(globalCss).toMatch(
      /\.apple-layer-enter\.cute-sidebar-menu-pop:not\(\[data-state="closed"\]\) \{\s+transition-duration: var\(--duration-quick\);\s+transition-timing-function: var\(--ease-pop\);\s+\}/
    );
    expect(durationToken("duration-quick")).toBe(180);
    // 带逗号的名单形态只出现在 reduced-motion 收口名单里
    expect(globalCss).toContain(
      '.apple-layer-enter.cute-sidebar-menu-pop:not([data-state="closed"]),'
    );
    for (const file of [
      "../../pages/Home/ConversationSidebar.tsx",
      "../../pages/Home/ConversationSessionActionMenu.tsx",
    ]) {
      const source = read(file);
      expect(source, file).toContain("cute-sidebar-menu-pop");
      expect(source, file).not.toContain("[transition-duration:");
    }
  });

  it("原语不再带只设变量不播的 slide-in 方向类", () => {
    for (const file of [
      "./dropdown-menu.tsx",
      "./popover.tsx",
      "./hover-card.tsx",
      "./select.tsx",
      "./tooltip.tsx",
    ]) {
      const source = read(file);
      expect(source, file).not.toContain("slide-in-from");
      expect(source, file).toContain("apple-layer-enter");
      expect(source, file).toContain("data-closed:animate-out");
    }
  });
});

describe("tooltip 统一节拍", () => {
  it("delay 约 500ms、offset 8px、组内立即窗口 400ms", () => {
    expect(TOOLTIP_DELAY_MS).toBe(500);
    expect(TOOLTIP_SIDE_OFFSET).toBe(8);
    expect(TOOLTIP_SKIP_DELAY_MS).toBe(400);
    const tooltip = read("./tooltip.tsx");
    expect(tooltip).toContain("skipDelayDuration = TOOLTIP_SKIP_DELAY_MS");
    expect(tooltip).toContain("collisionPadding = 16");
  });

  it("HoverCard 卡片档 700/300、浮层原语默认偏移 8 / 碰撞边距 16", () => {
    expect(HOVER_CARD_OPEN_DELAY_MS).toBe(700);
    expect(HOVER_CARD_CLOSE_DELAY_MS).toBe(300);
    for (const file of ["./dropdown-menu.tsx", "./popover.tsx", "./hover-card.tsx"]) {
      const source = read(file);
      expect(source, file).toContain("sideOffset = 8");
      expect(source, file).toContain("collisionPadding = 16");
    }
    // prompt-input 不再把 HoverCard 延时覆写为 0
    const promptInput = read("../ai-elements/prompt-input/index.tsx");
    expect(promptInput).not.toContain("openDelay = 0");
    expect(promptInput).not.toContain("closeDelay = 0");
  });

  it("Dialog / AlertDialog 内容区限高并内部滚动", () => {
    for (const file of ["./dialog.tsx", "./alert-dialog.tsx"]) {
      const source = read(file);
      expect(source, file).toContain("max-h-[calc(100dvh-32px)]");
      expect(source, file).toContain("overflow-y-auto");
    }
  });

  it("tab 标题 tooltip 不再用 1500ms 特例", () => {
    const source = read("../ActionView/TabTitleTooltip.tsx");
    expect(source).not.toContain("1500");
    expect(source).toContain("TOOLTIP_DELAY_MS");
  });
});

describe("菜单圆角同心与材质", () => {
  it("思考/模型菜单内嵌项内角 ≤ 菜单面 14px，思考菜单不自带材质覆盖", () => {
    const thinking = read("../GeneralInput/ThinkingToggle.tsx");
    const model = read("../GeneralInput/ModelPicker.tsx");
    expect(thinking).not.toContain("rounded-xl");
    expect(model).not.toContain("rounded-xl");
    expect(thinking).toContain("rounded-sm");
    expect(model).toContain("rounded-sm");
    // 材质统一走 apple-material-menu，不再叠 bg-popover / rounded-2xl / shadow-lg
    expect(thinking).not.toContain("bg-popover");
    expect(thinking).not.toContain("rounded-2xl");
  });
});

describe("连续曲率整层覆盖", () => {
  it("superellipse 按语义层覆盖卡片/面板/按钮，胶囊显式 round，不全局 *", () => {
    const block = globalCss.slice(globalCss.indexOf("@supports (corner-shape:"));
    // 卡片/面板档（lg16/xl20/2xl24/3xl28）整层，含普通 rounded-xl div
    for (const sel of [".rounded-lg,", ".rounded-xl,", ".rounded-2xl,", ".rounded-3xl,"]) {
      expect(block, sel).toContain(sel);
    }
    // composer / workspace panel 的圆角来自 CSS 变量、无 rounded-* 类，显式点名
    expect(block).toContain(".cute-input-flat,");
    expect(block).toContain(".cute-workspace-panel,");
    // 按钮层整层（普通 button 不再 round），胶囊排除
    expect(block).toContain("button:not(.rounded-full),");
    expect(block).toContain('[data-slot="button"]:not(.rounded-full),');
    // 胶囊/圆形显式 round，且在 superellipse 之后（同特异性后者胜）
    expect(block).toContain("corner-shape: round;");
    expect(block.indexOf("corner-shape: round;")).toBeGreaterThan(
      block.indexOf("corner-shape: superellipse(1.25);")
    );
    // 不全局一刀切
    expect(block).not.toMatch(/:where\(\s*\*/);
  });
});

describe("自研浮层迁 Radix Popover", () => {
  it("SubAgents 面板走 Popover 碰撞/Portal，不再硬定位", () => {
    const source = read("../ChatView/SubAgentsPanel.tsx");
    expect(source).toContain("PopoverContent");
    // 碰撞边距收敛到 Popover 原语默认 16（§22.3/026），调用点不再散写
    expect(source).not.toContain("collisionPadding");
    expect(source).not.toContain("absolute right-0 top-full");
    // auto 展开不抢焦点，只有用户点开的 panel 才聚焦面板
    expect(source).toContain('variant === "panel"');
  });

  it("选区菜单虚拟锚点矩形锚在选区中心", () => {
    expect(
      selectionAnchorRect({ text: "x", top: 100, bottom: 120, center: 300 })
    ).toEqual({
      x: 300,
      y: 100,
      width: 0,
      height: 20,
      top: 100,
      bottom: 120,
      left: 300,
      right: 300,
    });
  });

  it("选区菜单不自动抢焦点、Esc/点外走 Radix 关闭", () => {
    const source = read("../ActionPanel/MarkdownSelectionMenu.tsx");
    expect(source).toContain("PopoverAnchor");
    expect(source).toContain("virtualRef");
    expect(source).toContain("onOpenAutoFocus={(event) => event.preventDefault()}");
    expect(source).not.toContain(".focus(");
    expect(source).toContain("onOpenChange");
  });
});
