import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type FC,
  type FocusEvent as ReactFocusEvent,
  type KeyboardEvent as ReactKeyboardEvent,
  type MouseEvent as ReactMouseEvent,
  type PointerEvent as ReactPointerEvent,
} from "react";
import {
  TICK_RAIL_PAD_PX,
  TICK_ROW_HEIGHT_COARSE_PX,
  TICK_ROW_HEIGHT_PX,
  resolveMarkWindow,
  resolvePointerRow,
  resolveTickCenter,
  resolveTickScale,
  toContainerY,
} from "@/lib/conversationNavigator";
import { cn } from "@/lib/utils";

/** 指针停止横向移动多久后开卡。 */
const CARD_OPEN_DELAY_MS = 80;
/** 指针离开「轨道 + 卡片」多久后关。 */
const CARD_CLOSE_DELAY_MS = 120;
/** 关闭后多久内重新命中则免延迟开卡。 */
const CARD_REOPEN_WINDOW_MS = 400;
/** 卡片淡出时长；也是「重开是否保留淡入」的分界。 */
const CARD_FADE_OUT_MS = 120;
/** 卡片位移与高度过渡时长。 */
const CARD_TRAVEL_MS = 200;
/** 卡片出现动画时长。 */
const CARD_APPEAR_MS = 180;
const CARD_TEXT_OUT_MS = 120;
const CARD_TEXT_IN_MS = 180;
/** 卡片与组件上下边缘的最小距离。 */
const CARD_EDGE_PAD_PX = 8;
const CARD_WIDTH_PX = 260;
/** 两次 pointermove 横向间距达到该值即重置开卡计时。 */
const HORIZONTAL_RESET_PX = 2;
/** iOS 在 tap 后会补发同位 mouse 事件，这段时间内必须忽略。 */
const TOUCH_MOUSE_IGNORE_MS = 50;
const TICK_EASE = "cubic-bezier(0.23, 1, 0.32, 1)";

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), max);
}

/** 粗指针（触屏）用更大的行高，其余用 24px。 */
function useTickRowHeight(): number {
  const [rowHeight, setRowHeight] = useState(TICK_ROW_HEIGHT_PX);
  useEffect(() => {
    if (typeof window === "undefined" || !window.matchMedia) {
      return;
    }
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
    if (typeof window === "undefined" || !window.matchMedia) {
      return;
    }
    const query = window.matchMedia("(prefers-reduced-motion: reduce)");
    const sync = () => setReduced(query.matches);
    sync();
    query.addEventListener("change", sync);
    return () => query.removeEventListener("change", sync);
  }, []);
  return reduced;
}

export type NavigatorItem = {
  key: string;
  requestId?: string;
  userPreview: string;
  assistantPreview: string;
  isRunning: boolean;
};

/**
 * 单张预览卡片。
 *
 * 卡片必须放在滚动容器**外面**（兄弟节点）：`overflow-y: auto` 会让横向也变成
 * `auto`，卡片比轨道宽，放进去会被横向裁掉。
 *
 * 文本用 `element.animate()` 而不是 React 渲染：切换打断正在进入的文字时，
 * 要先 `commitStyles()` 再让它离场，从**当前位置**淡出而不是从起点重来。
 */
