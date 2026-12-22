import { createRef, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import type { GroupImperativeHandle } from "react-resizable-panels";

import ChatWorkspaceLayout from "./ChatWorkspaceLayout";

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
