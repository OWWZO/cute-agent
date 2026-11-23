import type { ComponentProps, ReactNode, RefObject } from "react";
import {
  Group,
  Panel,
  Separator,
  type GroupImperativeHandle,
} from "react-resizable-panels";

import { cn } from "@/lib/utils";
import {
  CHAT_PANEL_DEFAULT_SIZE,
  MAX_LEFT_WIDTH,
  MIN_LEFT_WIDTH,
  panelPercent,
} from "./useWorkspacePanels";

type ChatWorkspaceLayoutProps = {
  chatColumn: ReactNode;
  workspaceContent: ReactNode;
  workspaceKeepAliveMounted: boolean;
  hasWorkspaceLayout: boolean;
  hasWorkspaceContent: boolean;
  readOnly: boolean;
  isFocusMode: boolean;
  isLeftCollapsed: boolean;
  workspaceRef: RefObject<HTMLDivElement | null>;
  groupRef: RefObject<GroupImperativeHandle | null>;
  onLayoutChange: ComponentProps<typeof Group>["onLayoutChange"];
  onLayoutChanged: ComponentProps<typeof Group>["onLayoutChanged"];
  onCloseMobileWorkspace: () => void;
};

export default function ChatWorkspaceLayout({
  chatColumn,
  workspaceContent,
  workspaceKeepAliveMounted,
  hasWorkspaceLayout,
  hasWorkspaceContent,
  readOnly,
  isFocusMode,
  isLeftCollapsed,
  workspaceRef,
  groupRef,
  onLayoutChange,
  onLayoutChanged,
  onCloseMobileWorkspace,
}: ChatWorkspaceLayoutProps) {
  // 还没有任何需要保活的工作区时保留最初的轻量单栏结构。
  if (!workspaceKeepAliveMounted) {
    return (
      <div
        className="cute-chat-workspace-layout cute-single-chat-shell flex h-full w-full justify-center overflow-hidden bg-background px-4 pt-4 md:px-6"
        data-workspace-open="false"
        data-workspace-empty={hasWorkspaceContent ? "false" : "true"}
        data-chat-read-only={readOnly ? "true" : "false"}
      >
        {chatColumn}
      </div>
    );
  }

  return (
    <Group
      id="chat-workspace"
      orientation="horizontal"
      elementRef={workspaceRef}
      groupRef={groupRef}
      className={cn(
        "cute-chat-workspace-layout flex h-full w-full",
        !hasWorkspaceLayout && "cute-single-chat-shell",
        // 双栏：外壳铺一层浅底（与左侧会话栏同色），两个面板保持纯白圆角、**不描边**。
        // 分栏靠这层底色差表达，而不是靠 border —— 这样「面板边框」这条线就不存在了。
        hasWorkspaceLayout
          ? "gap-0 bg-[var(--chat-nav)] p-1"
          : "gap-0 bg-background"
      )}
      data-workspace-open={hasWorkspaceLayout ? "true" : "false"}
      data-workspace-empty={hasWorkspaceContent ? "false" : "true"}
      data-chat-read-only={readOnly ? "true" : "false"}
      onLayoutChange={onLayoutChange}
      onLayoutChanged={onLayoutChanged}
    >
      {/* Left Panel - Chat Area */}
      <Panel
        id="chat"
        style={{ overflow: "hidden" }}
        className={cn(
          "cute-chat-panel-left flex min-h-0 flex-col overflow-hidden bg-background",
          !hasWorkspaceLayout && "items-center",
          // 双栏时只保留圆角，不加描边 —— 与预览面板的分界由外壳底色差表达。
          hasWorkspaceLayout && "rounded-[var(--workspace-panel-radius)]",
          isLeftCollapsed && !isFocusMode && "w-14 min-w-14",
          (!isLeftCollapsed || isFocusMode) && "shrink-0"
        )}
        // ⚠️ 两个约束，缺一个都会把布局做坏：
        // 1. 必须走 `panelPercent`：库把裸数字当像素（v4 起），而这里的常量全是
        //    百分比语义。漏了 `%` 会把对话区压成 24~56px，工作区吃掉整屏。
        // 2. `defaultSize` 必须用常量：绑定拖拽中的宽度 state 会让库把布局重置
        //    回原值，分隔条拖不动。宽度回写统一走 `groupRef.setLayout()`。
        // 约束始终用常规区间：沉浸模式只走 setLayout(24%)，不再同步改 min/max。
        // 否则退出沉浸的那一帧，宽度恢复会先被旧的 maxSize(28%) 夹住，导致对话区变小。
        minSize={panelPercent(MIN_LEFT_WIDTH)}
        maxSize={panelPercent(hasWorkspaceLayout ? MAX_LEFT_WIDTH : 100)}
        defaultSize={CHAT_PANEL_DEFAULT_SIZE}
      >
        {chatColumn}
      </Panel>

      {hasWorkspaceLayout && !isFocusMode && !isLeftCollapsed ? (
        <Separator
          aria-label="调整对话区和工作区宽度"
          className={cn(
            // ZCode WorkspaceShellLayout.tsx:1626 —— 分隔条本体是一条透明命中条，
            // 平时完全不可见（无底色、无描边、无手柄），只有 hover / 拖拽 / 焦点时才浮出指示线。
            // 宽度 `w-1`（4px）与 ZCode 的分隔条一致；容器 `gap-0`，所以两栏之间**就只有这 4px**，
            // 外壳浅底从这条缝里透出来当分界。
            "cute-workspace-resizer group/handle relative z-10 flex h-full w-1 shrink-0 touch-none cursor-ew-resize items-center justify-center bg-transparent outline-none",
            "focus:outline-none focus-visible:ring-0",
            // 透明命中扩展：把 4px 视觉条的可拖拽区域撑到 12px，兼顾 ZCode 的极简外观与可用性。
            "before:absolute before:-inset-x-1 before:inset-y-0 before:content-['']",
            // 指示线：2px 圆角、三级前景半透明；上下按面板圆角内缩，默认完全透明。
            "after:pointer-events-none after:absolute after:left-1/2 after:-translate-x-1/2 after:w-0.5 after:rounded-full after:bg-foreground-subtlest/50 after:opacity-0 after:transition-opacity after:content-['']",
            "after:inset-y-[var(--workspace-panel-radius)]",
            // hover / 键盘焦点 / 拖拽中点亮（拖拽态由容器 data-workspace-resizing 驱动）
            "hover:after:opacity-100 focus-visible:after:opacity-100 [[data-workspace-resizing=true]_&]:after:opacity-100"
          )}
          title="拖拽调整左右区域宽度"
        />
      ) : null}

      {hasWorkspaceLayout ? (
        <button
          type="button"
          className="cute-workspace-scrim lg:hidden"
          aria-label="关闭工作区"
          onClick={onCloseMobileWorkspace}
        />
      ) : null}

      <Panel
        id="workspace"
        style={{ overflow: "hidden" }}
        className="cute-workspace-panel relative flex min-h-0 flex-1 flex-col overflow-hidden rounded-[var(--workspace-panel-radius)] bg-background"
        data-workspace-collapsed={hasWorkspaceLayout ? "false" : "true"}
        collapsible
        collapsedSize={0}
        minSize={panelPercent(24)}
      >
        {/* 会话级 ActionView 常驻挂载；隐藏会话用 hidden 容器保留 DOM 与 iframe。 */}
        {workspaceContent}
      </Panel>
    </Group>
  );
}
