"use client";

import { Button } from "@/components/ui/button";
import {
  Tooltip,
  TooltipContent,
  TooltipProvider,
  TooltipTrigger,
} from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";
import type { FileUIPart, UIMessage } from "ai";
import {
  PaperclipIcon,
  XIcon,
} from "lucide-react";
import type { ComponentProps, HTMLAttributes } from "react";
import { memo, useEffect, useRef } from "react";
import MarkdownRenderer from "@/components/ActionPanel/MarkdownRenderer";
import { useStreamingText } from "@/hooks/useStreamingText";
import { StreamingCursor } from "@/components/StreamingCursor";

export type MessageProps = HTMLAttributes<HTMLDivElement> & {
  from: UIMessage["role"];
};

export const Message = ({ className, from, ...props }: MessageProps) => (
  <div
    className={cn(
      "group flex w-full max-w-full flex-col gap-2",
      from === "user" ? "is-user ml-auto items-end justify-end" : "is-assistant items-start",
      className
    )}
    {...props}
  />
);

export type MessageContentProps = HTMLAttributes<HTMLDivElement>;

export const MessageContent = ({
  children,
  className,
  ...props
}: MessageContentProps) => (
  <div
    className={cn(
      "is-user:dark flex w-fit max-w-full min-w-0 flex-col gap-2 overflow-hidden text-[length:var(--content-font-size)] leading-[1.75]",
      // 用户气泡：ClawsGO 风格灰底胶囊
      "group-[.is-user]:chat-user-bubble",
      "group-[.is-assistant]:w-full group-[.is-assistant]:rounded-none group-[.is-assistant]:border-0 group-[.is-assistant]:bg-transparent group-[.is-assistant]:px-0 group-[.is-assistant]:py-0 group-[.is-assistant]:text-chat-text group-[.is-assistant]:shadow-none",
      className
    )}
    {...props}
  >
    {children}
  </div>
);

export type MessageActionsProps = ComponentProps<"div">;

export const MessageActions = ({
  className,
  children,
  ...props
}: MessageActionsProps) => (
  <div
    className={cn(
      "flex items-center gap-1 opacity-0 transition-opacity duration-[var(--duration-feedback)] group-hover:opacity-100 group-focus-within:opacity-100 [@media(hover:none)]:opacity-100",
      className
    )}
    {...props}
  >
    {children}
  </div>
);

export type MessageActionProps = ComponentProps<typeof Button> & {
  tooltip?: string;
  label?: string;
};

export const MessageAction = ({
  tooltip,
  children,
  label,
  variant = "ghost",
  size = "icon-sm",
  ...props
}: MessageActionProps) => {
  const button = (
    <Button size={size} type="button" variant={variant} {...props}>
      {children}
      <span className="sr-only">{label || tooltip}</span>
    </Button>
  );

  if (tooltip) {
    return (
      <TooltipProvider>
        <Tooltip>
          <TooltipTrigger asChild>{button}</TooltipTrigger>
          <TooltipContent>
            <p>{tooltip}</p>
          </TooltipContent>
        </Tooltip>
      </TooltipProvider>
    );
  }

  return button;
};

export type MessageResponseProps = {
  children?: string | number;
  className?: string;
  isStreaming?: boolean;
  animateByChars?: boolean;
  showStreamingCursor?: boolean;
  disableAutoScroll?: boolean;
  /** 显式指定滚动容器；缺省时向上查找最近的可滚动祖先。 */
  scrollContainer?: HTMLElement | null;
  /** 视觉密度：compact 供思考块等次要内容使用。 */
  density?: "default" | "compact";
};

const toSourceText = (children: MessageResponseProps["children"]): string => {
  if (typeof children === "string") {
    return children;
  }
  if (typeof children === "number") {
    return String(children);
  }
  return "";
};

// 逐字追赶统一走 hooks/useStreamingText（终答/思考/工具入参同一节拍与对齐规则），
// 本文件不再自带第二份实现，避免两处节奏与 reduced-motion 行为漂移。

const SCROLL_THRESHOLD = 80;
const SCROLL_THROTTLE_MS = 80;

/** 滚动容器不写死层级：向上找到第一个可滚动祖先，兼容外层包裹结构变化。 */
const findScrollableAncestor = (element: HTMLElement): HTMLElement | null => {
  let node = element.parentElement;
  while (node) {
    const { overflowY } = getComputedStyle(node);
    if (overflowY === "auto" || overflowY === "scroll") {
      return node;
    }
    node = node.parentElement;
  }
  return null;
};

const useNearBottomAutoScroll = (
  enabled: boolean,
  trigger: string,
  scrollContainer?: HTMLElement | null
) => {
  const containerRef = useRef<HTMLDivElement>(null);
  const lastScrollRef = useRef(0);
  const scrollFrameRef = useRef<number | null>(null);
  const scrollTimerRef = useRef<number | null>(null);
  const scrollTargetRef = useRef<HTMLElement | null>(null);
  const wasEnabledRef = useRef(false);

  useEffect(() => {
    const clearPending = () => {
      if (scrollFrameRef.current !== null) {
        cancelAnimationFrame(scrollFrameRef.current);
        scrollFrameRef.current = null;
      }
      if (scrollTimerRef.current !== null) {
        window.clearTimeout(scrollTimerRef.current);
        scrollTimerRef.current = null;
      }
    };

    clearPending();

    // 流式刚结束时补一次滚动，避免最后一帧内容停在视口下方。
    const justStoppedStreaming = wasEnabledRef.current && !enabled;
    wasEnabledRef.current = enabled;
    if ((!enabled && !justStoppedStreaming) || !containerRef.current) {
      return clearPending;
    }

    const target =
      scrollContainer ??
      (scrollTargetRef.current ??= findScrollableAncestor(containerRef.current));
    if (!target) return clearPending;

    const scrollIfNearBottom = () => {
      const distance =
        target.scrollHeight - target.scrollTop - target.clientHeight;
      if (distance < SCROLL_THRESHOLD) {
        target.scrollTop = target.scrollHeight;
      }
    };

    if (!enabled) {
      scrollIfNearBottom();
      return clearPending;
    }

    const scrollInFrame = () => {
      scrollFrameRef.current = requestAnimationFrame(() => {
        scrollFrameRef.current = null;
        lastScrollRef.current = Date.now();
        scrollIfNearBottom();
      });
    };

    const elapsed = Date.now() - lastScrollRef.current;
    if (elapsed < SCROLL_THROTTLE_MS) {
      // 节流窗口内改为尾随触发，避免直接丢弃最后一次内容更新。
      scrollTimerRef.current = window.setTimeout(
        scrollInFrame,
        SCROLL_THROTTLE_MS - elapsed
      );
    } else {
      scrollInFrame();
    }

    return clearPending;
  }, [enabled, trigger, scrollContainer]);

  return containerRef;
};

