import { useRef } from "react";
import { BotIcon } from "lucide-react";
import { useDelayedUnmount } from "@/hooks/useDelayedUnmount";
import { DURATION } from "@/lib/motion";
import { cn } from "@/lib/utils";

/**
 * 输入框内的子智能体徽标（移植 ZCode `ConversationBackgroundWorkTrigger` 的智能体分支）。
 * 与右上角「智能体」面板同源（同步 + 后台子 Agent 都算），点击一律把面板切成展开态。
 * 进出场走 cute-presence-x 横向收缩，工具条成员平滑让位；数字变化 pop。
 */
type Props = {
  /** 展示数量：有运行中取运行数，否则取总数 */
  count: number;
  runningCount?: number;
  disabled?: boolean;
  onOpen?: () => void;
};

export default function SubAgentsChip({
  count,
  runningCount = 0,
  disabled,
  onOpen,
}: Props) {
  const present = Boolean(onOpen) && count > 0;
  const presence = useDelayedUnmount(present, DURATION.dropdown * 1000);
  // 退出期间 count 已归零，保留最后一个数字播完收缩，不闪 0。
  const lastCountRef = useRef(count);
  if (count > 0) {
    lastCountRef.current = count;
  }
  if (!presence.mounted) {
    return null;
  }
  const displayCount = count > 0 ? count : lastCountRef.current;
  const title =
    runningCount > 0
      ? `${runningCount} 个子智能体正在运行，点击查看`
      : "查看子智能体";

  return (
    <span
      className="cute-presence-x"
      data-present={!presence.leaving}
      aria-hidden={presence.leaving || undefined}
    >
      <span className="cute-presence-x-inner">
        <button
          type="button"
          disabled={disabled || presence.leaving}
          tabIndex={presence.leaving ? -1 : undefined}
          className={cn(
            "inline-flex h-8 min-w-0 items-center gap-1 whitespace-nowrap rounded-md px-2 text-ui-base font-normal text-foreground transition-colors hover:bg-hover",
            disabled && "cursor-not-allowed opacity-45 hover:bg-transparent"
          )}
          title={title}
          aria-label={title}
          data-testid="sub-agents-composer-chip"
          onClick={onOpen}
        >
          <BotIcon className="size-3.5 shrink-0" />
          <span
            key={displayCount}
            className="cute-count-pop min-w-[1ch] text-center tabular-nums"
          >
            {displayCount}
          </span>
        </button>
      </span>
    </span>
  );
}
