import { useVirtualizer } from "@tanstack/react-virtual";
import type { ReactNode } from "react";
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";

import {
  DEFAULT_ROW_HEIGHT_ESTIMATE_PX,
  TimelineRowHeightCache,
} from "@/lib/timelineRowHeightCache";
import { resolveTurnJumpMode } from "@/lib/conversationNavigator";
import { DURATION, EASE_OUT_CSS } from "@/lib/motion";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";

/**
 * 视口外预渲染的行数。轮次行高通常数百 px，3 行已覆盖一屏以上
 * 的滚动余量；8 行时切换会话首帧要多挂 5 轮 Markdown/工具卡/
 * 智能界面同步渲染，正是高亮动画被堵的主因之一。向上滚动时
 * virtualizer 随滚动位置补挂，3 行余量下不空白。
 */
const ROW_OVERSCAN = 3;

/**
 * 切换会话首帧只渲染的尾部轮次数（虚拟行部分，常驻尾部 2 轮
 * 不在此列）。其余虚拟行等 idle 再补挂：首帧滚动位置还是旧
 * 会话的，窗口可能落在中段，先挂中段再跳到底部等于白挂一遍。
 */
const STAGED_TAIL_ROWS = 4;

/**
 * 上一次完成揭示的会话 key（模块级，跨组件卸载保留）。
 *
 * 真实切换路径里数据是异步到的：投影未就绪时上层渲染空分支、
 * 本组件根本不挂载；轮次到达那一刻组件全新挂载，若门控状态
 * 以当前 sessionKey 初始化，门控永远不 engage，智能界面在
 * 可见状态下逐个编译长高——正是实机屏闪而探针（同步换
 * sessionKey）测不出的原因。记住上次揭示的会话后：新会话
 * 首挂即门控，同会话重挂（流式空档等）不门控。
 */
let lastRevealedSessionKey: string | null = null;

/**
 * 收敛判定以总轮次（含常驻尾轮）为准：旧门控用 items.length>0，
 * ≤2 轮会话虚拟行恒空、门控永不 engage，常驻尾轮界面可见编译
 * 长高——实机 #2/#3 必闪真因。
 */
export function shouldConvergeSession(
  revealedSessionKey: string | null,
  sessionKey: string,
  totalCount: number
): boolean {
  return totalCount > 0 && revealedSessionKey !== sessionKey;
}

/** 冻结锚点：首帧按等高占位算出的底部位置，收敛期 scrollTop 钉死于此。 */
export function frozenBottomScrollTop(scrollHeight: number, clientHeight: number): number {
  return Math.max(0, scrollHeight - clientHeight);
}

/**
 * 布局期锚底判定：收敛中且无编译占位（纯文本/缓存视图全就绪）
 * 时，绘制前直接锚底，首帧即底部。旧路径等 effect+rAF 才冻结
 * 锚点，纯文本会话先画一帧顶部再跳底部（实机 #1 延迟锚底）。
 * 有占位时不追底：界面长高追赶会顶走上方回复，走冻结锚点。
 */
export function shouldAnchorBottomOnLayout(input: {
  converging: boolean;
  revealed: boolean;
  placeholderCount: number;
}): boolean {
  return input.converging && !input.revealed && input.placeholderCount === 0;
}

/** 分片渲染时虚拟行的起始下标：只挂最后 STAGED_TAIL_ROWS 行。 */
export function stagedTailStartIndex(count: number): number {
  return Math.max(0, count - STAGED_TAIL_ROWS);
}

export function virtualRowOffset(start: number, scrollMargin: number): number {
  return start - scrollMargin;
}

/**
 * 是否是“在顶部前面插入了一页更早记录”。
 *
 * 只有这种变化需要补偿滚动位置；追加新轮次或流式正文增长不能动用户视口。
 */
export function shouldPreserveScrollOnPrepend(
  previousFirstKey: string,
  nextFirstKey: string,
  previousCount: number,
  nextCount: number,
  previousFirstStillPresent: boolean
): boolean {
  return Boolean(
    previousFirstKey &&
      nextFirstKey &&
      previousFirstStillPresent &&
      previousFirstKey !== nextFirstKey &&
      previousCount > 0 &&
      nextCount > previousCount
  );
}

export function anchoredScrollTop(
  previousScrollTop: number,
  previousScrollHeight: number,
  nextScrollHeight: number
): number {
  return previousScrollTop + Math.max(0, nextScrollHeight - previousScrollHeight);
}

/**
 * 用 virtualizer 的位置数据（start/size）算视口顶部第一可见行，
 * 不量 DOM：滚动帧零 querySelectorAll / getBoundingClientRect。
 * rows.start 已含 scrollMargin：行在内容中的 Y 就是 start，
 * 视口顶的内容 Y 是 scrollTop，两者直接可比（headerHeight 仅作口径说明）。
 */
