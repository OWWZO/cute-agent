"use client";

import { cn } from "@/lib/utils";
import { ArrowDownIcon } from "lucide-react";
import type {
  ComponentProps,
  HTMLAttributes,
  MouseEvent as ReactMouseEvent,
  MouseEventHandler,
} from "react";
import { useCallback, useEffect, useRef, useState } from "react";
import { StickToBottom, useStickToBottomContext } from "use-stick-to-bottom";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import {
  MANUAL_EXPAND_EVENT,
  isPinCancelKey,
  registerStickScroller,
  shouldSuppressNewMessagePill,
  type ManualExpandDetail,
} from "@/hooks/usePinScrollOnToggle";

export type ConversationProps = ComponentProps<typeof StickToBottom>;

/**
 * 给真实滚动容器打标识并注册贴底控制函数。
 *
 * 库注入的滚动 div 本身没有可识别的 class / data 属性，展开钉住钩子
 * （usePinScrollOnToggle）此前找不到它、一直在空转。这里在容器挂载后
 * 补 `data-stick-to-bottom`、关掉浏览器原生 overflow-anchor（防与钩子
 * 双重补偿），并把 stopScroll / scrollToBottom 注册给钩子：
 * 手动展开时先解除贴底、动画结束仍贴底时再恢复跟随。
 */
function StickScrollerBridge() {
  const { scrollRef, stopScroll, scrollToBottom } =
    useStickToBottomContext();
  useEffect(() => {
    const scroller = scrollRef.current;
    if (!scroller) {
      return;
    }
    scroller.dataset.stickToBottom = "";
    const previousOverflowAnchor = scroller.style.overflowAnchor;
    scroller.style.overflowAnchor = "none";
    const previousScrollbarGutter = scroller.style.scrollbarGutter;
    scroller.style.scrollbarGutter = "stable";
    const unregister = registerStickScroller(scroller, {
      stopScroll,
      scrollToBottom,
    });
    return () => {
      unregister();
      delete scroller.dataset.stickToBottom;
      scroller.style.overflowAnchor = previousOverflowAnchor;
      scroller.style.scrollbarGutter = previousScrollbarGutter;
    };
  }, [scrollRef, stopScroll, scrollToBottom]);
  return null;
}

/**
 * 内容增长时的跟随方式：弹簧平滑跟随（生成期间高度一点点长，
 * 滚动也一点点跟，不再每帧 instant 跳底）；reduced-motion 时瞬时。
 * 用户上滑逃逸由库的 escapedFromLock 处理，停跟随口径不变；
 * 自己发消息的强制滚底仍走 scrollToBottomAfterOwnMessage 的 instant。
 */
export function resolveConversationResize(reduceMotion: boolean, converging = false) {
  // 切会话收敛期 instant 贴底：弹簧追赶会把高度增长放大成上方回复被顶走。
  return reduceMotion || converging
    ? ("instant" as const)
    : { damping: 0.9, stiffness: 0.12, mass: 1 };
}

export const Conversation = ({
  className,
  children,
  ...props
}: ConversationProps) => {
  const reduceMotion = usePrefersReducedMotion();
  const [converging, setConverging] = useState(false);
  useEffect(() => {
    const onConverging = (event: Event) =>
      setConverging(Boolean((event as CustomEvent<boolean>).detail));
    window.addEventListener("cute:session-converging", onConverging);
    return () => window.removeEventListener("cute:session-converging", onConverging);
  }, []);
  return (
    <StickToBottom
      className={cn("relative flex-1 overflow-y-hidden", className)}
      initial="instant"
      resize={resolveConversationResize(reduceMotion, converging)}
      role="log"
      {...props}
    >
      {(context) => (
        <>
          <StickScrollerBridge />
          {typeof children === "function" ? children(context) : children}
        </>
      )}
    </StickToBottom>
  );
};

export type ConversationContentProps = ComponentProps<
  typeof StickToBottom.Content
>;

/**
 * 浮钮安全区：pill 高 36px、bottom-4（16px），再留 12px 间隙。
 * 常驻不随浮钮显隐增减，最后一个可操作元素能完整滚到浮钮上方（6.1）。
 */
export const CONVERSATION_BOTTOM_SAFE_AREA_PX = 64;

export const ConversationContent = ({
  className,
  ...props
}: ConversationContentProps) => (
  <StickToBottom.Content
    // pb-16 放在调用方 className 之后：安全区不能被调用方小 padding 压掉。
    className={cn(
      "flex flex-col gap-3 px-1 pt-2 md:px-2 md:pt-3",
      className,
      "pb-16"
    )}
    {...props}
  />
);

export type ConversationScrollButtonProps = HTMLAttributes<HTMLButtonElement> & {
  /** 有新消息时的文案，可由调用方覆盖；无新内容固定「回到底部」。 */
  label?: string;
};

