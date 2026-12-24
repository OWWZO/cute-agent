import { FC, useCallback, useState } from "react";
import {
  MessageActions,
  MessageAction,
} from "@/components/ai-elements/message";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import {
  ClipboardCheckIcon,
  Undo2Icon,
  MoreHorizontalIcon,
  RotateCcwIcon,
} from "lucide-react";
import { cn } from "@/lib/utils";
import {
  COPY_FEEDBACK_MS,
  CopyFeedbackIcon,
} from "@/components/CopyFeedbackIcon";
import { copyToClipboard } from "@/utils";
import { preloadWorkspaceView } from "@/router/preload";
export type MessageToolbarProps = {
  response?: string;
  /** Kimi 式：撤销本轮并回填输入框 */
  onUndo?: () => void;
  /** 对齐 kimi-web a-msg-ft：终答脚常显，不依赖 hover */
  alwaysVisible?: boolean;
  /** 打开单次任务复盘 */
  onReview?: () => void;
  /** 回放本轮执行轨迹（只读展示，不重新执行） */
  onReplay?: () => void;
  replayActive?: boolean;
};

export const MessageToolbar: FC<MessageToolbarProps> = ({
  response,
  onUndo,
  alwaysVisible = false,
  onReview,
  onReplay,
  replayActive = false,
}) => {
  const [copied, setCopied] = useState(false);

  const handleCopy = useCallback(() => {
    if (!response) {
      return;
    }

    void copyToClipboard(response).then((ok) => {
      if (!ok) return;
      setCopied(true);
      setTimeout(() => setCopied(false), COPY_FEEDBACK_MS);
    });
  }, [response]);

  if (!response && !onUndo && !onReview && !onReplay) {
    return null;
  }

  return (
    <MessageActions className={cn("mt-2", alwaysVisible && "opacity-100")}>
      {response ? (
        <MessageAction tooltip="复制" onClick={handleCopy}>
          <CopyFeedbackIcon copied={copied} />
        </MessageAction>
      ) : null}
      {onUndo ? (
        <MessageAction tooltip="撤销并编辑" onClick={onUndo}>
          <Undo2Icon className="size-4" />
        </MessageAction>
      ) : null}
      {onReview ? (
        <MessageAction tooltip="复盘这次任务" onClick={onReview} onMouseEnter={() => void preloadWorkspaceView("task-review")} onFocus={() => void preloadWorkspaceView("task-review")}>
          <ClipboardCheckIcon className="size-4" />
        </MessageAction>
      ) : null}
      {onReplay ? (
        <MessageAction
          tooltip={replayActive ? "重新回放本轮执行轨迹" : "回放本轮执行轨迹"}
          onClick={onReplay}
        >
          <RotateCcwIcon className="size-4" />
        </MessageAction>
      ) : null}
      {response ? (
        <DropdownMenu>
          <DropdownMenuTrigger asChild>
            <MessageAction tooltip="更多">
              <MoreHorizontalIcon className="size-4" />
            </MessageAction>
          </DropdownMenuTrigger>
          <DropdownMenuContent align="start">
            <DropdownMenuItem onClick={handleCopy}>复制原文</DropdownMenuItem>
            {onUndo ? (
              <DropdownMenuItem onClick={onUndo}>撤销并编辑</DropdownMenuItem>
            ) : null}
            {onReview ? (
              <DropdownMenuItem onClick={onReview}>复盘这次任务</DropdownMenuItem>
            ) : null}
            {onReplay ? (
              <DropdownMenuItem onClick={onReplay}>
                {replayActive ? "重新回放本轮执行轨迹" : "回放本轮执行轨迹"}
              </DropdownMenuItem>
            ) : null}
          </DropdownMenuContent>
        </DropdownMenu>
      ) : null}
    </MessageActions>
  );
};

MessageToolbar.displayName = "MessageToolbar";