export function firstVisibleVirtualRow(
  rows: readonly { index: number; start: number; size: number }[],
  scrollTop: number,
  headerHeight: number
): { index: number; /** 行顶相对视口顶偏移（px，可为负） */ top: number } | null {
  void headerHeight;
  const viewportTop = scrollTop;
  let found: { index: number; top: number } | null = null;
  for (const row of rows) {
    if (row.start + row.size <= viewportTop) {
      continue;
    }
    if (found === null || row.index < found.index) {
      found = { index: row.index, top: row.start - viewportTop };
    }
  }
  return found;
}

/** 在已挂载的虚拟行里选出视口顶部真正可见的第一行。 */
export function firstVisibleRowIndex(
  rows: readonly { index: number; bottom: number }[],
  viewportTop: number
): number | null {
  let found: number | null = null;
  for (const row of rows) {
    if (row.bottom <= viewportTop) {
      continue;
    }
    if (found === null || row.index < found) {
      found = row.index;
    }
  }
  return found;
}

/**
 * 把被插入内容顶走的锚点行逐帧拉回原来的视口位置。
 *
 * 只靠 `scrollToIndex` 不行：它按“已测量高度 + 默认估算高度”算偏移，
 * 而刚补进来的一页行还没被测量过，估算误差会让视口整体偏移（实测约 280px）。
 * 这里先用 `scrollToIndex` 把锚点行拉进虚拟窗口，再用真实 DOM 位置校正。
 */
function settlePrependAnchor<T>(
  element: HTMLDivElement,
  items: readonly T[],
  getKey: (item: T) => string,
  scrollToIndex: (index: number) => void,
  anchorKey: string,
  anchorTop: number,
  onStable?: () => void,
  attempts = 12
): void {
  const containerTop = element.getBoundingClientRect().top;
  let left = attempts;
  let cancelled = false;
  // 用户在校正期间主动滚动/触摸：立刻让位，不和用户抢滚动位置。
  const cancel = () => {
    cancelled = true;
    cleanup();
  };
  const cleanup = () => {
    element.removeEventListener("wheel", cancel);
    element.removeEventListener("touchstart", cancel);
    element.removeEventListener("pointerdown", cancel);
  };
  element.addEventListener("wheel", cancel, { passive: true });
  element.addEventListener("touchstart", cancel, { passive: true });
  element.addEventListener("pointerdown", cancel);
  const settle = () => {
    if (cancelled) {
      return;
    }
    const index = items.findIndex((item) => getKey(item) === anchorKey);
    if (index < 0) {
      cleanup();
      return;
    }
    const node = element.querySelector<HTMLElement>(`[data-index="${index}"]`);
    if (!node) {
      scrollToIndex(index);
    } else {
      const delta = node.getBoundingClientRect().top - containerTop - anchorTop;
      if (Math.abs(delta) < 1) {
        cleanup();
        onStable?.();
        return;
      }
      element.scrollTop += delta;
      onStable?.();
    }
    if (--left > 0) {
      requestAnimationFrame(settle);
    } else {
      cleanup();
    }
  };
  requestAnimationFrame(settle);
}

export function deliverViewerReady(
  onReady: ((api: { scrollToIndex: (index: number) => void }) => void) | undefined,
  scrollToIndex: (index: number) => void
): boolean {
  if (!onReady) {
    return false;
  }
  onReady({ scrollToIndex });
  return true;
}

/** tanstack 默认测量的竖向复刻：优先 ResizeObserver entry（不触发同步布局）。 */
function measureRowHeight(
  element: Element,
  entry: ResizeObserverEntry | undefined
): number {
  const boxSize = entry?.borderBoxSize?.[0];
  if (boxSize) {
    return Math.round(boxSize.blockSize);
  }
  return Math.round(element.getBoundingClientRect().height);
}

/** 虚拟行的位置信息，供外部（如导航轨）在不依赖 DOM 的情况下定位轮次。 */
export interface VirtualTurnPosition {
  /** 该行在 `items` 中的下标。 */
  index: number;
  /** 相对滚动内容顶部的起始偏移（px）。 */
  start: number;
  /** 行高（px）。 */
  size: number;
}

/**
 * 最新一轮常驻在虚拟列表尾部，不随“运行中 → 已完成”改变父节点。
 *
 * 智能界面在收尾时只改变块状态；如果同一轮从 liveTail 搬进虚拟列表，
 * React 会卸载并重建整棵界面，造成整块闪回占位。虚拟列表只负责历史轮次。
 */
export function partitionResidentTail<T>(
  turns: readonly T[]
): { virtualTurns: readonly T[]; residentTurns: readonly T[] } {
  // 保留最近 2 轮常驻：发新消息时上一轮仍在常驻区，不换父节点，
  // 智能界面不重挂、表单状态不丢；再往前才进虚拟列表。
  const residentCount = Math.min(2, turns.length);
  return {
    virtualTurns: turns.slice(0, turns.length - residentCount),
    residentTurns: turns.slice(turns.length - residentCount),
  };
}

