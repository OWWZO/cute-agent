import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type FC,
  type FocusEvent as ReactFocusEvent,
  type KeyboardEvent as ReactKeyboardEvent,
  type MouseEvent as ReactMouseEvent,
  type PointerEvent as ReactPointerEvent,
} from "react";
import { useVirtualizer } from "@tanstack/react-virtual";
import {
  TICK_RAIL_PAD_PX,
  TICK_ROW_HEIGHT_COARSE_PX,
  TICK_ROW_HEIGHT_PX,
  resolvePointerRow,
  resolveTickCenter,
  resolveTickScale,
} from "@/lib/conversationNavigator";
import { cn } from "@/lib/utils";

const OPEN_DELAY_MS = 80;
const CLOSE_DELAY_MS = 120;
const HORIZONTAL_RESET_PX = 2;
const TOUCH_MOUSE_IGNORE_MS = 50;
const EASE_TICK = "cubic-bezier(0.23, 1, 0.32, 1)";

export type NavigatorItem = {
  key: string;
  requestId?: string;
  userPreview: string;
  assistantPreview: string;
};

function useTickRowHeight(): number {
  const [rowHeight, setRowHeight] = useState(TICK_ROW_HEIGHT_PX);
  useEffect(() => {
    if (typeof window === "undefined" || !window.matchMedia) return;
    const query = window.matchMedia("(pointer: coarse)");
    const sync = () =>
      setRowHeight(
        query.matches ? TICK_ROW_HEIGHT_COARSE_PX : TICK_ROW_HEIGHT_PX
      );
    sync();
    query.addEventListener("change", sync);
    return () => query.removeEventListener("change", sync);
  }, []);
  return rowHeight;
}

function usePrefersReducedMotion(): boolean {
  const [reduced, setReduced] = useState(false);
  useEffect(() => {
    if (typeof window === "undefined" || !window.matchMedia) return;
    const query = window.matchMedia("(prefers-reduced-motion: reduce)");
    const sync = () => setReduced(query.matches);
    sync();
    query.addEventListener("change", sync);
    return () => query.removeEventListener("change", sync);
  }, []);
  return reduced;
}

/**
 * 会话轮次导航轨。
 *
 * 形态采用「展开标签轨」：静息时是右侧一串刻度，指针停 80ms 后整条轨道向左展开，
 * 每一行直接显示用户提示词。保留刻度的连续跟手，但不再用单张卡片逐条预览。
 */
