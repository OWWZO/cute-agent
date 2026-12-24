import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type FC,
} from "react";
import {
  buildNavigatorItems,
  resolveActiveItemIndex,
  resolveCurrentTurnIndex,
  resolveTurnJumpMode,
  type VirtualRowPosition,
} from "@/lib/conversationNavigator";
import { DURATION, EASE_OUT } from "@/lib/motion";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import { TurnNavigatorMarks } from "./TurnNavigatorMarks";
import { cn } from "@/lib/utils";

type ConversationTurnNavigatorProps = {
  turns: readonly TurnRenderUnit[];
  /**
   * 对话区宽度小于该值时不显示。
   *
   * ZCode 是 864px（容器查询 `@min-[864px]/conversation`），但它的对话列本来就宽；
   * 本项目双栏时对话区 = `(窗口宽 - 侧栏 280px - 外壳留白) × 50%`，实测只有 500-820px，
   * 取 864 / 720 都等于**永远不显示**（720 需要 ≥1720px 的窗口才够）。
   *
   * 480px 是实测标定的：窗口 1280→对话区 496（显示）、1366→539、1440→576、
   * 1600→656、1920→816；沉浸模式（左栏 24%）即使 1920 也只有 ~390px，会自动让位。
   * （`plans/030` §5 决策 3）
   */
  minWidthPx?: number;
  /** 跳转前解锁吸底：`StickToBottom` 会把视口拉回底部（风险 R1）。 */
  onBeforeJump?: () => void;
  /**
   * 虚拟列表上报的行位置。
   *
   * 传了就按它算活跃项与跳转目标 —— 虚拟化后离屏轮次没有 DOM，
   * 靠 `querySelectorAll` 量锚点会漏掉大部分轮次。不传则回退到 DOM 测量。
   */
  virtualRows?: readonly VirtualRowPosition[];
  /** 请求跳到第 N 轮（虚拟化模式下由 ChatView 转给虚拟列表）。 */
  onJumpToIndex?: (index: number) => void;
  className?: string;
};

const DEFAULT_MIN_WIDTH_PX = 480;

/** 锚点与对话区顶部的偏移（px），用于挑活跃项。 */
function collectAnchorOffsets(area: HTMLElement): number[] {
  const anchors = area.querySelectorAll<HTMLElement>("[data-user-message-anchor]");
  const areaTop = area.getBoundingClientRect().top;
  return Array.from(anchors).map(
    (anchor) => anchor.getBoundingClientRect().top - areaTop
  );
}

/**
 * 左侧用户消息快速导航轨。
 *
 * 移植自 ZCode `v4/ConversationTurnNavigator.tsx`，但把「虚拟列表 start/size」
 * 换成 DOM 测量——本项目消息是 `deferredChatList.map` 全量渲染，
 * 不需要引入 `@tanstack/react-virtual`（`plans/030` §3.2）。
 *
 * ⚠️ 该结论已作废：会话时间线现在走虚拟列表（离屏行没有 DOM），调用方必须传
 * `virtualRows` + `onJumpToIndex`；只有拿不到虚拟位置时才回退到 DOM 测量。
 */