/**
 * 自己发消息后无条件回到底部：等乐观行追加并布局两帧后 instant
 * 滚底并重新吸底。上翻看历史时发送也贴底，不依赖已贴底跟随。
 */
export function scrollToBottomAfterOwnMessage(
  scrollToBottom: (options: { animation: "instant" }) => unknown,
  schedule: (callback: () => void) => void = (callback) =>
    requestAnimationFrame(callback)
): void {
  schedule(() => {
    schedule(() => {
      void scrollToBottom({ animation: "instant" });
    });
  });
}

export function invokeConversationScrollClick(
  event: ReactMouseEvent<HTMLButtonElement>,
  onClick: MouseEventHandler<HTMLButtonElement> | undefined,
  scrollToBottom: () => void
): void {
  onClick?.(event);
  scrollToBottom();
}

/** Content growth past this after a manual expand counts as new content. */
export const NEW_CONTENT_GROWTH_PX = 24;

/** 浮钮文案区分（6.1）：无新内容不误报「有新消息」。 */
export function resolveScrollPillCopy(
  hasNewContent: boolean,
  newContentLabel = "有新消息"
): { label: string; ariaLabel: string } {
  return hasNewContent
    ? { label: newContentLabel, ariaLabel: `${newContentLabel}，回到底部` }
    : { label: "回到底部", ariaLabel: "回到底部" };
}

export type TailGrowthVerdict = "new" | "rebaseline" | "ignore";

/**
 * 离底后高度变化是否算真新增尾部（6.1）。基准是最后一次贴底（或手动
 * 展开落定）时的 scrollHeight；贴底增长、改宽重排、收缩、历史前插
 * 补偿（scrollTop 与高度同量增长）只重设基准，展开动画中忽略，
 * 避免把图片/面板/展开误报成新消息。已有未读不因重设基准被清。
 */
export function classifyTailGrowth(input: {
  baseline: number | null;
  scrollHeight: number;
  previousScrollHeight: number | null;
  previousScrollTop: number | null;
  scrollTop: number;
  widthChanged: boolean;
  manualExpandActive: boolean;
  isAtBottom: boolean;
}): TailGrowthVerdict {
  if (input.manualExpandActive) return "ignore";
  if (input.isAtBottom || input.baseline === null || input.widthChanged) {
    return "rebaseline";
  }
  if (input.scrollHeight < input.baseline) return "rebaseline";
  const heightDelta =
    input.previousScrollHeight === null
      ? 0
      : input.scrollHeight - input.previousScrollHeight;
  const scrollTopDelta =
    input.previousScrollTop === null
      ? 0
      : input.scrollTop - input.previousScrollTop;
  if (
    heightDelta > NEW_CONTENT_GROWTH_PX &&
    Math.abs(scrollTopDelta - heightDelta) <= 4
  ) {
    return "rebaseline";
  }
  return input.scrollHeight > input.baseline + NEW_CONTENT_GROWTH_PX
    ? "new"
    : "ignore";
}

export function isNewMessagePillHidden(input: {
  isAtBottom: boolean;
  /** null: not suppressed; -1: expand animating; >=0: settled scrollHeight. */
  suppressedBaseline: number | null;
}): boolean {
  return input.isAtBottom || input.suppressedBaseline !== null;
}