export const TurnNavigatorMarks: FC<{
  items: readonly NavigatorItem[];
  activeIndex: number;
  isJumping?: boolean;
  onJump: (index: number) => void;
}> = ({ items, activeIndex, isJumping = false, onJump }) => {
  const rowHeight = useTickRowHeight();
  const reducedMotion = usePrefersReducedMotion();
  const railRef = useRef<HTMLDivElement | null>(null);
  const openTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const closeTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lastClientXRef = useRef<number | null>(null);
  const lastClientYRef = useRef<number | null>(null);
  const pointerTypeRef = useRef("");
  const touchUpAtRef = useRef(0);
  const pointerCanceledRef = useRef(false);
  const lastPreviewedIndexRef = useRef<number | null>(null);
  const touchPreviewConsumedRef = useRef(false);
  const pendingFocusIndexRef = useRef<number | null>(null);
  const didInitialScrollRef = useRef(false);

  const [pointerRow, setPointerRow] = useState<number | undefined>(undefined);
  const [railMode, setRailMode] = useState<"follow" | "browse">("follow");
  const [expanded, setExpanded] = useState(false);
  const [instant, setInstant] = useState(false);
  const [keyboardLitIndex, setKeyboardLitIndex] = useState<number | null>(null);

  const railVirtualizer = useVirtualizer({
    count: items.length,
    estimateSize: () => rowHeight,
    getScrollElement: () => railRef.current,
    overscan: 8,
  });
  const virtualRows = railVirtualizer.getVirtualItems();
  const railContentHeight =
    railVirtualizer.getTotalSize() + TICK_RAIL_PAD_PX * 2;

  const clearOpenTimer = useCallback(() => {
    if (openTimerRef.current !== null) {
      clearTimeout(openTimerRef.current);
      openTimerRef.current = null;
    }
  }, []);

  const clearCloseTimer = useCallback(() => {
    if (closeTimerRef.current !== null) {
      clearTimeout(closeTimerRef.current);
      closeTimerRef.current = null;
    }
  }, []);

  const closeRail = useCallback(() => {
    clearOpenTimer();
    clearCloseTimer();
    setKeyboardLitIndex(null);
    closeTimerRef.current = setTimeout(() => {
      setExpanded(false);
      setPointerRow(undefined);
    }, CLOSE_DELAY_MS);
  }, [clearCloseTimer, clearOpenTimer]);

  const restartOpenTimer = useCallback(() => {
    clearOpenTimer();
    clearCloseTimer();
    openTimerRef.current = setTimeout(() => {
      openTimerRef.current = null;
      setExpanded(true);
    }, OPEN_DELAY_MS);
  }, [clearCloseTimer, clearOpenTimer]);

  const enterBrowse = useCallback(
    (event: ReactPointerEvent<HTMLDivElement>) => {
      setRailMode("browse");
      setInstant(false);
      const rail = railRef.current;
      if (rail) {
        rail.scrollTo({ top: rail.scrollTop, behavior: "instant" });
      }
      lastClientXRef.current = event.clientX;
      lastClientYRef.current = event.clientY;
      restartOpenTimer();
    },
    [restartOpenTimer]
  );

  const leaveBrowse = useCallback(() => {
    setRailMode("follow");
    lastClientXRef.current = null;
    lastClientYRef.current = null;
    closeRail();
  }, [closeRail]);

  const syncPointerRow = useCallback(
    (clientY: number) => {
      const rail = railRef.current;
      if (!rail) return;
      const rect = rail.getBoundingClientRect();
      setPointerRow(
        resolvePointerRow(clientY, rect.top, rail.scrollTop, rowHeight)
      );
    },
    [rowHeight]
  );

  const handlePointerMove = useCallback(
    (event: ReactPointerEvent<HTMLDivElement>) => {
      if (
        event.pointerType === "mouse" &&
        performance.now() - touchUpAtRef.current < TOUCH_MOUSE_IGNORE_MS
      ) {
        return;
      }
      lastClientYRef.current = event.clientY;
      syncPointerRow(event.clientY);
      setKeyboardLitIndex(null);

      if (expanded) return;
      const previousX = lastClientXRef.current;
      lastClientXRef.current = event.clientX;
      const movedHorizontally =
        previousX !== null &&
        Math.abs(event.clientX - previousX) >= HORIZONTAL_RESET_PX;
      if (movedHorizontally) restartOpenTimer();
    },
    [expanded, restartOpenTimer, syncPointerRow]
  );

  const handleRailScroll = useCallback(() => {
    if (railMode !== "browse" || !expanded) return;
    const rail = railRef.current;
    if (!rail) return;
    if (lastClientYRef.current !== null) {
      syncPointerRow(lastClientYRef.current);
    }
  }, [expanded, railMode, syncPointerRow]);

  useEffect(() => {
    railVirtualizer.measure();
  }, [railVirtualizer, rowHeight]);

  /**
   * 跟随模式只负责把“当前轮”带到轨道中央。
   *
   * 轨道覆盖全部轮次（虚拟化），活动项从 0 走到 499 时，这里按真实
   * scrollTop 计算居中位置，保持和旧窗口实现一致的平滑跟随观感。
   */
  useEffect(() => {
    const rail = railRef.current;
    if (!rail || railMode !== "follow" || isJumping) return;
    if (activeIndex < 0 || activeIndex >= items.length) return;

    const target = resolveTickCenter(activeIndex, rowHeight);
    const viewTop = rail.scrollTop;
    const viewBottom = viewTop + rail.clientHeight;
    if (
      target >= viewTop + rowHeight / 2 &&
      target <= viewBottom - rowHeight / 2
    ) {
      return;
    }
    const maxScroll = Math.max(0, railContentHeight - rail.clientHeight);
    const desired = Math.min(
      Math.max(target - rail.clientHeight / 2, 0),
      maxScroll
    );
    const first = !didInitialScrollRef.current;
    didInitialScrollRef.current = true;
    rail.scrollTo({
      top: desired,
      behavior: first || reducedMotion ? "auto" : "smooth",
    });
  }, [
    activeIndex,
    isJumping,
    items.length,
    railContentHeight,
    railMode,
    reducedMotion,
    rowHeight,
  ]);

  useEffect(() => {
    const index = pendingFocusIndexRef.current;
    if (index === null) return;
    if (index >= items.length) {
      pendingFocusIndexRef.current = null;
      return;
    }
    const tick = railRef.current?.querySelector<HTMLElement>(
      `[data-turn-index="${index}"]`
    );
    if (!tick) return;
    pendingFocusIndexRef.current = null;
    tick.focus();
  }, [items.length, virtualRows]);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    document.addEventListener(
      "pointerdown",
      () => {
        pointerCanceledRef.current = false;
      },
      { signal, passive: true }
    );
    document.addEventListener(
      "pointercancel",
      () => {
        pointerCanceledRef.current = true;
      },
      { signal, passive: true }
    );
    document.addEventListener(
      "pointerup",
      (event) => {
        if (event.pointerType === "touch") {
          touchUpAtRef.current = performance.now();
          if (pointerCanceledRef.current || !expanded) return;
          const target = event.target as HTMLElement | null;
          if (railRef.current?.contains(target ?? null)) return;
          closeRail();
        return;
        }
      if (pointerCanceledRef.current) return;
      const target = event.target as HTMLElement | null;
      if (!railRef.current?.contains(target ?? null)) closeRail();
      },
      { signal }
    );
    window.addEventListener(
      "keydown",
      (event) => {
        if (event.key === "Escape") {
          clearOpenTimer();
          clearCloseTimer();
          setKeyboardLitIndex(null);
          setExpanded(false);
        }
      },
      { signal }
    );
    return () => {
      controller.abort();
      clearOpenTimer();
      clearCloseTimer();
    };
  }, [clearCloseTimer, clearOpenTimer, closeRail, expanded]);

  const handleActivate = useCallback(
    (event: ReactMouseEvent<HTMLAnchorElement>, index: number) => {
      const pointerType = pointerTypeRef.current;
      if (
        pointerType === "mouse" &&
        performance.now() - touchUpAtRef.current < TOUCH_MOUSE_IGNORE_MS
      ) {
        return;
      }
      if (
        event.metaKey ||
        event.ctrlKey ||
        event.shiftKey ||
        event.altKey ||
        event.button !== 0
      ) {
        return;
      }
      event.preventDefault();
      if (pointerType === "touch") {
        if (
          lastPreviewedIndexRef.current === index &&
          !touchPreviewConsumedRef.current
        ) {
          touchPreviewConsumedRef.current = true;
          setKeyboardLitIndex(index);
          return;
        }
        lastPreviewedIndexRef.current = index;
        touchPreviewConsumedRef.current = false;
      }
      onJump(index);
      setKeyboardLitIndex(index);
      if (pointerType === "touch") {
        lastPreviewedIndexRef.current = null;
        touchPreviewConsumedRef.current = false;
      }
      if (event.detail === 0) {
        clearOpenTimer();
        clearCloseTimer();
        setKeyboardLitIndex(null);
        setExpanded(false);
      }
    },
    [clearCloseTimer, clearOpenTimer, onJump]
  );

  const handleFocus = useCallback(
    (event: ReactFocusEvent<HTMLAnchorElement>) => {
      if (!event.currentTarget.matches(":focus-visible")) return;
      setRailMode("browse");
      setInstant(true);
      setExpanded(true);
      const index = Number(event.currentTarget.dataset.turnIndex);
      setKeyboardLitIndex(Number.isFinite(index) ? index : null);
    },
    []
  );

  /**
   * 键盘焦点离开轨道 → 回到跟随模式。
   *
   * 鼠标有 `pointerleave` 复位，键盘此前没有对应出口：Tab 进来一次后
   * `railMode` 永远是 browse，窗口冻结、流式新轮次也不会再出现。
   */
  const handleRailBlur = useCallback(
    (event: ReactFocusEvent<HTMLDivElement>) => {
      const next = event.relatedTarget as Node | null;
      if (next && railRef.current?.contains(next)) {
        return;
      }
      setRailMode("follow");
      setInstant(false);
      setKeyboardLitIndex(null);
      setExpanded(false);
    },
    []
  );

  const handleKeyDown = useCallback(
    (event: ReactKeyboardEvent<HTMLDivElement>) => {
      const current = Number(
        (event.target as HTMLElement).dataset.turnIndex
      );
      if (!Number.isFinite(current)) return;

      let next = current;
      switch (event.key) {
        case "ArrowDown":
          next = Math.min(items.length - 1, current + 1);
          break;
        case "ArrowUp":
          next = Math.max(0, current - 1);
          break;
        case "Home":
          next = 0;
          break;
        case "End":
          next = items.length - 1;
          break;
        default:
          return;
      }
      event.preventDefault();
      setInstant(true);
      setKeyboardLitIndex(next);
      railVirtualizer.scrollToIndex(next, { align: "auto" });
      const immediateTick = railRef.current?.querySelector<HTMLElement>(
        `[data-turn-index="${next}"]`
      );
      if (immediateTick) {
        immediateTick.focus();
      } else {
        pendingFocusIndexRef.current = next;
      }
    },
    [items.length, railVirtualizer]
  );

  if (items.length === 0) return null;

  return (
    <div
      ref={railRef}
      onPointerEnter={enterBrowse}
      onPointerLeave={leaveBrowse}
      onPointerMove={handlePointerMove}
      onScroll={handleRailScroll}
      onBlur={handleRailBlur}
      onKeyDown={handleKeyDown}
      className={cn(
        "pointer-events-auto absolute right-0 top-1/2 max-h-[calc(100%-2rem)] -translate-y-1/2 overflow-y-auto rounded-2xl border border-transparent",
        expanded
          ? "w-[280px] border-[var(--chat-border)] bg-[var(--chat-surface)]/98 shadow-[var(--shadow-lg)] backdrop-blur-xl"
          : "w-9 bg-[var(--chat-surface)]/72"
      )}
    >
      <div className="relative w-full" style={{ height: railContentHeight }}>
        {virtualRows.map((virtualRow) => {
          const index = virtualRow.index;
          const item = items[index];
          if (!item) return null;
          const scale = resolveTickScale(index, pointerRow, activeIndex);
          const isCurrent = index === activeIndex;
          const isPointerLit =
            pointerRow !== undefined && Math.round(pointerRow) === index;
          const isLit = keyboardLitIndex === index || isPointerLit;
          return (
            <a
              key={item.key}
              data-tick
              data-turn-index={index}
              data-lit={isLit || undefined}
              href={`#turn-${index + 1}`}
              aria-current={isCurrent ? "location" : undefined}
              aria-describedby={`turn-nav-desc-${index}`}
              style={{
                height: rowHeight,
                transform: `translateY(${TICK_RAIL_PAD_PX + virtualRow.start}px)`,
              }}
              onPointerDown={(event) => {
                pointerTypeRef.current = event.pointerType;
                setKeyboardLitIndex(index);
                if (event.pointerType === "touch") {
                  if (lastPreviewedIndexRef.current !== index) {
                    lastPreviewedIndexRef.current = index;
                    touchPreviewConsumedRef.current = false;
                    clearOpenTimer();
                    clearCloseTimer();
                    setExpanded(true);
                  }
                }
              }}
              onClick={(event) => handleActivate(event, index)}
              onFocus={handleFocus}
              className={cn(
                "absolute left-0 top-0 flex items-center gap-2 rounded-lg pr-2 text-right text-[var(--chat-text-muted)] [-webkit-tap-highlight-color:transparent] focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-[var(--chat-accent)]",
                expanded ? "w-full gap-3 px-3" : "w-9 justify-end"
              )}
            >
              <span
                className={cn(
                  "min-w-0 flex-1 truncate text-ui-xs",
                  isCurrent && "font-medium",
                  isLit && "text-[var(--chat-accent)]"
                )}
              >
                {expanded ? item.userPreview : ""}
              </span>
              <span
                aria-hidden="true"
                className={cn(
                  "block h-0.5 w-6 shrink-0 origin-right rounded-full",
                  isLit ? "bg-[var(--chat-accent)]" : "bg-[var(--chat-text-soft)]"
                )}
                style={{
                  transform: `scaleX(${scale})`,
                  opacity: isLit ? 1 : 0.65,
                  transition:
                    instant || reducedMotion
                      ? "none"
                      : `transform 160ms ${EASE_TICK}, opacity 160ms ${EASE_TICK}, background-color 160ms ${EASE_TICK}`,
                }}
              />
            </a>
          );
        })}
      </div>
      <div hidden>
        {virtualRows.map((virtualRow) => {
          const item = items[virtualRow.index];
          if (!item) return null;
          return (
            <span key={item.key} id={`turn-nav-desc-${virtualRow.index}`}>
              {item.assistantPreview}
            </span>
          );
        })}
      </div>
      {/* 触屏首次点击只展开；这里保留空节点以确保 pointerup 能识别轨道内点击。 */}
    </div>
  );
};
