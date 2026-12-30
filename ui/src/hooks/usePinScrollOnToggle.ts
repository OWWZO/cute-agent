import { useCallback, useEffect, useRef } from "react";

/**
 * 展开 / 收起时把标题钉在视口原位（方案 A），标题在视口下部展开时
 * 顺势滑到标题处（方案 B 阈值兜底）。
 *
 * 根因回顾：聊天容器默认贴底（use-stick-to-bottom），展开动画 220ms 里
 * 内容逐帧变高，贴底逻辑逐帧把 scrollTop 下移 Δ 保持底部粘住，标题被
 * 顶出视口上方，用户只看到展开内容的尾巴。旧版 pin 只在点击后一个 rAF
 * 校正一次，且选择器找不到真实滚动容器（库注入的滚动 div 只有
 * `scrollbar-thin` class，`data-stick-to-bottom` 从未被设置），等于空转。
 *
 * 现在的做法：
 * 1. `Conversation` 给真实滚动容器打 `data-stick-to-bottom` 标识并把
 *    库的 `stopScroll` / `scrollToBottom` 注册到这里（见
 *    `registerStickScroller`）；容器同时设 `overflow-anchor: none`，
 *    避免浏览器原生锚定与本钩子双重补偿。
 * 2. 用户手动 toggle 时先记录标题 top 并 `stopScroll()` 解除贴底，
 *    动画全程（{@link PIN_DURATION_MS}）逐帧 rAF 把标题钉回原位；
 *    展开且标题位于视口下部（> {@link PIN_EXPAND_THRESHOLD_RATIO}）时，
 *    目标位置改为视口顶部留白，逐帧插值滑过去，保证看到展开开头。
 * 3. 折叠同样钉标题。动画结束时若仍贴在底部（小展开/折叠后被钳回
 *    底部），重新 `scrollToBottom` 恢复贴底跟随，避免误报「有新消息」。
 * 4. 用户滚轮 / 触摸 / 按下指针 / 按滚动键即取消钉住，控制权立刻还给用户；
 *    同一滚动容器上新的 toggle 会顶掉旧的 pin，不会两处打架。
 * 5. `mode: "below"` 给自动折叠用（如思考流流式结束自动收起）：
 *    标题已在视口上方、用户在读下方内容时，按内容高度变化量反向
 *    补偿 scrollTop，下方内容不被拽走；贴底或标题在视口内时不干预。
 *    自动折叠不解除贴底——只对用户手动 toggle 才 stopScroll。
 */

/** 展开时标题 top 超过视口高度的这个比例，就滑到标题处（方案 B）。 */
export const PIN_EXPAND_THRESHOLD_RATIO = 0.7;
/** 方案 B 滑到标题处时，标题与滚动容器顶边的留白。 */
export const PIN_TOP_OFFSET_PX = 12;
/** 钉住窗口：覆盖 220ms 展开动画 + 虚拟列表测量落定。 */
export const PIN_DURATION_MS = 400;
/** 方案 B 滑到标题处的插值时长（与展开动画同量级）。 */
export const PIN_GLIDE_MS = 240;
/** 动画结束时距底不超过这个值，视为仍贴底并恢复跟随。 */
export const PIN_RELOCK_DISTANCE_PX = 2;
/** 自动折叠补偿的最小离底距离：贴底时交给贴底逻辑，不补偿。 */
export const PIN_BELOW_MIN_DISTANCE_PX = 4;

/** Broadcast when a manual expand starts/settles near the bottom. */
export const MANUAL_EXPAND_EVENT = "cute:manual-expand";
export type ManualExpandDetail = {
  scroller: HTMLElement;
  phase: "start" | "settled";
  scrollHeight: number;
};
/**
 * Expanding while this close to the bottom is not a new message.
 * Must cover use-stick-to-bottom's isAtBottom offset (70px): with a
 * smaller value, expanding at 49-70px from the bottom (pill hidden,
 * isAtBottom true) grew the content past the offset and the pill
 * appeared as a false "new message" (batch E appendix reproduction).
 */
export const PIN_NEAR_BOTTOM_PX = 70;

/** Manual expand near the bottom suppresses the new-message pill. */
export function shouldSuppressNewMessagePill(input: {
  mode: "title" | "below";
  expanding: boolean;
  distanceToBottomPx: number;
}): boolean {
  return (
    input.mode === "title" &&
    input.expanding &&
    input.distanceToBottomPx <= PIN_NEAR_BOTTOM_PX
  );
}