const NavigatorCard: FC<{
  item: NavigatorItem;
  index: number;
  /** 目标刻度中心（轨道容器坐标）。 */
  centerY: number;
  /** 轨道在组件内的垂直偏移（轨道比组件矮时居中留白）。 */
  railOffsetY: number;
  stageHeight: number;
  visible: boolean;
  /** 键盘导航时为真：一切过渡瞬时到位。 */
  instant: boolean;
  /** 冷开时为真：不位移，只淡入（「出现在它自己的刻度上」）。 */
  snap: boolean;
  reducedMotion: boolean;
  onPointerEnter: () => void;
  onPointerLeave: () => void;
  onActivate: () => void;
}> = ({
  item,
  index,
  centerY,
  railOffsetY,
  stageHeight,
  visible,
  instant,
  snap,
  reducedMotion,
  onPointerEnter,
  onPointerLeave,
  onActivate,
}) => {
  const bodyRef = useRef<HTMLDivElement | null>(null);
  const previousIndexRef = useRef(index);
  const [height, setHeight] = useState(0);
  /** 首帧高度直接落位，不做 0 → h 的长高动画。 */
  const [heightReady, setHeightReady] = useState(false);
  const heightReadyRef = useRef(false);
  /**
   * 动画开关只在这里读，不进 effect 依赖。
   *
   * ⚠️ `instant` / `reducedMotion` 变化与「换了一条文案」无关；若放进依赖，
   * 每次切换键盘模式都会再 append 一张文字面，出现重复文字。
   */
  const animateOptionsRef = useRef({ instant, reducedMotion });
  animateOptionsRef.current = { instant, reducedMotion };

  useLayoutEffect(() => {
    const body = bodyRef.current;
    if (!body) {
      return;
    }
    const previous = Array.from(body.children) as HTMLElement[];
    const direction = index >= previousIndexRef.current ? 1 : -1;
    previousIndexRef.current = index;

    const face = document.createElement("div");
    face.style.cssText = "position:absolute;inset-inline:0;top:0;";

    const title = document.createElement("p");
    title.className = "text-ui-caption font-medium text-[var(--chat-text)]";
    title.textContent = item.userPreview;
    face.append(title);

    if (item.assistantPreview) {
      const text = document.createElement("p");
      text.className =
        "mt-0.5 line-clamp-3 text-ui-xs leading-normal text-[var(--chat-text-muted)]";
      text.textContent = item.assistantPreview;
      face.append(text);
    }

    body.append(face);
    setHeight(face.offsetHeight);
    if (!heightReadyRef.current) {
      heightReadyRef.current = true;
      requestAnimationFrame(() => setHeightReady(true));
    }

    const animate =
      !animateOptionsRef.current.instant &&
      !animateOptionsRef.current.reducedMotion;
    previous.forEach((old) => {
      if (!animate) {
        old.remove();
        return;
      }
      // 被打断的入场文字：先提交当前样式，再从当前位置离场。
      old.getAnimations().forEach((animation) => {
        try {
          animation.commitStyles();
        } catch {
          // 个别实现不支持 commitStyles，退化为直接离场。
        }
        animation.cancel();
      });
      const computed = getComputedStyle(old);
      const out = old.animate(
        [
          {
            opacity: computed.opacity,
            transform: computed.transform,
            filter: computed.filter,
          },
          {
            opacity: 0,
            transform: `translateY(${4 * direction}px)`,
            filter: "blur(3px)",
          },
        ],
        { duration: CARD_TEXT_OUT_MS, easing: TICK_EASE, fill: "forwards" }
      );
      out.onfinish = () => old.remove();
    });

    if (animate) {
      face.animate(
        [
          {
            opacity: 0,
            transform: `translateY(${-4 * direction}px)`,
            filter: "blur(3px)",
          },
          { opacity: 1, transform: "translateY(0)", filter: "blur(0px)" },
        ],
        { duration: CARD_TEXT_IN_MS, easing: TICK_EASE }
      );
    }
  }, [item, index]);

  const offset = clamp(
    railOffsetY + centerY - height / 2,
    CARD_EDGE_PAD_PX,
    Math.max(CARD_EDGE_PAD_PX, stageHeight - height - CARD_EDGE_PAD_PX)
  );
  const still = instant || reducedMotion;
  const noTravel = still || snap;

  return (
    <div
      data-turn-navigator-card
      aria-hidden="true"
      onPointerEnter={onPointerEnter}
      onPointerLeave={onPointerLeave}
      onClick={onActivate}
      style={{
        width: CARD_WIDTH_PX,
        transform: `translateY(${offset}px)`,
        transition: noTravel
          ? "none"
          : `transform ${CARD_TRAVEL_MS}ms ${TICK_EASE}`,
      }}
      className={cn(
        "absolute right-full top-0 z-20 pr-2",
        visible ? "pointer-events-auto cursor-pointer" : "pointer-events-none"
      )}
    >
      <div
        style={{
          height,
          opacity: visible ? 1 : 0,
          transform: visible ? "none" : "translateX(-4px) scale(0.98)",
          transformOrigin: "right center",
          transition: still
            ? "none"
            : visible
              ? `opacity ${CARD_APPEAR_MS}ms ${TICK_EASE}, transform ${CARD_APPEAR_MS}ms ${TICK_EASE}${heightReady ? `, height ${CARD_TRAVEL_MS}ms ${TICK_EASE}` : ""}`
              : `opacity ${CARD_FADE_OUT_MS}ms ${TICK_EASE}, transform ${CARD_FADE_OUT_MS}ms ${TICK_EASE}${heightReady ? `, height ${CARD_TRAVEL_MS}ms ${TICK_EASE}` : ""}`,
        }}
        className="relative overflow-hidden rounded-[10px] border border-[var(--chat-border-strong)] bg-[var(--chat-surface)] px-3 py-2.5 shadow-[var(--shadow-md)]"
      >
        <div ref={bodyRef} className="relative h-full" />
      </div>
    </div>
  );
};

