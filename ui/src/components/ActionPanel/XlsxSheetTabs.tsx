import { useId, useRef, type KeyboardEvent } from "react";
import type { XlsxViewerController } from "@extend-ai/react-xlsx";
import { motion } from "motion/react";
import { SPRING_SOFT, useMotionConfig } from "@/lib/motion";
import { useActiveTabScrollIntoView } from "@/hooks/useActiveTabScroll";
import { cn } from "@/lib/utils";
import { SimpleTooltip } from "@/components/ui/tooltip";

/**
 * 工作表切换条。
 *
 * `@extend-ai/react-xlsx` 的默认工具栏同时承载编辑动作和 sheet tabs；
 * 预览关闭默认工具栏后会丢失多表导航，因此只通过 `toolbar` render prop
 * 补回只读的 sheet tabs（含键盘导航），与 ZCode `XlsxSheetTabs` 对齐。
 */
function getNextSheetTabIndex({
  currentIndex,
  key,
  tabCount,
}: {
  currentIndex: number;
  key: string;
  tabCount: number;
}): number | null {
  if (tabCount < 1) {
    return null;
  }
  if (key === "Home") {
    return 0;
  }
  if (key === "End") {
    return tabCount - 1;
  }
  if (key === "ArrowLeft") {
    return (currentIndex - 1 + tabCount) % tabCount;
  }
  if (key === "ArrowRight") {
    return (currentIndex + 1) % tabCount;
  }
  return null;
}

interface XlsxSheetTabsProps {
  controller: XlsxViewerController;
  /** tablist 的无障碍标签。 */
  label: string;
  /**
   * 工作表内容区（tabpanel）的元素 id。
   *
   * 面板由 `@extend-ai/react-xlsx` 自己渲染，本组件拿不到它的节点；调用方
   * 能给面板挂 id 时传进来，tab 才会通过 `aria-controls` 与其关联。
   */
  panelId?: string;
}

export function focusSheetTab(
  tabButtons: Pick<NodeListOf<HTMLElement>, "item"> | null | undefined,
  tabIndex: number
): boolean {
  const tab = tabButtons?.item(tabIndex);
  if (!tab) {
    return false;
  }
  tab.focus();
  return true;
}

export function XlsxSheetTabs({ controller, label, panelId }: XlsxSheetTabsProps) {
  const { activeTabIndex, setActiveTabIndex, tabs } = controller;
  const idPrefix = useId().replace(/[^a-zA-Z0-9_-]/g, "");
  const stripRef = useRef<HTMLDivElement>(null);
  const { reduce } = useMotionConfig();
  // 与工作区 tab 同口径：激活 sheet smooth 滚入（reduced 瞬时）、
  // 落定校正；指示器 layoutId 按实例隔离，多预览并存不串飞。
  useActiveTabScrollIntoView(
    stripRef,
    `${activeTabIndex}:${tabs.length}`,
    reduce,
    '[role="tab"][aria-selected="true"]'
  );

  if (tabs.length <= 1) {
    return null;
  }

  const selectTab = (tabIndex: number) => {
    setActiveTabIndex(tabIndex);
  };

  const handleKeyDown = (event: KeyboardEvent<HTMLButtonElement>, tabIndex: number) => {
    const nextTabIndex = getNextSheetTabIndex({
      currentIndex: tabIndex,
      key: event.key,
      tabCount: tabs.length,
    });
    if (nextTabIndex === null) {
      return;
    }

    event.preventDefault();
    selectTab(nextTabIndex);
    const tabButtons =
      event.currentTarget.parentElement?.querySelectorAll<HTMLElement>('[role="tab"]');
    focusSheetTab(tabButtons, nextTabIndex);
  };

  return (
    <div
      ref={stripRef}
      aria-label={label}
      className="no-scrollbar flex min-h-0 shrink-0 gap-1 overflow-x-auto overflow-y-hidden border-b border-chat-border bg-chat-surface-soft px-2 py-1"
      role="tablist"
    >
      {tabs.map((tab, tabIndex) => {
        const isActive = tabIndex === activeTabIndex;
        return (
          <SimpleTooltip key={tab.id} label={tab.name}>
            <button
              aria-controls={panelId}
              aria-selected={isActive}
              className={cn(
                "relative h-7 max-w-48 shrink-0 rounded-md px-2 text-ui-sm transition-colors",
                isActive
                  ? "font-semibold text-chat-text"
                  : "text-chat-text-soft hover:bg-chat-surface-muted hover:text-chat-text"
              )}
              id={`${idPrefix}-tab-${tabIndex}`}
              onClick={() => selectTab(tabIndex)}
              onKeyDown={(event) => handleKeyDown(event, tabIndex)}
              role="tab"
              tabIndex={isActive ? 0 : -1}
              type="button"
            >
              {isActive ? (
                // 滑动指示器：与工作区 tab 同款单块 layoutId 滑块。
                <motion.span
                  aria-hidden
                  data-xlsx-tab-indicator="true"
                  layoutId={
                    reduce
                      ? undefined
                      : `xlsx-sheet-tab-indicator-${idPrefix}`
                  }
                  transition={{
                    layout: reduce ? { duration: 0 } : SPRING_SOFT,
                  }}
                  className="absolute inset-0 rounded-md bg-chat-surface-muted"
                />
              ) : null}
              <span className="relative z-[1] block truncate">{tab.name}</span>
            </button>
          </SimpleTooltip>
        );
      })}
    </div>
  );
}

export default XlsxSheetTabs;
