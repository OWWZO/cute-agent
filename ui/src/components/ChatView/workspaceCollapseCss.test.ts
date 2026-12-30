import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

const layoutCss = readFileSync(
  resolve(import.meta.dirname, "./workspace-composer.css"),
  "utf8"
);

describe("collapsed workspace layout", () => {
  it("收起时对话栏占满、工作区 flex 收到 0 且不 display:none（保过渡与保活）", () => {
    expect(layoutCss).toContain(
      '.cute-chat-workspace-layout[data-workspace-open="false"] > #chat'
    );
    expect(layoutCss).toContain(
      '.cute-chat-workspace-layout[data-workspace-open="false"] > #workspace'
    );
    expect(layoutCss).not.toMatch(
      /\[data-workspace-open="false"\] > #workspace \{\s*display: none/
    );
  });

  it("桌面开/关有 flex 与滑入滑出过渡，reduced 只淡入", () => {
    expect(layoutCss).toContain("flex-grow var(--duration-slow)");
    expect(layoutCss).toContain("translateX(24px)");
    expect(layoutCss).toContain("@starting-style");
    expect(layoutCss).toContain("prefers-reduced-motion: reduce");
  });

  it("移动 sheet 靠 visibility/transform 收起，scrim 与 grabber 有样式", () => {
    expect(layoutCss).toContain(
      '#workspace[data-workspace-collapsed="true"] .cute-workspace-panel'
    );
    expect(layoutCss).toContain("translateY(100%)");
    expect(layoutCss).toContain('.cute-workspace-scrim[data-open="false"]');
    expect(layoutCss).toContain(".cute-workspace-grabber");
    expect(layoutCss).toContain("--cute-sheet-drag-y");
  });

  it("移动 sheet/scrim 关闭统一 panelClose + ease-drawer（动效批6）", () => {
    const scrimClose = layoutCss.slice(
      layoutCss.indexOf('.cute-workspace-scrim[data-open="false"]')
    );
    expect(scrimClose).toContain(
      "opacity var(--duration-panel-close) var(--ease-drawer)"
    );
    const sheetClose = layoutCss.slice(
      layoutCss.indexOf('#workspace[data-workspace-collapsed="true"]')
    );
    expect(sheetClose).toContain(
      "transform var(--duration-panel-close) var(--ease-drawer)"
    );
  });
});

describe("composer pressed tool", () => {
  it("集群/计划选中态（aria-pressed）蓝底白字，不被透明底与 hover 灰底压掉", () => {
    const pressed = layoutCss.indexOf(
      '.cute-composer-tool[aria-pressed="true"]'
    );
    expect(pressed).toBeGreaterThan(-1);
    // 必须排在 hover 灰底规则之后，选中时 hover 也不回灰
    expect(pressed).toBeGreaterThan(
      layoutCss.indexOf(".cute-composer-tool:hover:not(:disabled)")
    );
    const block = layoutCss.slice(pressed, pressed + 400);
    expect(block).toContain("background: var(--apple-accent)");
    expect(block).toContain("color: var(--apple-on-accent)");
  });
});

describe("composer focus ring", () => {
  it("input-group ring override lives in the skin layer, not components", () => {
    const override = layoutCss.indexOf(
      '.cute-input-flat [data-slot="input-group"],'
    );
    expect(override).toBeGreaterThan(-1);
    const layerBefore = layoutCss.lastIndexOf("@layer", override);
    expect(layoutCss.slice(layerBefore, override)).toContain("@layer skin");
    expect(layoutCss).toContain("caret-color: var(--apple-accent)");
  });
});

describe("composer 动效去重（动效计划 4.3/4.4）", () => {
  it("textarea 无重复 CSS height 过渡，高度只由 JS 测量/WAAPI 驱动", () => {
    expect(layoutCss).not.toMatch(
      /textarea\.cute-composer-textarea \{\s*transition: height/
    );
  });

  it("发送/停止槽宽直达终值不逐帧过渡，按钮只动透明度与位移", () => {
    const slotStart = layoutCss.indexOf(".cute-composer-primary-slot {");
    expect(slotStart).toBeGreaterThan(-1);
    const slotBlock = layoutCss.slice(
      slotStart,
      layoutCss.indexOf("}", slotStart)
    );
    expect(slotBlock).not.toContain("transition: width");
    // 槽宽终值不变：桌面 32/80/116，手机 36/84/124。
    expect(layoutCss).toContain(
      '.cute-composer-primary-slot[data-mode="stop"] { width: 80px; }'
    );
    expect(layoutCss).toContain(
      '.cute-composer-primary-slot[data-mode="both"] { width: 116px; }'
    );
    expect(layoutCss).toContain(
      '.cute-composer-primary-slot[data-mode="stop"] { width: 84px; }'
    );
    expect(layoutCss).toContain(
      '.cute-composer-primary-slot[data-mode="both"] { width: 124px; }'
    );
  });
});