export interface VirtualizedTurnListProps<T> {
  /** 参与虚拟化的行（**不含**流式中的最后一轮）。 */
  items: readonly T[];
  /** 行的稳定 key；必须跨渲染稳定，否则测高缓存与滚动位置都会错乱。 */
  getItemKey: (item: T) => string;
  /** 渲染单行。行会被卸载 / 重挂，组件内 state 不保证保留。 */
  renderItem: (item: T) => ReactNode;
  /** 不参与虚拟化、常驻挂载的尾部内容（流式中的最后一轮）。 */
  liveTail?: ReactNode;
  /** 会话标识：切换时重置测高缓存（rowId 在不同会话间会重复）。 */
  sessionKey: string;
  /** 列表上方的非虚拟内容（「加载更早记录」等），其高度参与滚动偏移换算。 */
  headerSlot?: ReactNode;
  /**
   * 虚拟行位置变化的回调。
   *
   * 虚拟化后离屏行**没有 DOM**，导航轨不能再靠 `querySelectorAll` 量锚点位置，
   * 必须消费这里给出的 `start` / `size` 才能算出活跃项与跳转目标。
   */
  onVirtualItemsChange?: (
    positions: readonly VirtualTurnPosition[],
    totalSize: number
  ) => void;
  /**
   * 拿到「滚到第 N 行」的句柄。
   *
   * 虚拟列表外的组件（导航轨）不能自己 `scrollIntoView` —— 目标行可能没挂载，
   * 必须让 virtualizer 先把它纳入窗口再滚。
   */
  onReady?: (api: { scrollToIndex: (index: number) => void }) => void;
  /**
   * 是否需要为「顶部插入更早记录」持续采集滚动锚点。
   * 没有更早记录时关掉：滚动帧不再 querySelectorAll + 逐行量 rect，
   * 锚点采集是纯浪费。默认开，保持旧行为。
   */
  preservePrependAnchor?: boolean;
  dataReady?: boolean;
  /** 总轮次（含常驻尾轮）：收敛 engage 依据。 */
  totalCount?: number;
}

/**
 * 会话时间线的虚拟滚动容器。
 *
 * 移植自 ZCode `v4/ConversationTimeline.tsx` 的核心结构，按本项目条件简化：
 *
 * - **流式中的最后一轮不进虚拟列表**（`liveTail`）。这一轮高度持续增长，
 *   放进虚拟列表会让 virtualizer 每帧 remeasure + 调整滚动位置，是流式卡顿的主因。
 * - **动态测高 + 稳定 key 缓存**：行卸载重挂后仍用上次真实高度，避免滚动条跳动。
 * - 只负责「把 N 行里可见的几行摆到位」，滚动跟随 / 吸底仍由外层
 *   `use-stick-to-bottom` 负责 —— 两者通过同一个滚动容器协作。
 *
 * ⚠️ 必须挂在 `StickToBottom.Content` 的内容 div **内部**（它才是被
 * ResizeObserver 观测、并持有 `overflow:auto` 的元素），不要自己再套滚动容器。
 */
