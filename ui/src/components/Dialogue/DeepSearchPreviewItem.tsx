import { memo } from "react";
import { motion } from "motion/react";
import {
  BookOpenText,
  ChevronRightIcon,
  FileTextIcon,
  LoaderCircleIcon,
  SearchIcon,
} from "lucide-react";

import { DEEP_SEARCH_PREVIEW_ENTER } from "@/lib/motion";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import { deepSearchStopReasonLabel } from "@/utils/deepSearch";
import { useToolEntranceAnimation } from "./tools/useToolEntranceAnimation";

/**
 * 时间线内联的深度搜索卡。
 *
 * <p>对话区只保留可点击的工具卡，不内联来源、章节正文或报告正文；
 * 这些内容统一由右侧工作区按工具行身份渲染。每个章节是一张独立卡片，
 * 点击后打开该章节对应的右侧预览。</p>
 */
export const DeepSearchPreviewItem = memo(function DeepSearchPreviewItem({
  view,
  rowId,
  running,
  onOpen,
  onOpenChapter,
  animateEntrance = true,
}: {
  view: DeepSearchTimelineCardModel | undefined;
  rowId: string;
  running: boolean;
  onOpen?: (rowId: string) => void;
  onOpenChapter?: (chapterId: string, chapterTitle: string) => void;
  animateEntrance?: boolean;
}) {
  const shouldAnimateEntrance = useToolEntranceAnimation(
    rowId,
    running && animateEntrance
  );

  if (!view) {
    return null;
  }

  const chapters = (view.chapters || []).filter(
    (chapter) => chapter.title || chapter.summary
  );
  const showMainCard = chapters.length === 0;
  const clickable = view.interactive && Boolean(onOpen);
  const handleClick = () => {
    if (clickable) {
      onOpen?.(rowId);
    }
  };

  return (
    <div className="flex flex-col gap-2">
      {showMainCard ? (
        <motion.div
        initial={shouldAnimateEntrance ? { opacity: 0, y: 8 } : false}
        animate={{ opacity: 1, y: 0 }}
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
        data-testid="deep-search-tool-card"
      >
        <div className="flex items-center gap-3">
          <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--chat-border)]/40 bg-hover text-[var(--chat-text-muted)]">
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
          {clickable ? (
            <ChevronRightIcon className="size-4 shrink-0 text-[var(--chat-text-muted)]" />
          ) : null}
        </div>
        </motion.div>
      ) : null}

      {chapters.map((chapter, index) => {
        const chapterId =
          chapter.chapterId || chapter.title || `chapter-${index + 1}`;
        const chapterDone = Boolean(chapter.summary);
        const chapterPendingLabel = view.loading ? "生成中" : "待总结";
        const iterationCount = chapter.iterations?.length ?? 0;
        const stopLabel = deepSearchStopReasonLabel(chapter.stopReason);
        return (
          <motion.button
            key={`${chapterId}-${index}`}
            type="button"
            initial={shouldAnimateEntrance ? { opacity: 0, y: 8 } : false}
            animate={{ opacity: 1, y: 0 }}
            transition={DEEP_SEARCH_PREVIEW_ENTER}
            className={[
              showMainCard ? "ml-6" : "",
              "flex min-w-0 items-center gap-3 rounded-2xl border border-[var(--chat-border)]/50 bg-white px-4 py-3 text-left transition-colors duration-200 hover:bg-surface",
            ].join(" ")}
            onClick={() => onOpenChapter?.(chapterId, chapter.title || "章节")}
            data-testid="deep-search-chapter-card"
          >
            <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl border border-[var(--chat-border)]/40 bg-hover text-[var(--chat-text-muted)]">
              {view.loading && !chapterDone ? (
                <LoaderCircleIcon className="size-3.5 animate-spin" />
              ) : (
                <BookOpenText className="size-3.5" />
              )}
            </div>
            <div className="min-w-0 flex-1">
              <p className="truncate text-ui-sm font-medium text-[var(--chat-text)]">
                {chapter.title}
              </p>
              <p className="mt-0.5 truncate text-ui-xs text-[var(--chat-text-soft)]">
                {chapterDone
                  ? stopLabel || "章节总结已完成，点击在右侧查看。"
                  : view.loading
                    ? "章节总结生成中，点击在右侧查看来源。"
                    : "该章节暂无总结，点击在右侧查看来源。"}
              </p>
            </div>
            {iterationCount > 0 ? (
              <span className="shrink-0 rounded-full border border-[var(--chat-border)]/40 bg-hover px-2 py-0.5 text-ui-xs font-medium text-[var(--chat-text-muted)]">
                已迭代 {iterationCount} 轮
              </span>
            ) : null}
            <span className="shrink-0 rounded-full border border-[var(--chat-border)]/40 bg-hover px-2 py-0.5 text-ui-xs font-medium text-[var(--chat-text-muted)]">
              {chapterDone ? "已完成" : chapterPendingLabel}
            </span>
            <ChevronRightIcon className="size-4 shrink-0 text-[var(--chat-text-muted)]" />
          </motion.button>
        );
      })}
    </div>
  );
});

DeepSearchPreviewItem.displayName = "DeepSearchPreviewItem";