const ConversationTurnNavigator: FC<ConversationTurnNavigatorProps> = ({
  turns,
  minWidthPx = DEFAULT_MIN_WIDTH_PX,
  onBeforeJump,
  virtualRows,
  onJumpToIndex,
  className,
}) => {
  const containerRef = useRef<HTMLElement | null>(null);
  const [visible, setVisible] = useState(false);
  const [activeIndex, setActiveIndex] = useState(0);
  /**
   * 程序化跳转进行中。
   *
   * 跳转期间 `activeIndex` 会逐帧变化（虚拟列表逐行滚过），若轨道仍跟随，
   * 就会每帧发起一次平滑滚动去追一个每帧都在跑的目标 —— 表现为轨道抽搐。
   */
  const [isJumping, setIsJumping] = useState(false);
  /**
   * 点击后钉住的轮次。
   *
   * 会话末尾的最后一轮常常到不了 30% 阅读线，不钉住就会被上一轮抢走。
   * 只有**读者自己滚动**才解除；程序化跳转产生的 scroll 不算。
   */
  const pinnedIndexRef = useRef<number | null>(null);
  const reduceMotion = usePrefersReducedMotion();
  const items = useMemo(() => buildNavigatorItems(turns), [turns]);
  /** 会话历史是异步到达的：不足 2 条时 nav 仍要渲染（见下），只是不出刻度。 */
  const hasEnoughItems = items.length >= 2;

  /** 跳转落地检测的句柄；重新跳转时先取消上一轮检测。 */
  const settleRafRef = useRef<number | null>(null);
  const settleTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const cancelJumpWatch = useCallback(() => {
    if (settleRafRef.current !== null) {
      cancelAnimationFrame(settleRafRef.current);
      settleRafRef.current = null;
    }
    if (settleTimerRef.current !== null) {
      clearTimeout(settleTimerRef.current);
      settleTimerRef.current = null;
    }
  }, []);

  const finishJump = useCallback(() => {
    cancelJumpWatch();
    setIsJumping(false);
  }, [cancelJumpWatch]);

  /**
   * 找到对话区的真实滚动容器（虚拟列表的祖父节点）。
   *
   * 与活跃项判定共用同一段结构约定，两边必须一致。
   */
  const resolveScroller = useCallback((): HTMLElement | null => {
    const area = containerRef.current?.parentElement;
    const scrollArea = area?.querySelector<HTMLElement>(
      "[data-virtualized-turns]"
    );
    return scrollArea?.parentElement?.parentElement ?? null;
  }, []);

  /**
   * 跳转收尾：等滚动位置连续两帧不动，或 900ms 兜底。
   *
   * 用 rAF 而不是只靠 `scrollend`：虚拟列表的 `scrollToIndex` 是瞬时的，
   * 事件可能在监听器挂上之前就已结束；轮询对瞬时与平滑两种跳转都成立。
   * 近处 smooth / 远处瞬移淡入（动效批6），smooth 起步有 150ms 宽限。
   */
  const watchJumpSettle = useCallback(() => {
    const scroller = resolveScroller();
    if (!scroller) {
      setIsJumping(false);
      return;
    }
    cancelJumpWatch();
    let lastOffset = scroller.scrollTop;
    let stableFrames = 0;
    let moved = false;
    const startedAt = performance.now();
    const step = () => {
      const offset = scroller.scrollTop;
      if (Math.abs(offset - lastOffset) >= 1) {
        moved = true;
        stableFrames = 0;
      } else if (moved || performance.now() - startedAt > 150) {
        // smooth 跳转头几帧 scrollTop 还没动，不能误判已落地。
        stableFrames += 1;
      }
      lastOffset = offset;
      if (stableFrames >= 2) {
        finishJump();
        return;
      }
      settleRafRef.current = requestAnimationFrame(step);
    };
    settleRafRef.current = requestAnimationFrame(step);
    settleTimerRef.current = setTimeout(finishJump, 1400);
  }, [cancelJumpWatch, finishJump, resolveScroller]);

  // 卸载时清掉未完成的跳转检测，避免对已卸载组件 setState。
  useEffect(() => cancelJumpWatch, [cancelJumpWatch]);

  // 显隐：按对话区实际宽度（双栏拖拽会改变它）。
  // ⚠️ 这里的 containerRef 依赖「nav 始终被渲染」—— 曾经把 items<2 早退成 null，
  // 导致会话历史异步到达后 effect 因 ref 为 null 而永远没跑过（visible 恒 false，
  // 用户看到的就是「导航不见了」）。nav 必须无条件渲染，宽度测量才能在首次提交后执行。
  useEffect(() => {
    const area = containerRef.current?.parentElement;
    if (!area) {
      return;
    }
    const sync = () => setVisible(area.clientWidth >= minWidthPx);
    sync();
    if (typeof ResizeObserver === "undefined") {
      return;
    }
    const observer = new ResizeObserver(sync);
    observer.observe(area);
    return () => observer.disconnect();
  }, [minWidthPx]);

  /**
   * 活跃项。
   *
   * 虚拟化模式（`virtualRows` 有值）：离屏行没有 DOM，只能按「行的 start/size
   * + 当前滚动偏移」算。DOM 测量模式：仍走锚点测量。
   */
  const virtualRowsRef = useRef(virtualRows);
  virtualRowsRef.current = virtualRows;
  const lastItemCountRef = useRef(items.length);

  useEffect(() => {
    const area = containerRef.current?.parentElement;
    if (!area || items.length === 0) {
      return;
    }
    if (lastItemCountRef.current !== items.length) {
      lastItemCountRef.current = items.length;
      // 会话切换 / 历史补齐 / 流式新增后，轮次下标会整体变化。
      // 旧的钉住值指向的是另一轮，继续生效只会让高亮错位。
      pinnedIndexRef.current = null;
      setActiveIndex((index) => Math.min(index, items.length - 1));
    }

    const syncVirtual = () => {
      const rows = virtualRowsRef.current;
      // 滚动容器是 nav 父级（对话区）内的滚动 div，从这里取视口与偏移。
      const scrollArea = area.querySelector<HTMLElement>("[data-virtualized-turns]");
      const scroller = scrollArea?.parentElement?.parentElement;
      if (!scrollArea || !scroller) {
        // 虚拟列表结构缺失时退回 DOM 测量：拿 area 顶替会得到与列表无关的
        // scrollTop/clientHeight，活跃刻度会静默偏移，而不是降级。
        syncDom();
        return;
      }
      /**
       * 虚拟行的 `start` 是相对**虚拟容器**的偏移，而虚拟容器排在 `headerSlot`
       * （「加载更早记录」）之后。`scrollTop` 是内容坐标系，必须扣掉 header
       * 高度才能和 `start` 比较，否则长会话里活跃刻度与跳转目标会整体偏一轮。
       */
      const headerSlot = scrollArea?.querySelector<HTMLElement>(
        "[data-virtualized-header-slot]"
      );
      const headerHeight = headerSlot?.offsetHeight ?? 0;
      // 内容高也要扣掉 header，才能和「已扣 header 的偏移」放在同一坐标系比较。
      const contentHeight = Math.max(
        1,
        scroller.scrollHeight - headerHeight
      );
      // tanstack 的 `row.start` 自带 `scrollMargin = headerHeight`，属于
      // 「含 header 的内容坐标」；这里统一换算成列表内容坐标后再比较。
      const listRows = (rows ?? []).map((row) => ({
        ...row,
        start: row.start - headerHeight,
      }));
      const next = resolveCurrentTurnIndex(
        listRows,
        Math.max(0, scroller.scrollTop - headerHeight),
        scroller.clientHeight,
        contentHeight,
        items.length
      );
      if (next !== undefined) {
        setActiveIndex(next);
      }
    };

    const syncDom = () => {
      const next = resolveActiveItemIndex(collectAnchorOffsets(area));
      if (next !== undefined) {
        setActiveIndex(next);
      }
    };

    const sync = () => {
      if (pinnedIndexRef.current !== null) {
        return;
      }
      if (virtualRowsRef.current && virtualRowsRef.current.length > 0) {
        syncVirtual();
        return;
      }
      // 首帧虚拟位置还没上报时先用 DOM 测量，避免导航短暂失效。
      syncDom();
    };

    /**
     * 合批到每帧一次。
     *
     * `sync` 内部要读 `scrollTop` / `clientHeight` / `getBoundingClientRect`
     * —— 这些都是**同步强制布局**。一个 scroll 事件序列在一帧里可能触发多次
     * （平滑滚动、惯性滚动尤甚），逐个同步读会让每帧付出多次强制布局的代价。
     *
     * 这里只在事件里登记「需要同步」，真正的读取放到下一帧的 rAF 里做一次。
     * 注意：仍然由 rAF 而非 `setTimeout` 驱动，所以读到的布局是最新的
     * （rAF 在布局提交之后、绘制之前执行），不存在读到上一帧旧值的问题。
     */
    let pendingFrame: number | null = null;
    const requestSync = () => {
      if (pendingFrame !== null) {
        return;
      }
      pendingFrame = requestAnimationFrame(() => {
        pendingFrame = null;
        sync();
      });
    };

    sync();
    // scroll 不冒泡到父级，必须 capture。
    area.addEventListener("scroll", requestSync, {
      passive: true,
      capture: true,
    });
    const observer =
      typeof ResizeObserver === "undefined" ? null : new ResizeObserver(requestSync);
    observer?.observe(area);
    return () => {
      if (pendingFrame !== null) {
        cancelAnimationFrame(pendingFrame);
      }
      area.removeEventListener("scroll", requestSync, { capture: true });
      observer?.disconnect();
    };
  }, [items.length]);

  /** 读者自己滚动（滚轮 / 触摸 / 滚动键）才解除钉住。 */
  useEffect(() => {
    const scroller = resolveScroller();
    if (!scroller) {
      return;
    }
    const controller = new AbortController();
    const { signal } = controller;
    const release = () => {
      pinnedIndexRef.current = null;
    };
    scroller.addEventListener("wheel", release, { signal, passive: true });
    scroller.addEventListener("touchmove", release, { signal, passive: true });
    scroller.addEventListener(
      "keydown",
      (event) => {
        if (
          ["ArrowUp", "ArrowDown", "PageUp", "PageDown", "Home", "End", " "].includes(
            event.key
          )
        ) {
          release();
        }
      },
      { signal }
    );
    return () => controller.abort();
  }, [items.length, resolveScroller]);

  const handleJump = useCallback(
    (index: number) => {
      // 先解锁吸底，否则跳转后 StickToBottom 可能立刻把视口拉回底部。
      onBeforeJump?.();
      setActiveIndex(index);
      pinnedIndexRef.current = index;
      // 连点重定向：直接改目标，不排队；同时续期「跳转中」状态。
      setIsJumping(true);
      watchJumpSettle();

      // 虚拟化模式：目标轮次很可能没挂载，必须让虚拟列表滚动到那一行。
      if (onJumpToIndex) {
        onJumpToIndex(index);
        return;
      }

      const area = containerRef.current?.parentElement;
      const anchors = area?.querySelectorAll<HTMLElement>(
        "[data-user-message-anchor]"
      );
      const target = anchors?.[index];
      if (!target) {
        return;
      }
      // DOM 回退路径与虚拟路径同一口径：近 smooth、远瞬移 + 淡入。
      const scroller = resolveScroller();
      const mode = resolveTurnJumpMode({
        distancePx:
          target.getBoundingClientRect().top -
          (scroller?.getBoundingClientRect().top ?? 0),
        viewportHeightPx: scroller?.clientHeight ?? window.innerHeight,
        reduceMotion,
      });
      target.scrollIntoView({
        behavior: mode === "smooth" ? "smooth" : "auto",
        block: "start",
      });
      if (mode === "instant-fade" && typeof target.animate === "function") {
        target.animate([{ opacity: 0.35 }, { opacity: 1 }], {
          duration: (reduceMotion ? DURATION.reduced : DURATION.base) * 1000,
          easing: `cubic-bezier(${EASE_OUT.join(", ")})`,
        });
      }
    },
    [onBeforeJump, onJumpToIndex, reduceMotion, resolveScroller, watchJumpSettle]
  );

  // nav 无条件渲染（ref 必须始终挂载，宽度测量才有效）；不足 2 条时不渲染刻度
  // 且强制隐藏 —— 消息异步到达后 hasEnoughItems 翻转，刻度自然出现。
  return (
    <nav
      ref={containerRef}
      aria-label="会话导航"
      data-testid="conversation-turn-navigator"
      className={cn(
        // 右边缘贴中线：紧贴 `cute-workspace-resizer`（ZCode 对齐）。
        // `pointer-events-none` 让出聊天区点击，`pointer-events-auto` 在内部触发区域恢复。
        "pointer-events-none absolute inset-y-0 right-0 z-10 w-12 transition-opacity duration-[var(--duration-base)]",
        hasEnoughItems && visible
          ? "visible opacity-100"
          : "invisible opacity-0",
        className
      )}
    >
      {hasEnoughItems ? (
        <TurnNavigatorMarks
          items={items}
          activeIndex={activeIndex}
          isJumping={isJumping}
          onJump={handleJump}
        />
      ) : null}
    </nav>
  );
};

export default ConversationTurnNavigator;