/**
 * 手动展开一律广播（不论离底远近）：贴底时浮钮靠它隐藏抑制，
 * 离底时浮钮靠它把展开增长与真新消息区分开（6.1）。
 * 是否隐藏仍由 shouldSuppressNewMessagePill 按距离判定。
 */
export function shouldBroadcastManualExpand(input: {
  mode: "title" | "below";
  expanding: boolean;
}): boolean {
  return input.mode === "title" && input.expanding;
}

export type PinScrollOptions = {
  /** 本次 toggle 是展开还是收起；只有展开才触发方案 B 阈值滑动。 */
  expanding?: boolean;
  /**
   * `title`（默认）：手动 toggle，钉标题 + 解除贴底。
   * `below`：自动折叠，标题在视口上方时补偿下方阅读位置，不解除贴底。
   */
  mode?: "title" | "below";
};

/**
 * 方案 B 判定：展开且标题在视口下部时，目标 top 改为容器顶 + 留白；
 * 其余情况（收起 / 标题在上部）目标就是标题原位。
 */
export function resolvePinTargetTop(input: {
  headTop: number;
  scrollerTop: number;
  scrollerHeight: number;
  expanding: boolean;
}): number {
  const { headTop, scrollerTop, scrollerHeight, expanding } = input;
  if (!expanding || scrollerHeight <= 0) {
    return headTop;
  }
  const ratio = (headTop - scrollerTop) / scrollerHeight;
  return ratio > PIN_EXPAND_THRESHOLD_RATIO
    ? scrollerTop + PIN_TOP_OFFSET_PX
    : headTop;
}

/** 标题当前 top 与目标 top 的差，就是要补到 scrollTop 上的量。 */
export function computePinScrollDelta(
  currentHeadTop: number,
  targetHeadTop: number
): number {
  return currentHeadTop - targetHeadTop;
}

/** 方案 B 滑动的逐帧目标：easeOutCubic，progress 钳在 [0, 1]。 */
export function interpolatePinTarget(
  startTop: number,
  endTop: number,
  progress: number
): number {
  const clamped = Math.min(1, Math.max(0, progress));
  const eased = 1 - Math.pow(1 - clamped, 3);
  return startTop + (endTop - startTop) * eased;
}

export function distanceToBottom(input: {
  scrollHeight: number;
  scrollTop: number;
  clientHeight: number;
}): number {
  return input.scrollHeight - input.scrollTop - input.clientHeight;
}

/**
 * 自动折叠是否需要补偿下方阅读位置：标题整块已在视口上方（用户在读
 * 它下方的内容）且没有贴底。贴底时贴底逻辑自己会保持底部，补偿反而
 * 会把用户拉离底部；标题在视口内时收起是用户看得见的正常动画。
 */
export function shouldCompensateBelow(input: {
  headBottom: number;
  scrollerTop: number;
  distanceToBottomPx: number;
}): boolean {
  return (
    input.headBottom <= input.scrollerTop &&
    input.distanceToBottomPx > PIN_BELOW_MIN_DISTANCE_PX
  );
}

export type ScrollerCandidate = {
  /** 是否带 `data-stick-to-bottom` 标识的聊天滚动容器。 */
  isStickContainer: boolean;
  overflowY: string;
  scrollHeight: number;
  clientHeight: number;
};

function isOverflowScrollable(overflowY: string): boolean {
  return (
    overflowY === "auto" || overflowY === "scroll" || overflowY === "overlay"
  );
}

/**
 * 从祖先候选（由近到远）里挑真正的滚动容器：
 * - 最近的贴底容器或「真的在溢出滚动」的祖先优先——标题在内层限高
 *   容器里时，钉内层才是对的；聊天容器即使内容没溢出也要认它，
 *   展开后它才会开始滚动并被贴底逻辑推动。
 * - 都没有时退到最近的 overflow 可滚祖先（展开后可能才溢出）。
 * - 还没有返回 -1，调用方再退到文档滚动元素。
 */
export function pickScrollerIndex(candidates: ScrollerCandidate[]): number {
  for (let index = 0; index < candidates.length; index += 1) {
    const candidate = candidates[index];
    if (candidate.isStickContainer) {
      return index;
    }
    if (
      isOverflowScrollable(candidate.overflowY) &&
      candidate.scrollHeight > candidate.clientHeight + 1
    ) {
      return index;
    }
  }
  for (let index = 0; index < candidates.length; index += 1) {
    if (isOverflowScrollable(candidates[index].overflowY)) {
      return index;
    }
  }
  return -1;
}

