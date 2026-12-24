import { useEffect, useRef, type RefObject } from "react";

/**
 * 手写抽屉 / 全屏浮层（非 Radix Dialog）的 Esc 关闭 + 焦点陷阱。
 *
 * 生图三层（预览 / 设置抽屉 / 蒙版编辑）与 MRag 抽屉此前都只有点击
 * 关闭：键盘进得去出不来，Tab 还会落到被遮住的页面上。统一走这里：
 * - 打开时记住原焦点并把焦点移入容器（首个可聚焦元素，无则容器本身，
 *   容器需 tabIndex={-1}）；
 * - Tab / Shift+Tab 在容器内环绕；
 * - Esc 关闭；多层叠开时只有最上层响应（全局栈）；
 * - 关闭 / 卸载后把焦点还给打开前的元素；
 * - 容器外有 Radix Dialog / AlertDialog 打开时让路，不抢它的 Esc/Tab。
 */

const FOCUSABLE_SELECTOR = [
  "a[href]",
  "button:not([disabled])",
  "input:not([disabled]):not([type='hidden'])",
  "select:not([disabled])",
  "textarea:not([disabled])",
  "[tabindex]:not([tabindex='-1'])",
].join(",");

/** 焦点陷阱环绕下标：current 不在列表内时按方向落到首/尾。 */
export function nextTrapIndex(params: {
  currentIndex: number;
  count: number;
  shiftKey: boolean;
}): number | null {
  const { currentIndex, count, shiftKey } = params;
  if (count < 1) return null;
  if (currentIndex < 0) return shiftKey ? count - 1 : 0;
  return shiftKey
    ? (currentIndex - 1 + count) % count
    : (currentIndex + 1) % count;
}

type TrapEntry = { id: symbol };
const trapStack: TrapEntry[] = [];

export function useDrawerFocusTrap(params: {
  /** 浮层是否打开；常驻挂载的抽屉传 open，条件挂载的传 true。 */
  active: boolean;
  containerRef: RefObject<HTMLElement | null>;
  onClose: () => void;
}): void {
  const { active, containerRef } = params;
  const onCloseRef = useRef(params.onClose);
  onCloseRef.current = params.onClose;

  useEffect(() => {
    if (!active) return;
    const container = containerRef.current;
    if (!container) return;

    const entry: TrapEntry = { id: Symbol("drawer-focus-trap") };
    trapStack.push(entry);
    const previouslyFocused =
      document.activeElement instanceof HTMLElement
        ? document.activeElement
        : null;

    const focusables = () =>
      Array.from(
        container.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)
      ).filter(
        (element) =>
          !element.hasAttribute("disabled") &&
          element.getClientRects().length > 0
      );

    // 打开即移入焦点；等一帧让进场动画 / inert 解除先落地。
    const frame = requestAnimationFrame(() => {
      if (!container.contains(document.activeElement)) {
        (focusables()[0] ?? container).focus();
      }
    });

    const onKeyDown = (event: KeyboardEvent) => {
      if (trapStack[trapStack.length - 1] !== entry) return;
      // 容器外另有模态弹窗（Radix portal）时，它在最上层，让它处理。
      const externalDialog = Array.from(
        document.querySelectorAll(
          '[role="dialog"]:not([data-state="closed"]), [role="alertdialog"]:not([data-state="closed"])'
        )
      ).some((dialog) => !container.contains(dialog));
      if (externalDialog) return;

      if (event.key === "Escape" && !event.isComposing) {
        event.preventDefault();
        event.stopPropagation();
        onCloseRef.current();
        return;
      }
      if (event.key !== "Tab") return;
      const items = focusables();
      if (items.length === 0) {
        event.preventDefault();
        container.focus();
        return;
      }
      const currentIndex = items.indexOf(
        document.activeElement as HTMLElement
      );
      const atEdge = event.shiftKey
        ? currentIndex <= 0
        : currentIndex === items.length - 1;
      if (currentIndex === -1 || atEdge) {
        event.preventDefault();
        const next = nextTrapIndex({
          currentIndex,
          count: items.length,
          shiftKey: event.shiftKey,
        });
        if (next !== null) items[next]?.focus();
      }
    };

    document.addEventListener("keydown", onKeyDown, true);
    return () => {
      cancelAnimationFrame(frame);
      document.removeEventListener("keydown", onKeyDown, true);
      const index = trapStack.indexOf(entry);
      if (index >= 0) trapStack.splice(index, 1);
      // 焦点还在容器内（或已丢到 body）时才归还，不抢用户已移走的焦点。
      const activeElement = document.activeElement;
      if (
        previouslyFocused &&
        document.contains(previouslyFocused) &&
        (activeElement === document.body ||
          container.contains(activeElement))
      ) {
        previouslyFocused.focus();
      }
    };
  }, [active, containerRef]);
}