/**
 * 会话轮次导航轨的刻度层。
 *
 * 职责：刻度渲染、指针跟手、轨道自身的滚动权（`railMode`）、单张预览卡片。
 * 不参与对话区宽度测量与跳转实现 —— 那部分在 `ConversationTurnNavigator`。
 *
 * 两条滚动必须分清：**对话区**（滚消息，永不因悬停被打断）与**轨道**
 * （滚刻度，指针在场时冻结）。
 */
export const TurnNavigatorMarks: FC<{
  items: readonly NavigatorItem[];
  activeIndex: number;
  /** 程序化跳转进行中：期间禁止自动跟随，避免逐帧追一个每帧都在跑的目标。 */
  isJumping?: boolean;
  onJump: (index: number) => void;
}> = ({ items, activeIndex, isJumping = false, onJump }) => {
  const rowHeight = useTickRowHeight();
  const reducedMotion = usePrefersReducedMotion();
  const railRef = useRef<HTMLDivElement | null>(null);
  const lastClientYRef = useRef<number | null>(null);
  const lastClientXRef = useRef<number | null>(null);
  const hoverIndexRef = useRef<number | undefined>(undefined);
  const openTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const closeTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lastCloseAtRef = useRef(0);
  const dismissedIndexRef = useRef<number | null>(null);
  const pointerTypeRef = useRef("");
  const touchUpAtRef = useRef(0);
  const pointerCanceledRef = useRef(false);
  const overRailRef = useRef(false);
  const overCardRef = useRef(false);

  const [pointerRow, setPointerRow] = useState<number | undefined>(undefined);
  /** 键盘导航期间一切过渡瞬时到位。 */
  const [instant, setInstant] = useState(false);
  const [stageHeight, setStageHeight] = useState(0);
  const [railOffsetY, setRailOffsetY] = useState(0);
  /** 轨道 scrollTop 的响应式副本：卡片定位必须跟着它重算。 */
  const [railScrollTop, setRailScrollTop] = useState(0);
  /** 首次定位前不做平滑滚动，避免长会话挂载时轨道从顶部滑下来。 */
  const didInitialScrollRef = useRef(false);
  const stageRef = useRef<HTMLDivElement | null>(null);
  /**
   * 轨道滚动的唯一驱动者：
   * - `follow`：只有「跟随当前轮」能写 scrollTop；
   * - `browse`：只有用户滚轮能写，自动跟随在这条分支里不存在。
   */
  const [railMode, setRailMode] = useState<"follow" | "browse">("follow");
  const [cardIndex, setCardIndex] = useState<number | undefined>(undefined);
  const [cardVisible, setCardVisible] = useState(false);
  /** 冷开：卡片出现在自己的刻度上，不做位移。 */
  const [cardSnap, setCardSnap] = useState(false);

  /**
   * 刻度窗口。
   *
   * 指针在轨道上（`browse`）时**冻结**：否则对话区一滚，`activeIndex` 变化会让
   * 窗口整体平移，出现「手没动、刻度自己跳」。
   */
  const frozenWindowRef = useRef<{ start: number; end: number } | null>(null);
  if (railMode === "browse") {
    if (frozenWindowRef.current === null) {
      frozenWindowRef.current = resolveMarkWindow(items.length, activeIndex);
    }
  } else {
    frozenWindowRef.current = null;
  }
  const markWindow =
    frozenWindowRef.current ?? resolveMarkWindow(items.length, activeIndex);
  const markItems = items.slice(markWindow.start, markWindow.end);
  const activeLocal = activeIndex - markWindow.start;

  const cardVisibleRef = useRef(cardVisible);
  cardVisibleRef.current = cardVisible;
  const cardIndexRef = useRef(cardIndex);
  cardIndexRef.current = cardIndex;

  const cancelOpenTimer = useCallback(() => {
    if (openTimerRef.current !== null) {
      clearTimeout(openTimerRef.current);
      openTimerRef.current = null;
    }
  }, []);

  const cancelCloseTimer = useCallback(() => {
    if (closeTimerRef.current !== null) {
      clearTimeout(closeTimerRef.current);
      closeTimerRef.current = null;
    }
  }, []);

  const showCard = useCallback((index: number) => {
    setCardSnap(false);
    setCardIndex(index);
    setCardVisible(true);
  }, []);

  /**
   * 打开卡片。
   *
   * - 距上次关闭 > 400ms：冷开，先落位再淡入，不「滑过去」；
   * - 120–400ms：直接显示，不做淡入；
   * - < 120ms：卡片还在淡出，按「移动」处理，淡入从当前透明度回退。
   */
  const openCard = useCallback(
    (index: number) => {
      const sinceClose =
        lastCloseAtRef.current === 0
          ? Number.POSITIVE_INFINITY
          : performance.now() - lastCloseAtRef.current;

      if (sinceClose > CARD_REOPEN_WINDOW_MS) {
        setCardSnap(true);
        // 冷开要淡入：先以不可见状态落位，下一帧再显示，否则会「凭空出现」。
        setCardVisible(false);
        setCardIndex(index);
        requestAnimationFrame(() => {
          setCardVisible(true);
          requestAnimationFrame(() => setCardSnap(false));
        });
        return;
      }
      if (sinceClose > CARD_FADE_OUT_MS) {
        setCardIndex(index);
        setCardVisible(true);
        setInstant(true);
        requestAnimationFrame(() =>
          requestAnimationFrame(() => setInstant(false))
        );
        return;
      }
      showCard(index);
    },
    [showCard]
  );

  /** 起 80ms 计时；计时器触发时才去读「当时」指针下的刻度。 */
  const restartOpenTimer = useCallback(() => {
    cancelOpenTimer();
    const sinceClose =
      lastCloseAtRef.current === 0
        ? Number.POSITIVE_INFINITY
        : performance.now() - lastCloseAtRef.current;
    if (sinceClose <= CARD_REOPEN_WINDOW_MS) {
      const lit = hoverIndexRef.current;
      if (lit !== undefined) {
        openCard(lit);
      }
      return;
    }
    openTimerRef.current = setTimeout(() => {
      openTimerRef.current = null;
      const lit = hoverIndexRef.current;
      if (lit !== undefined) {
        openCard(lit);
      }
    }, CARD_OPEN_DELAY_MS);
  }, [cancelOpenTimer, openCard]);

  const scheduleClose = useCallback(() => {
    cancelOpenTimer();
    cancelCloseTimer();
    closeTimerRef.current = setTimeout(() => {
      closeTimerRef.current = null;
      setCardVisible(false);
      lastCloseAtRef.current = performance.now();
      // 指针已经离开轨道与卡片：把滚动权交还「跟随当前轮」。
      if (!overRailRef.current && !overCardRef.current) {
        setRailMode("follow");
      }
    }, CARD_CLOSE_DELAY_MS);
  }, [cancelCloseTimer, cancelOpenTimer]);

  /** Esc / 点击外部：立即收起，并且在指针移到**另一根**刻度前不再重开。 */
  const dismissCard = useCallback(() => {
    cancelOpenTimer();
    cancelCloseTimer();
    if (cardIndexRef.current !== undefined) {
      dismissedIndexRef.current = cardIndexRef.current;
    }
    setCardVisible(false);
    lastCloseAtRef.current = performance.now();
  }, [cancelCloseTimer, cancelOpenTimer]);

  /** 用某一屏幕 y 重算指针行号（内容坐标，已含 scrollTop）。 */
  const syncPointerRow = useCallback(
    (clientY: number) => {
      const rail = railRef.current;
      if (!rail) {
        return undefined;
      }
      const rect = rail.getBoundingClientRect();
      const row = resolvePointerRow(
        clientY,
        rect.top,
        rail.scrollTop,
        rowHeight
      );
      setPointerRow(row);
      return row;
    },
    [rowHeight]
  );

  const enterBrowse = useCallback(() => {
    overRailRef.current = true;
    setRailMode("browse");
    setInstant(false);
    cancelCloseTimer();
    const rail = railRef.current;
    if (rail) {
      // 中断在途平滑滚动：同步写一次当前位置，浏览器会放弃未完成的 scrollTo。
      rail.scrollTo({ top: rail.scrollTop, behavior: "instant" });
    }
    restartOpenTimer();
  }, [cancelCloseTimer, restartOpenTimer]);

  const leaveBrowse = useCallback(() => {
    overRailRef.current = false;
    setRailMode("follow");
    // 卡片开着时指针可能只是移到了卡片上：此时保留指针位置，
    // 否则刻度会在鼠标经过卡片的瞬间全部缩回。
    if (!cardVisibleRef.current) {
      setPointerRow(undefined);
    }
    hoverIndexRef.current = undefined;
    lastClientYRef.current = null;
    lastClientXRef.current = null;
    scheduleClose();
  }, [scheduleClose]);

  /**
   * 指针移到卡片上。
   *
   * 必须保持 `browse`：卡片位置锚在轨道上，轨道一自动滚卡片就错位（计划 R7）。
   */
  const enterCard = useCallback(() => {
    overCardRef.current = true;
    cancelCloseTimer();
    setRailMode("browse");
  }, [cancelCloseTimer]);

  const leaveCard = useCallback(() => {
    overCardRef.current = false;
    scheduleClose();
  }, [scheduleClose]);

  const handlePointerMove = useCallback(
    (event: ReactPointerEvent<HTMLDivElement>) => {
      // iOS 在 tap 后会补发同位 mouse 事件，这段时间内必须忽略。
      if (
        event.pointerType === "mouse" &&
        performance.now() - touchUpAtRef.current < TOUCH_MOUSE_IGNORE_MS
      ) {
        return;
      }
      lastClientYRef.current = event.clientY;
      const previousX = lastClientXRef.current;
      lastClientXRef.current = event.clientX;
      const row = syncPointerRow(event.clientY);
      if (row === undefined) {
        return;
      }
      const localIndex = Math.round(row);
      if (localIndex < 0 || localIndex >= markItems.length) {
        return;
      }
      const globalIndex = markWindow.start + localIndex;
      hoverIndexRef.current = globalIndex;

      if (dismissedIndexRef.current === globalIndex) {
        return;
      }
      dismissedIndexRef.current = null;

      if (cardVisibleRef.current) {
        if (globalIndex !== cardIndexRef.current) {
          setCardIndex(globalIndex);
        }
        return;
      }
      // 进场时若计时器已空转（进场那一刻还不知道指针在哪根），这里补一次。
      if (openTimerRef.current === null) {
        restartOpenTimer();
      }
      const movedHorizontally =
        previousX !== null &&
        Math.abs(event.clientX - previousX) >= HORIZONTAL_RESET_PX;
      if (movedHorizontally) {
        restartOpenTimer();
      }
    },
    [markItems.length, markWindow.start, restartOpenTimer, syncPointerRow]
  );

  /**
   * 轨道自身滚动时重算指针行号。
   *
   * 指针在轨道上用滚轮，`clientY` 没变但 `scrollTop` 变了 —— 指针底下的刻度
   * 确实换了，这是正确行为，不是需要抑制的抖动。
   */
  const handleRailScroll = useCallback(() => {
    const rail = railRef.current;
    if (rail) {
      setRailScrollTop(rail.scrollTop);
    }
    if (railMode !== "browse" || lastClientYRef.current === null) {
      return;
    }
    const row = syncPointerRow(lastClientYRef.current);
    if (row === undefined) {
      return;
    }
    const localIndex = Math.round(row);
    if (localIndex >= 0 && localIndex < markItems.length) {
      const globalIndex = markWindow.start + localIndex;
      hoverIndexRef.current = globalIndex;
      if (cardVisibleRef.current && globalIndex !== cardIndexRef.current) {
        setCardIndex(globalIndex);
      }
    }
  }, [markItems.length, markWindow.start, railMode, syncPointerRow]);

  /** 自动跟随当前轮：只在 `follow` 且不在跳转中时执行。 */
  useEffect(() => {
    const rail = railRef.current;
    if (!rail || railMode !== "follow" || isJumping) {
      return;
    }
    if (activeLocal < 0 || activeLocal >= markItems.length) {
      return;
    }
    const target = resolveTickCenter(activeLocal, rowHeight);
    const viewTop = rail.scrollTop;
    const viewBottom = viewTop + rail.clientHeight;
    if (
      target >= viewTop + rowHeight / 2 &&
      target <= viewBottom - rowHeight / 2
    ) {
      return;
    }
    const maxScroll = Math.max(0, rail.scrollHeight - rail.clientHeight);
    const desired = clamp(
      target - rail.clientHeight / 2,
      0,
      maxScroll
    );
    const first = !didInitialScrollRef.current;
    didInitialScrollRef.current = true;
    rail.scrollTo({
      top: desired,
      behavior: first || reducedMotion ? "auto" : "smooth",
    });
    setRailScrollTop(desired);
  }, [
    activeLocal,
    railMode,
    isJumping,
    rowHeight,
    reducedMotion,
    markItems.length,
  ]);

  // 量组件高度与轨道在组件内的偏移：卡片夹边以**组件**为界，不是轨道。
  useLayoutEffect(() => {
    const stage = stageRef.current;
    const rail = railRef.current;
    if (!stage || !rail) {
      return;
    }
    const sync = () => {
      const stageRect = stage.getBoundingClientRect();
      const railRect = rail.getBoundingClientRect();
      setStageHeight(stageRect.height);
      setRailOffsetY(railRect.top - stageRect.top);
    };
    sync();
    if (typeof ResizeObserver === "undefined") {
      return;
    }
    const observer = new ResizeObserver(sync);
    observer.observe(stage);
    observer.observe(rail);
    return () => observer.disconnect();
    // 会话首帧没有刻度时组件直接返回 null，这里必须在刻度出现后重跑一次。
  }, [markItems.length]);

  /**
   * 全局监听：Esc 关卡片；轨道与卡片外 tap 关闭。
   *
   * 用 `AbortController` 统一挂载/卸载，避免散落的 removeEventListener。
   */
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;

    window.addEventListener(
      "keydown",
      (event) => {
        if (event.key === "Escape" && cardVisibleRef.current) {
          dismissCard();
        }
      },
      { signal }
    );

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
        }
        if (
          !cardVisibleRef.current ||
          pointerCanceledRef.current ||
          event.pointerType !== "touch"
        ) {
          return;
        }
        const target = event.target as Node | null;
        const rail = railRef.current;
        if (!rail || !target) {
          return;
        }
        const insideRail = rail.contains(target);
        const insideCard = (target as HTMLElement).closest?.(
          "[data-turn-navigator-card]"
        );
        if (!insideRail && !insideCard) {
          dismissCard();
        }
      },
      { signal }
    );

    return () => controller.abort();
  }, [dismissCard]);

  const handleTickClick = useCallback(
    (event: ReactMouseEvent<HTMLAnchorElement>, index: number) => {
      const pointerType = pointerTypeRef.current;
      /**
       * 只丢弃触屏后补发的 **mouse** 事件。
       *
       * ⚠️ 不能无条件按时间判断：tap 自己的 click 也在 pointerup 后立刻触发，
       * 无条件丢弃会把「第一次 tap」一起吞掉。
       */
      if (
        pointerType === "mouse" &&
        performance.now() - touchUpAtRef.current < TOUCH_MOUSE_IGNORE_MS
      ) {
        return;
      }
      // 修饰键 / 非左键交给浏览器，保留「新标签打开」。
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
      // 触屏第一次 tap 只预览，第二次才跳转。
      if (pointerType === "touch" && cardIndexRef.current !== index) {
        openCard(index);
        return;
      }
      onJump(index);
      // 键盘 / 辅助技术没有「停留」概念，激活后立即收起（D5 不适用）。
      // `detail === 0` 是键盘激活的标志，比 pointerType 可靠。
      if (event.detail === 0) {
        dismissCard();
      }
    },
    [dismissCard, onJump, openCard]
  );

  const handleTickFocus = useCallback(
    (event: ReactFocusEvent<HTMLAnchorElement>, index: number) => {
      if (!event.currentTarget.matches(":focus-visible")) {
        return;
      }
      setRailMode("browse");
      setInstant(true);
      setCardIndex(index);
      setCardVisible(true);
    },
    []
  );

  /** ↑↓ 在刻度间移动焦点，Home / End 跳首尾，到头即停。 */
  const handleRailKeyDown = useCallback(
    (event: ReactKeyboardEvent<HTMLDivElement>) => {
      if (event.key === "Enter" || event.key === " ") {
        // 键盘在滚动容器内按 Enter：直接跳转，不做平滑滚动。
        const anchor = (event.target as HTMLElement).closest<HTMLAnchorElement>(
          "[data-tick]"
        );
        const ticks = Array.from(
          railRef.current?.querySelectorAll<HTMLElement>("[data-tick]") ?? []
        );
        const index = anchor ? ticks.indexOf(anchor) : -1;
        if (index < 0) {
          return;
        }
        event.preventDefault();
        onJump(markWindow.start + index);
        dismissCard();
        return;
      }
      const ticks = Array.from(
        railRef.current?.querySelectorAll<HTMLElement>("[data-tick]") ?? []
      );
      const current = ticks.indexOf(event.target as HTMLElement);
      if (current < 0) {
        return;
      }
      let next = current;
      switch (event.key) {
        case "ArrowDown":
          next = Math.min(ticks.length - 1, current + 1);
          break;
        case "ArrowUp":
          next = Math.max(0, current - 1);
          break;
        case "Home":
          next = 0;
          break;
        case "End":
          next = ticks.length - 1;
          break;
        default:
          return;
      }
      event.preventDefault();
      setInstant(true);
      ticks[next]?.focus();
    },
    [dismissCard, markWindow.start, onJump]
  );

  /**
   * 焦点离开轨道：退出键盘瞬时模式。
   *
   * 卡片由指针或 Esc 关闭，这里不主动关 —— 焦点可能只是移到卡片上。
   */
  const handleRailBlur = useCallback(
    (event: ReactFocusEvent<HTMLDivElement>) => {
      if (railRef.current?.contains(event.relatedTarget as Node | null)) {
        return;
      }
      setInstant(false);
    },
    []
  );

  if (markItems.length === 0) {
    return null;
  }

  const localCardIndex =
    cardIndex === undefined ? undefined : cardIndex - markWindow.start;
  const cardItem =
    localCardIndex !== undefined &&
    localCardIndex >= 0 &&
    localCardIndex < markItems.length
      ? markItems[localCardIndex]
      : undefined;

  return (
    <div ref={stageRef} className="pointer-events-none absolute inset-0">
      {/*
        卡片舞台：铺满组件，卡片按「刻度中心」绝对定位。
        卡片不能放进轨道滚动容器 —— `overflow-y: auto` 会把横向也变成 auto，
        260px 的卡片会被裁掉。
      */}
      <div className="pointer-events-none absolute inset-0 z-20">
        {cardItem !== undefined && cardIndex !== undefined ? (
          <NavigatorCard
            item={cardItem}
            index={cardIndex}
            centerY={toContainerY(
              resolveTickCenter(localCardIndex ?? 0, rowHeight),
              railScrollTop
            )}
            railOffsetY={railOffsetY}
            stageHeight={stageHeight}
            visible={cardVisible}
            instant={instant}
            snap={cardSnap}
            reducedMotion={reducedMotion}
            onPointerEnter={enterCard}
            onPointerLeave={leaveCard}
            onActivate={() => {
              onJump(cardIndex);
            }}
          />
        ) : null}
      </div>

      <div
        ref={railRef}
        role="presentation"
        onPointerEnter={enterBrowse}
        onPointerLeave={leaveBrowse}
        onPointerMove={handlePointerMove}
        onScroll={handleRailScroll}
        onKeyDown={handleRailKeyDown}
        onBlur={handleRailBlur}
        style={{
          paddingTop: TICK_RAIL_PAD_PX,
          paddingBottom: TICK_RAIL_PAD_PX,
        }}
        className="pointer-events-auto absolute right-0 top-1/2 flex max-h-[calc(100%-2rem)] w-9 -translate-y-1/2 flex-col items-end justify-start overflow-y-auto"
      >
        {markItems.map((item, offset) => {
          const index = markWindow.start + offset;
          const scale = resolveTickScale(offset, pointerRow, activeLocal);
          const isCurrent = index === activeIndex;
          const isLit =
            pointerRow !== undefined && Math.round(pointerRow) === offset;
          return (
            <a
              key={item.key}
              data-tick
              href={`#turn-${index + 1}`}
              aria-current={isCurrent ? "location" : undefined}
              aria-describedby={`turn-nav-desc-${index}`}
              style={{ height: rowHeight }}
              onPointerDown={(event) => {
                pointerTypeRef.current = event.pointerType;
              }}
              onClick={(event) => handleTickClick(event, index)}
              onFocus={(event) => handleTickFocus(event, index)}
              className="flex w-9 shrink-0 items-center justify-end rounded-sm [-webkit-tap-highlight-color:transparent] focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-[var(--chat-accent)]"
            >
              <span className="sr-only">{item.userPreview}</span>
              <span
                aria-hidden="true"
                className={cn(
                  "block h-0.5 w-6 origin-right rounded-full",
                  isCurrent
                    ? "bg-[var(--chat-accent)]"
                    : isLit
                      ? "bg-[var(--chat-text)]"
                      : "bg-[var(--chat-text-soft)]"
                )}
                style={{
                  transform: `scaleX(${scale})`,
                  transition:
                    instant || reducedMotion
                      ? "none"
                      : `transform 160ms ${TICK_EASE}`,
                }}
              />
            </a>
          );
        })}
      </div>

      {/* 屏幕阅读器用：与卡片展示的内容一致。 */}
      <div hidden>
        {markItems.map((item, offset) => (
          <span key={item.key} id={`turn-nav-desc-${markWindow.start + offset}`}>
            {item.assistantPreview}
          </span>
        ))}
      </div>
    </div>
  );
};