export type StickScrollerControls = {
  stopScroll: () => void;
  scrollToBottom: (behavior?: ScrollBehavior) => unknown;
};

const stickControlsByScroller = new WeakMap<
  HTMLElement,
  StickScrollerControls
>();
/** 同一滚动容器同时只允许一个 pin，新 toggle 顶掉旧的。 */
const activePinByScroller = new WeakMap<HTMLElement, object>();

/**
 * `Conversation` 把真实滚动容器与贴底库的控制函数注册进来。
 * 返回注销函数；容器卸载 / 控制函数变化时调用。
 */
export function registerStickScroller(
  scroller: HTMLElement,
  controls: StickScrollerControls
): () => void {
  stickControlsByScroller.set(scroller, controls);
  return () => {
    if (stickControlsByScroller.get(scroller) === controls) {
      stickControlsByScroller.delete(scroller);
    }
  };
}

/**
 * 滚动键集合：用户按这些键就是要自己滚，pin 立刻让位（与轮次导航
 * 解除钉住同一集合）。Tab / 输入类按键不取消。
 */
export const PIN_CANCEL_KEYS = [
  "ArrowUp",
  "ArrowDown",
  "PageUp",
  "PageDown",
  "Home",
  "End",
  " ",
] as const;

export function isPinCancelKey(key: string): boolean {
  return (PIN_CANCEL_KEYS as readonly string[]).includes(key);
}

/**
 * scroller 缓存（动效批6）：findScroller 要逐祖先读 computed style，
 * 同一标题反复展开/收起不必每次重走。缓存命中仍校验连接与包含
 * 关系，DOM 搬家后自动失效重找。
 */
const scrollerCacheByElement = new WeakMap<HTMLElement, HTMLElement>();

function findScroller(el: HTMLElement): HTMLElement | null {
  const cached = scrollerCacheByElement.get(el);
  if (cached && cached.isConnected && cached.contains(el)) {
    return cached;
  }
  const elements: HTMLElement[] = [];
  const candidates: ScrollerCandidate[] = [];
  let node: HTMLElement | null = el.parentElement;
  while (node) {
    elements.push(node);
    candidates.push({
      isStickContainer: node.hasAttribute("data-stick-to-bottom"),
      overflowY: getComputedStyle(node).overflowY,
      scrollHeight: node.scrollHeight,
      clientHeight: node.clientHeight,
    });
    node = node.parentElement;
  }
  const index = pickScrollerIndex(candidates);
  if (index >= 0) {
    scrollerCacheByElement.set(el, elements[index]);
    return elements[index];
  }
  const scrolling = document.scrollingElement;
  const fallback =
    scrolling instanceof HTMLElement &&
    scrolling.scrollHeight > scrolling.clientHeight + 1
      ? scrolling
      : null;
  if (fallback) {
    scrollerCacheByElement.set(el, fallback);
  }
  return fallback;
}

function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

