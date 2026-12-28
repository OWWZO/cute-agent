"use client";

import { cn } from "@/lib/utils";
import { ArrowDownIcon } from "lucide-react";
import type {
  ComponentProps,
  HTMLAttributes,
  MouseEvent as ReactMouseEvent,
  MouseEventHandler,
} from "react";
import { useCallback, useEffect, useState } from "react";
import { StickToBottom, useStickToBottomContext } from "use-stick-to-bottom";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import {
  MANUAL_EXPAND_EVENT,
  isPinCancelKey,
  registerStickScroller,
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
    const unregister = registerStickScroller(scroller, {
      stopScroll,
      scrollToBottom,
    });
    return () => {
      unregister();
      delete scroller.dataset.stickToBottom;
      scroller.style.overflowAnchor = previousOverflowAnchor;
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

export const ConversationContent = ({
  className,
  ...props
}: ConversationContentProps) => (
  <StickToBottom.Content
    className={cn("flex flex-col gap-3 px-1 py-2 md:px-2 md:py-3", className)}
    {...props}
  />
);

export type ConversationScrollButtonProps = HTMLAttributes<HTMLButtonElement> & {
  /** 回到底部按钮文案，可由调用方覆盖以统一语言。 */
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

export function isNewMessagePillHidden(input: {
  isAtBottom: boolean;
  /** null: not suppressed; -1: expand animating; >=0: settled scrollHeight. */
  suppressedBaseline: number | null;
}): boolean {
  return input.isAtBottom || input.suppressedBaseline !== null;
}

export const ConversationScrollButton = ({
  className,
  label = "有新消息",
  onClick,
  ...props
}: ConversationScrollButtonProps) => {
  const { isAtBottom, scrollToBottom, scrollRef, contentRef } =
    useStickToBottomContext();
  const reduceMotion = usePrefersReducedMotion();
  const [suppressedBaseline, setSuppressedBaseline] = useState<number | null>(
    null
  );

  // A manual expand from the bottom is not a new message: hide the pill
  // until genuinely new content grows past the settled height, the user
  // scrolls on their own, or they are back at the bottom.
  useEffect(() => {
    const onManualExpand = (event: Event) => {
      const detail = (event as CustomEvent<ManualExpandDetail>).detail;
      if (!detail || detail.scroller !== scrollRef.current) return;
      setSuppressedBaseline(detail.phase === "start" ? -1 : detail.scrollHeight);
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
      setSuppressedBaseline(null);
    }
  }, [isAtBottom]);

  useEffect(() => {
    if (suppressedBaseline === null || suppressedBaseline < 0) return;
    const content = contentRef.current;
    const scroller = scrollRef.current;
    if (!content || !scroller || typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(() => {
      if (scroller.scrollHeight > suppressedBaseline + NEW_CONTENT_GROWTH_PX) {
        setSuppressedBaseline(null);
      }
    });
    observer.observe(content);
    return () => observer.disconnect();
  }, [contentRef, scrollRef, suppressedBaseline]);

  const hidden = isNewMessagePillHidden({ isAtBottom, suppressedBaseline });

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
      aria-label="回到底部"
      onClick={(event) =>
        invokeConversationScrollClick(event, onClick, handleScrollToBottom)
      }
    >
      <ArrowDownIcon className="size-3.5" />
      {label}
    </button>
  );
};