export function VirtualizedTurnList<T>({
  items,
  getItemKey,
  renderItem,
  liveTail,
  sessionKey,
  headerSlot,
  onVirtualItemsChange,
  onReady,
  preservePrependAnchor = true,
  dataReady = true,
  totalCount,
}: VirtualizedTurnListProps<T>) {
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const reduceMotion = usePrefersReducedMotion();
  const jumpFadeRef = useRef<Animation | null>(null);
  const headerSlotRef = useRef<HTMLDivElement | null>(null);
  const liveTailRef = useRef<HTMLDivElement | null>(null);
  const [headerHeight, setHeaderHeight] = useState(0);
  const heightCacheRef = useRef(new TimelineRowHeightCache(4000, 'cute:row-heights:v1'));
  const itemsRef = useRef(items);
  itemsRef.current = items;
  // 调用方常传内联 getItemKey；用 ref 隔离它，避免测量回调链每次渲染都重建。
  // 身份键语义变化不在本组件监听范围内，需要整表重算时请切换 sessionKey。
  const getItemKeyRef = useRef(getItemKey);
  getItemKeyRef.current = getItemKey;

  /**
   * 滚动容器：`StickToBottom.Content` 的结构固定为「滚动 div > 内容 div」，
   * 本组件挂在内容 div 里，所以滚动 div 就是 `scrollRef` 的**祖父**。
   *
   * ⚠️ 不能用 `overflow-y` 样式来判定：滚动 div 的 `overflow: auto` 是
   * `StickToBottom` 在 layout effect 里**命令式**写上去的，本组件的 layout effect
   * 可能先于它执行，此刻读到的是 `visible`，于是错误地解析到内容 div ——
   * 视口高度等于内容高度，虚拟窗口退化成全量渲染。
   *
   * 结构约定由 `ai-elements/conversation.tsx` 保证，两边改动需同步。
   */
  const [scrollElement, setScrollElement] = useState<HTMLDivElement | null>(null);
  const scrollMetricsRef = useRef<{
    firstKey: string;
    count: number;
    scrollTop: number;
    scrollHeight: number;
    /** 视口顶部第一条可见行的 key；没有 DOM 时为 null。 */
    visibleKey: string | null;
    /** 该行相对滚动容器顶部的偏移（px）。 */
    visibleTop: number | null;
  } | null>(null);

  /**
   * `getScrollElement` 必须是**引用稳定**的函数：tanstack 用它判断是否要重新
   * 绑定滚动监听与 ResizeObserver。每次渲染新建箭头函数会让它反复重绑，
   * 测量结果始终停留在「首帧未就绪」，表现为虚拟化完全不生效（全量渲染）。
   */
  const scrollElementRef = useRef<HTMLDivElement | null>(null);
  const getScrollElement = useCallback(() => scrollElementRef.current, []);

  /**
   * 分片释放标记：已释放分片的 sessionKey。切换会话后新 key
   * 未释放 → 首帧只挂尾部几轮（派生判断，首帧即生效，不等
   * effect）；idle 时释放补挂其余行，用户先滚动则立即释放。
   * 同会话追加/前插更早记录不重新分片（key 已释放）。
   */
  const [stagedReleasedSessionKey, setStagedReleasedSessionKey] = useState<
    string | null
  >(null);
  const staged =
    stagedReleasedSessionKey !== sessionKey &&
    items.length > STAGED_TAIL_ROWS;
  useEffect(() => {
    if (!staged) {
      return;
    }
    let cancelled = false;
    const release = () => {
      if (!cancelled) {
        setStagedReleasedSessionKey(sessionKey);
      }
    };
    // 用户主动滚动/触摸：立刻补挂，不让历史区空白等 idle。
    const element = scrollElementRef.current;
    const releaseOnInteract = () => release();
    element?.addEventListener("wheel", releaseOnInteract, {
      passive: true,
    });
    element?.addEventListener("touchstart", releaseOnInteract, {
      passive: true,
    });
    element?.addEventListener("pointerdown", releaseOnInteract);
    let idleId: number | null = null;
    let timer: ReturnType<typeof setTimeout> | null = null;
    const requestIdle = (
      window as Window & {
        requestIdleCallback?: (
          callback: () => void,
          options?: { timeout: number }
        ) => number;
        cancelIdleCallback?: (id: number) => void;
      }
    ).requestIdleCallback;
    if (typeof requestIdle === "function") {
      idleId = requestIdle(release, { timeout: 300 });
    } else {
      timer = setTimeout(release, 50);
    }
    return () => {
      cancelled = true;
      element?.removeEventListener("wheel", releaseOnInteract);
      element?.removeEventListener("touchstart", releaseOnInteract);
      element?.removeEventListener("pointerdown", releaseOnInteract);
      if (idleId !== null) {
        (
          window as Window & {
            cancelIdleCallback?: (id: number) => void;
          }
        ).cancelIdleCallback?.(idleId);
      }
      if (timer !== null) {
        clearTimeout(timer);
      }
    };
  }, [sessionKey, staged]);


  /**
   * 揭示门控（屏闪根治）：切会话后尾屏先隐藏挂载，期间每帧 instant
   * 锚定底部（虚拟窗口落在尾行、尾行智能界面先编译），等分片释放、
   * 编译占位消失、总高连续 6 帧不变且已贴底，再一次性显示。
   * 显示后进入收敛期：贴底保持 instant 直到总高再稳 6 帧，防弹簧
   * 追赶把后续测高修正放大成可见跳动。等待期空白（无骨架无文案），
   * 5000ms 硬超时兜底防卡死（编译串行多块可超 1200ms，旧上限
   * 会在编译中途揭示、闪照旧）；用户主动交互立即揭示。
   * 门控以模块级 lastRevealedSessionKey 为准：异步数据到达时
   * 组件全新挂载也 engage，同会话重挂不 engage。
   */
  const [revealedSessionKey, setRevealedSessionKey] = useState(
    lastRevealedSessionKey
  );
  const converging = shouldConvergeSession(
    revealedSessionKey,
    sessionKey,
    totalCount ?? items.length
  );
  const stagedRef = useRef(staged);
  stagedRef.current = staged;
  const dataReadyRef = useRef(dataReady);
  dataReadyRef.current = dataReady;
  // 已揭示会话记 ref：揭示后 gated 翻 false 不能触发 effect 清理，
  // 否则收敛期 instant 锚定在揭示瞬间就被取消（探针实测尾行被弹簧顶走）。
  const revealedRef = useRef(lastRevealedSessionKey);
  const hasContent = (totalCount ?? items.length) > 0;
  const totalCountRef = useRef(totalCount ?? items.length);
  totalCountRef.current = totalCount ?? items.length;
  useEffect(() => {
    if (revealedRef.current === sessionKey || totalCountRef.current === 0) return;
    window.dispatchEvent(new CustomEvent("cute:session-converging", { detail: true }));
    let cancelled = false;
    let raf = 0;
    let stableFrames = 0;
    let lastHeight = -1;
    let revealed = false;
    let frozenScrollTop: number | null = null;
    const startedAt = performance.now();
    const finishConverging = () => {
      window.dispatchEvent(new CustomEvent("cute:session-converging", { detail: false }));
    };
    const anchorBottomOnce = () => {
      const scroller = scrollElementRef.current;
      if (scroller) scroller.scrollTop = frozenBottomScrollTop(scroller.scrollHeight, scroller.clientHeight);
    };
    const reveal = (anchor = true) => {
      if (revealed) return;
      revealed = true;
      revealedRef.current = sessionKey;
      lastRevealedSessionKey = sessionKey;
      stableFrames = 0;
      lastHeight = -1;
      setRevealedSessionKey(sessionKey);
      if (anchor) anchorBottomOnce();
    };
    const timeout = setTimeout(() => reveal(true), 5000);
    // 编译串行且块间有空档：占位/总高稳定都可能只是空档。DOM 静默
    // 300ms 才算尾屏真收敛（探针实测块间空档达 267ms）。
    let lastMutationAt = performance.now();
    const observer = typeof MutationObserver !== "undefined" && scrollRef.current
      ? new MutationObserver(() => { lastMutationAt = performance.now(); })
      : null;
    observer?.observe(scrollRef.current!, {
      childList: true, subtree: true, attributes: true,
      attributeFilter: ["style", "class"],
    });
    const element = scrollElementRef.current;
    const onInteract = () => {
      // 用户接管滚动：立即揭示并结束收敛锚定，不与用户抢滚动位置。
      reveal(false);
      cancelled = true;
      finishConverging();
    };
    element?.addEventListener("wheel", onInteract, { passive: true });
    element?.addEventListener("touchstart", onInteract, { passive: true });
    // 拖滚动条同样是用户接管：布局锚底不能与之抢位置。
    element?.addEventListener("pointerdown", onInteract);
    const tick = () => {
      if (cancelled) return;
      const scroller = scrollElementRef.current;
      const root = scrollRef.current;
      if (scroller && !revealed) {
        // 冻结锚底：首帧占位撑高后钉死 scrollTop，界面长高不追赶、
        // 不顶走视口内上方回复；就绪后 reveal 一次性锚底。
        if (frozenScrollTop === null) {
          frozenScrollTop = frozenBottomScrollTop(scroller.scrollHeight, scroller.clientHeight);
        }
        if (Math.abs(scroller.scrollTop - frozenScrollTop) > 1) {
          scroller.scrollTop = frozenScrollTop;
        }
      }
      const placeholders = root?.querySelectorAll("[data-cute-height-reserve],[data-cute-pending]").length ?? 0;
      // 图片无高度预留、字体晚到都会在揭示后二次撑高：未就绪不算收敛。
      const pendingImages = root
        ? Array.from(root.querySelectorAll("img")).some((img) => !img.complete)
        : false;
      const fontsPending =
        typeof document !== "undefined" &&
        document.fonts !== undefined &&
        document.fonts.status !== "loaded";
      const height = scroller?.scrollHeight ?? 0;
      const settled =
        dataReadyRef.current && !stagedRef.current && placeholders === 0 && !pendingImages &&
        !fontsPending && height === lastHeight && height > 0;
      stableFrames = settled ? stableFrames + 1 : 0;
      lastHeight = height;
      const elapsed = performance.now() - startedAt;
      const quietMs = performance.now() - lastMutationAt;
      if (!revealed && stableFrames >= 10 && elapsed >= 700 && quietMs >= 600) reveal(true);
      else if (
        revealed &&
        ((stableFrames >= 10 && quietMs >= 600) || elapsed >= 4000)
      ) {
        finishConverging();
        return;
      }
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => {
      cancelled = true;
      observer?.disconnect();
      clearTimeout(timeout);
      cancelAnimationFrame(raf);
      element?.removeEventListener("wheel", onInteract);
      element?.removeEventListener("touchstart", onInteract);
      element?.removeEventListener("pointerdown", onInteract);
      finishConverging();
    };
    // staged 经 ref 读取：分片释放不重跑门控、不误发收敛结束。
    // hasItems 入依赖：数据晚于 sessionKey 到达（真实异步路径）
    // 时 effect 必须在轮次出现那一刻启动门控，否则永不 engage。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sessionKey, hasContent]);

  useLayoutEffect(() => {
    const header = headerSlotRef.current;
    if (!header) {
      setHeaderHeight(0);
      return;
    }
    const update = () => {
      const next = header.getBoundingClientRect().height;
      // 同值不 setState：ResizeObserver 高频回调不拖整表重渲染。
      setHeaderHeight((previous) =>
        Math.abs(previous - next) < 0.5 ? previous : next
      );
    };
    update();
    if (typeof ResizeObserver === "undefined") {
      return;
    }
    const observer = new ResizeObserver(update);
    observer.observe(header);
    return () => observer.disconnect();
  }, [headerSlot]);

  useLayoutEffect(() => {
    const contentDiv = scrollRef.current?.parentElement ?? null;
    const scrollDiv = contentDiv?.parentElement ?? null;
    const resolved = scrollDiv instanceof HTMLDivElement ? scrollDiv : null;
    if (!resolved && import.meta.env.DEV) {
      // 结构约定被打破时虚拟化会静默退化为全量渲染，表现为长会话卡顿 —— 必须立刻暴露。
      console.warn(
        "VirtualizedTurnList: 未找到祖父滚动容器，已退化为全量渲染；请检查 ai-elements/conversation.tsx 的结构约定。"
      );
    }
    scrollElementRef.current = resolved;
    setScrollElement(resolved);
  }, []);

  // 布局期锚底（纯文本首帧即底部）：收敛中且无编译占位时，每次
  // 渲染在绘制前把 scrollTop 钉到底部——虚拟测高修正、分片释放
  // 改总高都在同一帧内被吸收，用户看不到顶部帧与延迟跳底。
  // 有占位（界面编译中）不追底，交给冻结锚点防顶走上方回复；
  // 用户交互后 revealedRef 置位，本锚定自动停，不抢滚动。
  useLayoutEffect(() => {
    if (!converging || revealedRef.current === sessionKey) return;
    const scroller = scrollElementRef.current;
    const root = scrollRef.current;
    if (!scroller || !root) return;
    const placeholderCount = root.querySelectorAll(
      "[data-cute-height-reserve],[data-cute-pending]"
    ).length;
    if (
      shouldAnchorBottomOnLayout({
        converging,
        revealed: revealedRef.current === sessionKey,
        placeholderCount,
      })
    ) {
      scroller.scrollTop = frozenBottomScrollTop(
        scroller.scrollHeight,
        scroller.clientHeight
      );
    }
  });

  // 切会话不清测高缓存：行 key 已带 session 前缀不碰撞，清了首帧全回估算高，
  // 逐行实测修正坐标正是切换屏闪主因之一。持久化缓存跨刷新保留真实行高。

  // 常驻轮测高：子节点带 data-resident-turn-key，高度写入与虚拟行
  // 同一份缓存；该轮之后搬进虚拟列表时 estimate 直接命中真实高度。
  useEffect(() => {
    const container = liveTailRef.current;
    if (!container || typeof ResizeObserver === "undefined") {
      return;
    }
    const observer = new ResizeObserver((entries) => {
      for (const entry of entries) {
        const key = (entry.target as HTMLElement).dataset.residentTurnKey;
        if (!key) continue;
        const height = measureRowHeight(entry.target, entry);
        if (height > 0) {
          heightCacheRef.current.set(`${sessionKey}\u0000${key}`, height);
        }
      }
    });
    const observeChildren = () => {
      container
        .querySelectorAll<HTMLElement>("[data-resident-turn-key]")
        .forEach((child) => observer.observe(child));
    };
    observeChildren();
    const mutation = new MutationObserver(observeChildren);
    mutation.observe(container, { childList: true, subtree: false });
    return () => {
      mutation.disconnect();
      observer.disconnect();
    };
  }, [sessionKey]);

  /**
   * 带会话前缀的稳定行 key。
   *
   * 前缀不是装饰：tanstack 内部的 `itemSizeCache` 以 `getItemKey` 的返回值为索引，
   * 且没有公开的重置 API（只有内部 `itemSizeCacheVersion`）。行 key 由调用方提供，
   * 缺 `requestId` 的轮次会退化成空串 —— 跨会话直接命中上一条会话的行高，
   * 同会话内多行还会互相覆盖。加上 `sessionKey` 前缀后，跨会话天然不碰撞。
   */
  const getScopedItemKey = useCallback(
    (item: T) => `${sessionKey}\u0000${getItemKeyRef.current(item)}`,
    [sessionKey]
  );

  const getItemKeyStable = useCallback(
    (index: number) => {
      const item = itemsRef.current[index];
      return item === undefined ? index : getScopedItemKey(item);
    },
    [getScopedItemKey]
  );

  // 测高缓存兜底：行卸载重挂时用上次真实测量代替固定估计。
  const estimateSize = useCallback(
    (index: number) => {
      const item = itemsRef.current[index];
      return heightCacheRef.current.estimate(
        item === undefined ? undefined : getScopedItemKey(item),
        DEFAULT_ROW_HEIGHT_ESTIMATE_PX
      );
    },
    [getScopedItemKey]
  );

  // 动态测高：virtualizer 对窗口内元素挂 ResizeObserver，行变高即回调此处；
  // 同时把真实高度写入以稳定 key 为索引的缓存。
  const measureElement = useCallback(
    (element: Element, entry: ResizeObserverEntry | undefined) => {
      const height = measureRowHeight(element, entry);
      const indexAttr = element.getAttribute("data-index");
      const item =
        indexAttr === null
          ? undefined
          : itemsRef.current[Number(indexAttr)];
      if (item !== undefined) {
        heightCacheRef.current.set(getScopedItemKey(item), height);
      }
      return height;
    },
    [getScopedItemKey]
  );

  const virtualizer = useVirtualizer({
    count: items.length,
    getScrollElement,
    estimateSize,
    overscan: ROW_OVERSCAN,
    getItemKey: getItemKeyStable,
    measureElement,
    scrollMargin: headerHeight,
  });

  /** 把当前视口顶部真实可见行写进 metrics，供下一次 prepend 作为锚点。 */
  const captureLiveScrollMetrics = useCallback(() => {
    const element = scrollElementRef.current;
    const metrics = scrollMetricsRef.current;
    if (!element || !metrics) {
      return;
    }
    // 位置来自 virtualizer 已算好的 start/size，滚动帧不量 DOM。
    const visible = firstVisibleVirtualRow(
      virtualizer.getVirtualItems(),
      element.scrollTop,
      headerHeight
    );
    const visibleItem =
      visible === null ? undefined : itemsRef.current[visible.index];
    metrics.scrollTop = element.scrollTop;
    metrics.scrollHeight = element.scrollHeight;
    metrics.visibleKey =
      visibleItem === undefined ? null : getScopedItemKey(visibleItem);
    metrics.visibleTop = visible === null ? null : visible.top;
  }, [getScopedItemKey, headerHeight, virtualizer]);

  // 用户滚动时持续更新锚点；只在行变化时记录会拿到打开会话那一刻的旧位置。
  useEffect(() => {
    if (!scrollElement || !preservePrependAnchor) {
      return;
    }
    let frame = 0;
    const onScroll = () => {
      if (frame) {
        return;
      }
      frame = requestAnimationFrame(() => {
        frame = 0;
        captureLiveScrollMetrics();
      });
    };
    scrollElement.addEventListener("scroll", onScroll, { passive: true });
    return () => {
      scrollElement.removeEventListener("scroll", onScroll);
      if (frame) {
        cancelAnimationFrame(frame);
      }
    };
  }, [scrollElement, captureLiveScrollMetrics, preservePrependAnchor]);

  /**
   * 顶部加载更早记录时保持视口锚点：先记录上一帧视口顶部真实可见的行，
   * 检测到“首行变了且总数增加”后，用高度差补偿 scrollTop，再把锚点行
   * 逐帧校正回原来的位置。
   *
   * 不这样做时，浏览器只会保持同一个 scrollTop，但新内容插在视口上方，
   * 用户看到的内容会整体往下跳一屏。
   */
  useLayoutEffect(() => {
    const element = scrollElementRef.current;
    if (!element) {
      return;
    }
    const firstKey = items[0] === undefined ? "" : getScopedItemKey(items[0]);
    const previous = scrollMetricsRef.current;
    // 流式每帧 items 都是新数组，但首行与总数不变时不可能是 prepend：
    // 先短路，避免每帧 items.some 全表扫 + 下方 capture 读 scrollHeight
    // 强制同步布局，与 markdown 解析抢同一帧。
    const prependCandidate =
      previous !== null &&
      previous.firstKey !== firstKey &&
      items.length > previous.count;
    if (previous && prependCandidate && shouldPreserveScrollOnPrepend(
      previous.firstKey,
      firstKey,
      previous.count,
      items.length,
      items.some((item) => getScopedItemKey(item) === previous.firstKey)
    )) {
      element.scrollTop = anchoredScrollTop(
        previous.scrollTop,
        previous.scrollHeight,
        element.scrollHeight
      );
      if (previous.visibleKey !== null && previous.visibleTop !== null) {
        settlePrependAnchor(
          element,
          items,
          getScopedItemKey,
          (index) => virtualizer.scrollToIndex(index, { align: "start" }),
          previous.visibleKey,
          previous.visibleTop,
          captureLiveScrollMetrics
        );
      }
    }
    const metrics = scrollMetricsRef.current ?? {
      firstKey: "",
      count: 0,
      scrollTop: 0,
      scrollHeight: 0,
      visibleKey: null,
      visibleTop: null,
    };
    const shapeChanged =
      metrics.firstKey !== firstKey || metrics.count !== items.length;
    metrics.firstKey = firstKey;
    metrics.count = items.length;
    scrollMetricsRef.current = metrics;
    // 锚点指标只在列表形状变化时刷新；用户滚动有独立的 rAF 采集，
    // 流式正文增长（形状不变）不需要每帧读布局。
    if (preservePrependAnchor && shapeChanged) {
      captureLiveScrollMetrics();
    }
  }, [
    items,
    getScopedItemKey,
    scrollElement,
    virtualizer,
    captureLiveScrollMetrics,
    preservePrependAnchor,
  ]);

  const virtualRows = virtualizer.getVirtualItems();
  const totalSize = virtualizer.getTotalSize();
  // 分片期只挂尾部行：容器总高（totalSize）不变，滚动条与吸底
  // 位置不跳；未挂行以估高占位，idle 释放后补挂实测修正。
  const renderedRows = staged
    ? virtualRows.filter(
        (row) => row.index >= stagedTailStartIndex(items.length)
      )
    : virtualRows;

  // 把虚拟行的位置上报给外部（导航轨）。用 ref 读回调，避免它每次渲染变化就重跑 effect。
  const onVirtualItemsChangeRef = useRef(onVirtualItemsChange);
  onVirtualItemsChangeRef.current = onVirtualItemsChange;
  useEffect(() => {
    if (!onVirtualItemsChangeRef.current) return;
    onVirtualItemsChangeRef.current(
      virtualRows.map((row) => ({
        index: row.index,
        start: row.start,
        size: row.size,
      })),
      totalSize
    );
  }, [virtualRows, totalSize]);

  // 对外暴露「滚到第 N 行」。onReady 晚到时也必须重新交付句柄。
  // 轮次导航（动效批6）：近处 smooth 保留空间感，远处瞬移 + 内容
  // 淡入落点（smooth 滚几十屏会逐行挂载虚拟行、又慢又晕）；
  // reduced 一律瞬移、淡入收敛到 reduced 档。
  useEffect(() => {
    deliverViewerReady(onReady, (index) => {
      const element = scrollElementRef.current;
      const targetOffset = virtualizer.getOffsetForIndex(index, "start")?.[0];
      const mode = resolveTurnJumpMode({
        distancePx:
          element && targetOffset !== undefined
            ? targetOffset - element.scrollTop
            : Number.POSITIVE_INFINITY,
        viewportHeightPx: element?.clientHeight ?? 0,
        reduceMotion,
      });
      if (mode === "smooth") {
        virtualizer.scrollToIndex(index, { align: "start", behavior: "smooth" });
        return;
      }
      virtualizer.scrollToIndex(index, { align: "start", behavior: "auto" });
      const content = scrollRef.current;
      if (content && typeof content.animate === "function") {
        jumpFadeRef.current?.cancel();
        jumpFadeRef.current = content.animate(
          [{ opacity: 0.35 }, { opacity: 1 }],
          {
            duration:
              (reduceMotion ? DURATION.reduced : DURATION.base) * 1000,
            easing: EASE_OUT_CSS,
          }
        );
      }
    });
  }, [onReady, reduceMotion, virtualizer]);

  /**
   * 还没拿到滚动容器时（首帧、SSR、无 DOM 环境）**全量渲染**。
   *
   * 虚拟窗口依赖真实滚动元素测量视口高度；拿不到就只能得到空列表 —— 那会让首屏
   * 与静态渲染直接白屏。全量渲染只是暂时多挂几行，下一帧拿到容器后自动收敛。
   */
  const virtualizable = scrollElement !== null;

  return (
    <div ref={scrollRef} data-virtualized-turns="true" data-session-converging={converging || undefined}>
      {headerSlot ? (
        <div ref={headerSlotRef} data-virtualized-header-slot="true">
          {headerSlot}
        </div>
      ) : null}

      {virtualizable ? (
        <div
          style={{
            height: totalSize,
            position: "relative",
            width: "100%"
          }}
        >
          {renderedRows.map((virtualRow) => {
            const item = items[virtualRow.index];
            if (item === undefined) return null;
            return (
              <div
                key={virtualRow.key}
                ref={virtualizer.measureElement}
                data-index={virtualRow.index}
                className="absolute left-0 top-0 w-full"
                style={{
                  transform: `translateY(${virtualRowOffset(
                    virtualRow.start,
                    headerHeight
                  )}px)`,
                }}
              >
                {renderItem(item)}
              </div>
            );
          })}
        </div>
      ) : (
        // 无滚动容器兜底同样分片：首帧全量挂载是长会话最重的一帧。
        (staged ? items.slice(stagedTailStartIndex(items.length)) : items).map(
          (item) => (
            <div key={getScopedItemKey(item)} data-virtualized-fallback="true">
              {renderItem(item)}
            </div>
          )
        )
      )}

      {/* 常驻尾部轮次：不参与虚拟窗口计算，但测高写缓存，
          搬进虚拟列表时用真实高度估算，避免高度跳变与吸底锁丢失。 */}
      <div ref={liveTailRef}>{liveTail}</div>
    </div>
  );
}
