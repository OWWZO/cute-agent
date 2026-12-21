"use client";

import { cn } from "@/lib/utils";
import { ArrowDownIcon } from "lucide-react";
import type {
  ComponentProps,
  HTMLAttributes,
  MouseEvent as ReactMouseEvent,
  MouseEventHandler,
} from "react";
import { useCallback } from "react";
import { StickToBottom, useStickToBottomContext } from "use-stick-to-bottom";

export type ConversationProps = ComponentProps<typeof StickToBottom>;

export const Conversation = ({ className, ...props }: ConversationProps) => (
  <StickToBottom
    className={cn("relative flex-1 overflow-y-hidden", className)}
    initial="instant"
    resize="instant"
    role="log"
    {...props}
  />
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

  if (isAtBottom) {
    return null;
  }

  return (
    <button
      {...props}
      type="button"
      className={cn(
        "cute-new-message-pill absolute bottom-4 left-1/2 z-10 -translate-x-1/2",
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
