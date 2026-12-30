import { createRef, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import type { GroupImperativeHandle } from "react-resizable-panels";

import ChatWorkspaceLayout, {
  sheetDragDisplacement,
  sheetPresentedDisplacement,
  sheetDragVelocity,
  sheetReboundDurationMs,
} from "./ChatWorkspaceLayout";

function renderLayout(
  overrides: Partial<ComponentProps<typeof ChatWorkspaceLayout>> = {}
) {
  return renderToStaticMarkup(
    <ChatWorkspaceLayout
      chatColumn={<div data-chat-column="true">chat</div>}
      workspaceContent={<div data-workspace-content="true">workspace</div>}
      workspaceKeepAliveMounted={false}
      hasWorkspaceLayout={false}
      hasWorkspaceContent={false}
      readOnly={false}
      isFocusMode={false}
      isLeftCollapsed={false}
      workspaceRef={createRef<HTMLDivElement>()}
      groupRef={createRef<GroupImperativeHandle>()}
      onLayoutChange={vi.fn()}
      onLayoutChanged={vi.fn()}
      onCloseMobileWorkspace={vi.fn()}
      {...overrides}
    />
  );
}

describe("ChatWorkspaceLayout", () => {
  it("没有保活工作区时保持轻量单栏结构", () => {
    const html = renderLayout();

    expect(html).toContain("cute-single-chat-shell");
    expect(html).toContain('data-workspace-open="false"');
    expect(html).toContain('data-chat-column="true"');
    expect(html).not.toContain('data-panel="true"');
  });

  it("双栏时渲染对话区、工作区和拖拽分隔条", () => {
    const html = renderLayout({
      workspaceKeepAliveMounted: true,
      hasWorkspaceLayout: true,
      hasWorkspaceContent: true,
    });

    expect(html).toContain('data-workspace-open="true"');
    expect(html.match(/data-panel="true"/g)).toHaveLength(2);
    expect(html).toContain('aria-label="调整对话区和工作区宽度"');
    expect(html).toContain('aria-label="关闭工作区"');
    expect(html).toContain('data-workspace-content="true"');
    // 移动 sheet 的 grabber 与常驻 scrim（淡入淡出靠 data-open）
    expect(html).toContain('aria-label="拖拽关闭工作区"');
    expect(html).toContain('data-open="true"');
    expect(html).not.toContain("inert");
  });

  it("工作区收起时保活挂载但 inert，scrim 关闭态不拦截", () => {
    const html = renderLayout({
      workspaceKeepAliveMounted: true,
      hasWorkspaceLayout: false,
      hasWorkspaceContent: true,
    });

    expect(html).toContain('data-workspace-open="false"');
    expect(html).toContain('data-workspace-content="true"');
    expect(html).toContain("inert");
    expect(html).toContain('aria-hidden="true"');
    expect(html).toContain('data-open="false"');
  });
});

describe("移动 sheet 拖拽（动效批6）", () => {
  it("下拖 1:1 跟手，上拖橡皮筋渐近上限", () => {
    expect(sheetDragDisplacement(60)).toBe(60);
    expect(sheetDragDisplacement(0)).toBe(0);
    expect(sheetDragDisplacement(-48)).toBe(-24);
    expect(sheetDragDisplacement(-480)).toBeGreaterThan(-48);
    expect(sheetDragDisplacement(-480)).toBeLessThan(-40);
  });

  it("速度只看最近 100ms 窗口，早期慢拖不稀释末尾下甩", () => {
    const samples = [
      { y: 0, t: 0 },
      { y: 10, t: 900 },
      { y: 70, t: 1000 },
    ];
    expect(sheetDragVelocity(samples)).toBeCloseTo(0.6);
    expect(sheetDragVelocity([{ y: 0, t: 0 }])).toBe(0);
    expect(sheetDragVelocity([{ y: 0, t: 5 }, { y: 9, t: 5 }])).toBe(0);
  });

  it("回弹时长按距离缩放并封顶 panel 档", () => {
    expect(sheetReboundDurationMs(0)).toBe(140);
    expect(sheetReboundDurationMs(80)).toBe(216);
    expect(sheetReboundDurationMs(-80)).toBe(216);
    expect(sheetReboundDurationMs(400)).toBe(320);
  });
});

describe("移动 sheet 回弹中接管（动效计划 6.4）", () => {
  it("从当前呈现 transform 读位移：matrix/matrix3d 取 ty，无变换为 0", () => {
    expect(sheetPresentedDisplacement("none")).toBe(0);
    expect(sheetPresentedDisplacement("")).toBe(0);
    expect(sheetPresentedDisplacement("matrix(1, 0, 0, 1, 0, 42.5)")).toBe(42.5);
    expect(
      sheetPresentedDisplacement(
        "matrix3d(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, -18, 0, 1)"
      )
    ).toBe(-18);
    expect(sheetPresentedDisplacement("translateY(10px)")).toBe(0);
  });

  it("接管后以当前位移为基准续拖，不跳回 0", () => {
    const base = sheetPresentedDisplacement("matrix(1, 0, 0, 1, 0, 30)");
    expect(sheetDragDisplacement(base + 10)).toBe(40);
    // 往回推过原点后才进入上拖橡皮筋。
    expect(sheetDragDisplacement(base - 30)).toBe(0);
    expect(sheetDragDisplacement(base - 78)).toBe(-24);
  });
});