export function usePinScrollOnToggle<T extends HTMLElement>() {
  const targetRef = useRef<T | null>(null);
  const cancelRef = useRef<(() => void) | null>(null);

  const pinScroll = useCallback((options?: PinScrollOptions) => {
    const el = targetRef.current;
    if (!el || !el.isConnected) {
      return;
    }
    const scroller = findScroller(el);
    if (!scroller) {
      return;
    }
    const mode = options?.mode ?? "title";
    const expanding = options?.expanding ?? false;
    const headRect = el.getBoundingClientRect();
    const isDocumentScroller = scroller === document.scrollingElement;
    const scrollerRect = isDocumentScroller
      ? { top: 0, height: window.innerHeight }
      : scroller.getBoundingClientRect();

    if (mode === "below") {
      const shouldCompensate = shouldCompensateBelow({
        headBottom: headRect.bottom,
        scrollerTop: scrollerRect.top,
        distanceToBottomPx: distanceToBottom(scroller),
      });
      if (!shouldCompensate) {
        return;
      }
    }

    // 新 pin 顶掉本组件上一个未结束的 pin。
    cancelRef.current?.();

    const controls = stickControlsByScroller.get(scroller);
    // Expanding is the user's own toggle, not a new message. Broadcast
    // start/settled for the pill at any distance: near the bottom it
    // hides, away from the bottom it rebaselines instead of reporting
    // the expansion growth as a new message (6.1).
    const broadcastManualExpand = (phase: "start" | "settled") => {
      if (
        !shouldBroadcastManualExpand({ mode, expanding }) ||
        typeof document === "undefined"
      )
        return;
      document.dispatchEvent(
        new CustomEvent<ManualExpandDetail>(MANUAL_EXPAND_EVENT, {
          detail: { scroller, phase, scrollHeight: scroller.scrollHeight },
        })
      );
    };
    broadcastManualExpand("start");
    if (mode === "title") {
      // 先解除贴底，否则动画期间贴底逻辑逐帧把标题往上顶，
      // 与下面的钉住补偿互相打架。
      controls?.stopScroll();
    }

    const startHeadTop = headRect.top;
    const endHeadTop =
      mode === "title"
        ? resolvePinTargetTop({
            headTop: startHeadTop,
            scrollerTop: scrollerRect.top,
            scrollerHeight: scrollerRect.height,
            expanding,
          })
        : startHeadTop;
    const glideMs = prefersReducedMotion() ? 0 : PIN_GLIDE_MS;
    let lastScrollHeight = scroller.scrollHeight;

    const token = {};
    activePinByScroller.set(scroller, token);
    let frame: number | null = null;
    let cancelled = false;
    const startedAt = performance.now();

    let cancelByUser: () => void = () => {};
    const cleanup = () => {
      if (frame !== null) {
        cancelAnimationFrame(frame);
        frame = null;
      }
      scroller.removeEventListener("wheel", cancelByUser);
      scroller.removeEventListener("touchstart", cancelByUser);
      scroller.removeEventListener("pointerdown", cancelByUser);
      scroller.removeEventListener("keydown", cancelByKey);
      if (activePinByScroller.get(scroller) === token) {
        activePinByScroller.delete(scroller);
      }
      if (cancelRef.current === cleanup) {
        cancelRef.current = null;
      }
    };
    cancelByUser = () => {
      cancelled = true;
      cleanup();
    };
    const cancelByKey = (event: KeyboardEvent) => {
      if (isPinCancelKey(event.key)) {
        cancelByUser();
      }
    };
    cancelRef.current = cleanup;
    // 用户一上手滚动就立刻让位，不和用户抢 scrollTop。
    scroller.addEventListener("wheel", cancelByUser, { passive: true });
    scroller.addEventListener("touchstart", cancelByUser, { passive: true });
    scroller.addEventListener("pointerdown", cancelByUser, {
      passive: true,
    });
    // 键盘滚动同样让位：只听滚动键，Tab/打字不打断 pin。
    // keydown 在焦点元素上冒泡到 scroller 即可收到。
    scroller.addEventListener("keydown", cancelByKey);

    const tick = () => {
      frame = null;
      if (cancelled || activePinByScroller.get(scroller) !== token) {
        return;
      }
      if (!el.isConnected) {
        cleanup();
        return;
      }
      const elapsed = performance.now() - startedAt;
      if (mode === "below") {
        // 内容高度变化多少，scrollTop 就跟多少，下方内容原地不动。
        const nextScrollHeight = scroller.scrollHeight;
        const heightDelta = nextScrollHeight - lastScrollHeight;
        lastScrollHeight = nextScrollHeight;
        if (heightDelta !== 0) {
          scroller.scrollTop += heightDelta;
        }
      } else {
        const desiredTop = interpolatePinTarget(
          startHeadTop,
          endHeadTop,
          glideMs === 0 ? 1 : elapsed / glideMs
        );
        const delta = computePinScrollDelta(
          el.getBoundingClientRect().top,
          desiredTop
        );
        if (Math.abs(delta) > 0.5) {
          scroller.scrollTop += delta;
        }
      }
      if (elapsed < PIN_DURATION_MS) {
        frame = requestAnimationFrame(tick);
        return;
      }
      cleanup();
      broadcastManualExpand("settled");
      // 小展开 / 折叠后仍贴在底部：恢复贴底跟随，
      // 否则「有新消息」按钮会误报、流式输出也不再跟滚。
      if (
        mode === "title" &&
        controls &&
        distanceToBottom(scroller) <= PIN_RELOCK_DISTANCE_PX
      ) {
        controls.scrollToBottom("instant");
      }
    };
    frame = requestAnimationFrame(tick);
  }, []);

  useEffect(() => {
    return () => {
      cancelRef.current?.();
    };
  }, []);

  return [targetRef, pinScroll] as const;
}
