import { memo } from "react";
import { motion } from "motion/react";
import { FileTextIcon, LoaderCircleIcon, SearchIcon } from "lucide-react";

import { DEEP_SEARCH_PREVIEW_ENTER } from "@/lib/motion";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import { useToolEntranceAnimation } from "./tools/useToolEntranceAnimation";

/**
 * 时间线内联的深度搜索卡。
 *
 * <p>点击只上抛行身份（`rowId`），右侧面板由宿主按 canonical 行回找，
 * 不再携带旧任务快照。</p>
 */
export const DeepSearchPreviewItem = memo(function DeepSearchPreviewItem({
  view,
  rowId,
  running,
  onOpen,
  animateEntrance = true,
}: {
  view: DeepSearchTimelineCardModel | undefined;
  rowId: string;
  running: boolean;
  onOpen?: (rowId: string) => void;
  animateEntrance?: boolean;
}) {
  const shouldAnimateEntrance = useToolEntranceAnimation(
    rowId,
    running && animateEntrance
  );

  if (!view) {
    return null;
  }

  const clickable = view.interactive && Boolean(onOpen);
  const handleClick = () => {
    if (clickable) {
      onOpen?.(rowId);
    }
  };

  return (
    <motion.div
      initial={
        shouldAnimateEntrance
          ? {
              opacity: 0,
              y: 8,
            }
          : false
      }
      animate={{
        opacity: 1,
        y: 0,
      }}
      transition={DEEP_SEARCH_PREVIEW_ENTER}
      className={[
        "mt-2 overflow-hidden rounded-2xl border border-[var(--chat-border)]/50",
        "bg-white px-4 py-3 ring-0",
        clickable
          ? "cursor-pointer transition-colors duration-200 hover:bg-surface"
          : "",
      ].join(" ")}
      onClick={handleClick}
      onKeyDown={(event) => {
        if (!clickable) {
          return;
        }
        if (event.key === "Enter" || event.key === " ") {
          event.preventDefault();
          handleClick();
        }
      }}
      role={clickable ? "button" : undefined}
      tabIndex={clickable ? 0 : undefined}
    >
      <div className="flex items-start gap-3">
        <div className="mt-0.5 flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--chat-border)]/40 bg-hover text-[var(--chat-text-muted)]">
          {view.loading ? (
            <LoaderCircleIcon className="size-4 animate-spin" />
          ) : view.stage === "report" ? (
            <FileTextIcon className="size-4" />
          ) : (
            <SearchIcon className="size-4" />
          )}
        </div>
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-2">
            <span className="truncate text-ui-base font-medium leading-snug tracking-[-0.01em] text-[var(--chat-text)]">
              {view.query}
            </span>
            <span className="inline-flex shrink-0 items-center rounded-full border border-[var(--chat-border)]/40 bg-hover px-2 py-0.5 text-ui-xs font-medium text-[var(--chat-text-muted)]">
              {view.statusLabel}
            </span>
          </div>
          <p className="mt-1 text-ui-sm leading-relaxed text-[var(--chat-text-soft)]">
            {view.description}
          </p>
        </div>
      </div>
    </motion.div>
  );
});

DeepSearchPreviewItem.displayName = "DeepSearchPreviewItem";