export const MessageResponse = memo(
  ({
    className,
    isStreaming = false,
    animateByChars = true,
    showStreamingCursor = true,
    disableAutoScroll = false,
    scrollContainer,
    density = "default",
    children,
  }: MessageResponseProps) => {
    const sourceText = toSourceText(children);
    // Performance: even when `animateByChars=false` (e.g. reasoning content),
    // still throttle updates during streaming so markdown doesn't re-render on every token.
    const shouldStreamThrottle = isStreaming;
    const animatedText = useStreamingText(sourceText, shouldStreamThrottle);
    const renderedText = animateByChars ? animatedText : shouldStreamThrottle ? animatedText : sourceText;
    const containerRef = useNearBottomAutoScroll(
      isStreaming && !disableAutoScroll,
      renderedText,
      scrollContainer
    );

    return (
      <div ref={containerRef} className="size-full">
        {renderedText.trim() ? (
          <MarkdownRenderer
            markDownContent={renderedText}
            isStreaming={isStreaming}
            density={density}
            className={className}
          />
        ) : null}
        {isStreaming && showStreamingCursor && <StreamingCursor />}
      </div>
    );
  },
  (prevProps, nextProps) =>
    prevProps.children === nextProps.children &&
    prevProps.isStreaming === nextProps.isStreaming &&
    prevProps.animateByChars === nextProps.animateByChars &&
    prevProps.showStreamingCursor === nextProps.showStreamingCursor &&
    prevProps.disableAutoScroll === nextProps.disableAutoScroll &&
    prevProps.scrollContainer === nextProps.scrollContainer &&
    prevProps.className === nextProps.className &&
    prevProps.density === nextProps.density
);

MessageResponse.displayName = "MessageResponse";

export type MessageAttachmentProps = HTMLAttributes<HTMLDivElement> & {
  data: FileUIPart;
  className?: string;
  onRemove?: () => void;
};

export function MessageAttachment({
  data,
  className,
  onRemove,
  ...props
}: MessageAttachmentProps) {
  const filename = data.filename || "";
  const mediaType =
    data.mediaType?.startsWith("image/") && data.url ? "image" : "file";
  const isImage = mediaType === "image";
  const attachmentLabel = filename || (isImage ? "Image" : "Attachment");

  return (
    <div
      className={cn(
        "group relative size-24 overflow-hidden rounded-lg",
        className
      )}
      {...props}
    >
      {isImage ? (
        <>
          <img
            alt={filename || "attachment"}
            className="size-full object-cover"
            decoding="async"
            height={100}
            loading="lazy"
            src={data.url}
            width={100}
          />
          {onRemove && (
            <Button
              aria-label="Remove attachment"
              className="absolute top-2 right-2 size-7 rounded-full bg-background/80 p-0 opacity-0 backdrop-blur-sm transition-opacity hover:bg-background group-hover:opacity-100 group-focus-within:opacity-100 focus-visible:opacity-100 [@media(hover:none)]:opacity-100 [&>svg]:size-3"
              onClick={(e) => {
                e.stopPropagation();
                onRemove();
              }}
              type="button"
              variant="ghost"
            >
              <XIcon />
              <span className="sr-only">Remove</span>
            </Button>
          )}
        </>
      ) : (
        <>
          <Tooltip>
            <TooltipTrigger asChild>
              <div className="flex size-full shrink-0 items-center justify-center rounded-lg bg-muted text-muted-foreground">
                <PaperclipIcon className="size-4" />
              </div>
            </TooltipTrigger>
            <TooltipContent>
              <p>{attachmentLabel}</p>
            </TooltipContent>
          </Tooltip>
          {onRemove && (
            <Button
              aria-label="Remove attachment"
              className="absolute top-2 right-2 size-7 shrink-0 rounded-full bg-background/80 p-0 opacity-0 backdrop-blur-sm transition-opacity hover:bg-hover group-hover:opacity-100 group-focus-within:opacity-100 focus-visible:opacity-100 [@media(hover:none)]:opacity-100 [&>svg]:size-3"
              onClick={(e) => {
                e.stopPropagation();
                onRemove();
              }}
              type="button"
              variant="ghost"
            >
              <XIcon />
              <span className="sr-only">Remove</span>
            </Button>
          )}
        </>
      )}
    </div>
  );
}

export type MessageToolbarProps = ComponentProps<"div">;

export const MessageToolbar = ({
  className,
  children,
  ...props
}: MessageToolbarProps) => (
  <div
    className={cn(
      "mt-4 flex w-full items-center justify-between gap-4",
      className
    )}
    {...props}
  >
    {children}
  </div>
);
