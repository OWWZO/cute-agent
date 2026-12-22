import { useCallback, useEffect, useMemo, useState, type RefObject } from "react";
import { useTextSelection } from "@/hooks/useTextSelection";
import {
  CONVERSATION_SELECTION_MAX_TEXT_LENGTH,
  dispatchConversationSelectionAddToChat,
} from "@/lib/promptContexts";
import {
  Popover,
  PopoverAnchor,
  PopoverContent,
} from "@/components/ui/popover";

interface MarkdownSelection {
  text: string;
  top: number;
  bottom: number;
  center: number;
}

/** 选区矩形 → Radix 虚拟锚点：菜单锚在选区中心，碰撞翻转交给 Popper。 */
export function selectionAnchorRect(selection: MarkdownSelection) {
  return {
    x: selection.center,
    y: selection.top,
    width: 0,
    height: Math.max(0, selection.bottom - selection.top),
    top: selection.top,
    bottom: selection.bottom,
    left: selection.center,
    right: selection.center,
  };
}

/**
 * Markdown 预览里的「选中正文 → 加入聊天」（移植自 ZCode `MarkdownSelectionTooltip`）。
 *
 * 挂在 `MarkdownFileRenderer` 的渲染分支上：选区落在正文容器内时弹出菜单，
 * 点击后走第三条链路（`# userselect:` JSON 块）。
 *
 * 浮层走 Radix Popover + 虚拟锚点：碰撞翻转 / Portal / Esc / 点外关闭 /
 * 进出动效都由原语给。不自动抢焦点——选区本身就是用户的注意力所在，
 * 抢走会让键盘选区失效；按钮仍可 Tab 到达，pointerdown 保选区不变。
 */
export function MarkdownSelectionMenu({
  rootRef,
  sourcePath,
}: {
  rootRef: RefObject<HTMLElement | null>;
  sourcePath?: string;
}) {
  const inspect = useCallback((): MarkdownSelection | null => {
    const root = rootRef.current;
    const selection = window.getSelection();
    if (!root || !selection || selection.isCollapsed || selection.rangeCount !== 1) return null;
    const range = selection.getRangeAt(0);
    if (!root.contains(range.startContainer) || !root.contains(range.endContainer)) return null;
    const text = selection.toString().trim();
    if (!text) return null;
    const rect = range.getBoundingClientRect();
    if (!rect.width && !rect.height) return null;
    return { text, top: rect.top, bottom: rect.bottom, center: rect.left + rect.width / 2 };
  }, [rootRef]);

  const { state, close } = useTextSelection({
    rootRef,
    enabled: true,
    inspect,
    observeSelectionChange: true,
  });

  // 保留上一帧选区：关闭时 Popover 还要播 150ms 退出动画，
  // state 已清空也得有锚点与文案可渲染，Presence 播完自行卸载。
  const [lastSelection, setLastSelection] = useState<MarkdownSelection | null>(null);
  useEffect(() => {
    if (state) setLastSelection(state);
  }, [state]);

  const selection = state ?? lastSelection;
  const virtualRef = useMemo(
    () =>
      selection
        ? {
            current: {
              getBoundingClientRect: () => {
                const rect = selectionAnchorRect(selection);
                return { ...rect, toJSON: () => rect };
              },
            },
          }
        : undefined,
    [selection]
  );

  if (!selection) return null;

  const tooLong = selection.text.length > CONVERSATION_SELECTION_MAX_TEXT_LENGTH;

  return (
    <Popover
      open={state != null}
      onOpenChange={(open) => {
        if (!open) close();
      }}
    >
      <PopoverAnchor virtualRef={virtualRef} aria-hidden="true" className="hidden" />
      <PopoverContent
        side="top"
        align="center"
        sideOffset={8}
        collisionPadding={12}
        data-markdown-selection-tooltip="true"
        className="w-auto max-w-[calc(100vw-24px)] flex-row gap-0 overflow-hidden p-0 text-ui-sm"
        onOpenAutoFocus={(event) => event.preventDefault()}
        onCloseAutoFocus={(event) => event.preventDefault()}
        onPointerDown={(event) => event.preventDefault()}
      >
        {tooLong ? (
          <div className="px-2.5 py-1.5 text-warning">
            选中的内容过长，请缩短后再试
          </div>
        ) : (
          <button
            type="button"
            className="min-w-0 px-2.5 py-1.5 hover:bg-hover"
            onClick={() => {
              const path = sourcePath?.trim();
              dispatchConversationSelectionAddToChat({
                text: selection.text,
                ...(path ? { path } : {}),
              });
              close();
            }}
          >
            加入聊天
          </button>
        )}
      </PopoverContent>
    </Popover>
  );
}

export default MarkdownSelectionMenu;