export const ConversationScrollButton = ({
  className,
  label: newContentLabel,
  onClick,
  ...props
}: ConversationScrollButtonProps) => {
  const { isAtBottom, scrollToBottom, scrollRef, contentRef } =
    useStickToBottomContext();
  const reduceMotion = usePrefersReducedMotion();
  const [suppressedBaseline, setSuppressedBaseline] = useState<number | null>(
    null
  );
  const [hasNewContent, setHasNewContent] = useState(false);
  const hasNewContentRef = useRef(false);
  const baselineRef = useRef<number | null>(null);
  const manualExpandRef = useRef(false);
  const isAtBottomRef = useRef(isAtBottom);
  isAtBottomRef.current = isAtBottom;
  const previousRef = useRef<{
    scrollHeight: number | null;
    scrollTop: number | null;
    width: number | null;
  }>({ scrollHeight: null, scrollTop: null, width: null });
  const updateHasNewContent = useCallback((value: boolean) => {
    hasNewContentRef.current = value;
    setHasNewContent(value);
  }, []);

  // A manual expand from the bottom is not a new message: hide the pill
  // until genuinely new content grows past the settled height, the user
  // scrolls on their own, or they are back at the bottom.
  useEffect(() => {
    const onManualExpand = (event: Event) => {
      const detail = (event as CustomEvent<ManualExpandDetail>).detail;
      const scroller = scrollRef.current;
      if (!detail || !scroller || detail.scroller !== scroller) return;
      if (detail.phase === "start") {
        manualExpandRef.current = true;
        // 只有贴底附近展开才隐藏浮钮；离底展开浮钮保持可见，
        // 靠落定重设基准区分展开增长与真新消息（6.1）。
        const distanceToBottomPx =
          scroller.scrollHeight - scroller.scrollTop - scroller.clientHeight;
        if (
          shouldSuppressNewMessagePill({
            mode: "title",
            expanding: true,
            distanceToBottomPx,
          })
        ) {
          setSuppressedBaseline(-1);
        }
        return;
      }
      manualExpandRef.current = false;
      if (!hasNewContentRef.current) {
        baselineRef.current = detail.scrollHeight;
      }
      setSuppressedBaseline((previous) =>
        previous !== null ? detail.scrollHeight : previous
      );
    };
    const onUserScroll = (event: Event) => {
      const scroller = scrollRef.current;
      if (
        scroller &&
        event.target instanceof Node &&
        scroller.contains(event.target)
      ) {
        setSuppressedBaseline(null);
      }
    };
    // Keyboard scrolling is user scroll too: without this, expanding at
    // the bottom then paging up kept the pill suppressed until new
    // content grew (batch E appendix, third path check).
    const onUserKeyScroll = (event: KeyboardEvent) => {
      if (isPinCancelKey(event.key)) onUserScroll(event);
    };
    document.addEventListener(MANUAL_EXPAND_EVENT, onManualExpand);
    document.addEventListener("wheel", onUserScroll, { passive: true });
    document.addEventListener("touchstart", onUserScroll, { passive: true });
    document.addEventListener("keydown", onUserKeyScroll);
    return () => {
      document.removeEventListener(MANUAL_EXPAND_EVENT, onManualExpand);
      document.removeEventListener("wheel", onUserScroll);
      document.removeEventListener("touchstart", onUserScroll);
      document.removeEventListener("keydown", onUserKeyScroll);
    };
  }, [scrollRef]);

  useEffect(() => {
    if (isAtBottom) {
      // 触底才清未读并把基准推到当前尾部。
      setSuppressedBaseline(null);
      updateHasNewContent(false);
      const scroller = scrollRef.current;
      if (scroller) baselineRef.current = scroller.scrollHeight;
    }
  }, [isAtBottom, scrollRef, updateHasNewContent]);

  useEffect(() => {
    const content = contentRef.current;
    const scroller = scrollRef.current;
    if (!content || !scroller || typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(() => {
      const width = content.clientWidth;
      const previous = previousRef.current;
      const verdict = classifyTailGrowth({
        baseline: baselineRef.current,
        scrollHeight: scroller.scrollHeight,
        previousScrollHeight: previous.scrollHeight,
        previousScrollTop: previous.scrollTop,
        scrollTop: scroller.scrollTop,
        widthChanged:
          previous.width !== null && Math.abs(width - previous.width) > 1,
        manualExpandActive: manualExpandRef.current,
        isAtBottom: isAtBottomRef.current,
      });
      if (verdict === "rebaseline") {
        baselineRef.current = scroller.scrollHeight;
      } else if (verdict === "new") {
        updateHasNewContent(true);
        setSuppressedBaseline(null);
      }
      previousRef.current = {
        scrollHeight: scroller.scrollHeight,
        scrollTop: scroller.scrollTop,
        width,
      };
    });
    observer.observe(content);
    return () => observer.disconnect();
  }, [contentRef, scrollRef, updateHasNewContent]);

  const hidden = isNewMessagePillHidden({ isAtBottom, suppressedBaseline });
  const copy = resolveScrollPillCopy(hasNewContent, newContentLabel);

  const handleScrollToBottom = useCallback(() => {
    // reduced：瞬时到底，不播贴底弹簧的长距离滑动。
    scrollToBottom(reduceMotion ? "instant" : undefined);
  }, [reduceMotion, scrollToBottom]);

  return (
    <button
      {...props}
      type="button"
      aria-hidden={hidden || undefined}
      tabIndex={hidden ? -1 : undefined}
      className={cn(
        "cute-new-message-pill absolute bottom-4 left-1/2 z-10 -translate-x-1/2 transition-[opacity,translate,transform,visibility] duration-[var(--duration-layer-exit)] ease-out motion-reduce:transition-opacity",
        hidden &&
          "pointer-events-none invisible translate-y-1.5 opacity-0",
        className
      )}
      aria-label={copy.ariaLabel}
      onClick={(event) =>
        invokeConversationScrollClick(event, onClick, handleScrollToBottom)
      }
    >
      <ArrowDownIcon className="size-3.5" />
      {copy.label}
    </button>
  );
};
