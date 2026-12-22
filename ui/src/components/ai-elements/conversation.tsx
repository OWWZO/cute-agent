"use client";

import { cn } from "@/lib/utils";
import { ArrowDownIcon } from "lucide-react";
import type {
  ComponentProps,
  HTMLAttributes,
  MouseEvent as ReactMouseEvent,
  MouseEventHandler,
} from "react";
import { useCallback, useEffect } from "react";
import { StickToBottom, useStickToBottomContext } from "use-stick-to-bottom";
import { registerStickScroller } from "@/hooks/usePinScrollOnToggle";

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

export const Conversation = ({
  className,
  children,
  ...props
}: ConversationProps) => (
  <StickToBottom
    className={cn("relative flex-1 overflow-y-hidden", className)}
    initial="instant"
    resize="instant"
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

export function invokeConversationScrollClick(
  event: ReactMouseEvent<HTMLButtonElement>,
  onClick: MouseEventHandler<HTMLButtonElement> | undefined,
  scrollToBottom: () => void
): void {
  onClick?.(event);
  scrollToBottom();
}

export const ConversationScrollButton = ({
  className,
  label = "有新消息",
  onClick,
  ...props
}: ConversationScrollButtonProps) => {
  const { isAtBottom, scrollToBottom } = useStickToBottomContext();

  const handleScrollToBottom = useCallback(() => {
    scrollToBottom();
  }, [scrollToBottom]);

  return (
    <button
      {...props}
      type="button"
      aria-hidden={isAtBottom || undefined}
      tabIndex={isAtBottom ? -1 : undefined}
      className={cn(
        "cute-new-message-pill absolute bottom-4 left-1/2 z-10 -translate-x-1/2 transition-[opacity,transform,visibility] duration-[var(--duration-layer-exit)] ease-out motion-reduce:transition-opacity",
        isAtBottom &&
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
