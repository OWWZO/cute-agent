import { memo } from "react";
import { Spinner } from "@/components/ui/spinner";
import { motion } from "motion/react";
import {
  CheckCircle2Icon,
  ChevronRightIcon,
  CircleDashedIcon,
  FileTextIcon,
  SearchIcon,
} from "lucide-react";

import { DEEP_SEARCH_PREVIEW_ENTER, useEnterTransition } from "@/lib/motion";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import { deepSearchStopReasonLabel } from "@/utils/deepSearch";
import { useToolEntranceAnimation } from "./tools/useToolEntranceAnimation";

/**
 * 时间线内联的深度搜索卡。
 *
 * <p>对话区只保留可点击的工具卡，不内联来源、章节正文或报告正文；
 * 这些内容统一由右侧工作区按工具行身份渲染。</p>
 *
 * <p>形态（Apple 分组列表）：章节不再一张张独立描边大卡——那会让
 * 每章都像一个独立工具、状态 pill 与副标题还重复说同一件事。
 * 改为一个 inset grouped list：一行安静的组头（深度研究 · N 章 · 状态），
 * 下面章节行以 hairline 分隔；行内只留序号、标题、一行真实状态
 * （完成/生成中/迭代轮数/停止原因），完成用绿色对勾、不用 pill，
 * chevron 本身就是「点开在右侧看」的 affordance，不再写进文案。</p>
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
  const enterTransition = useEnterTransition(DEEP_SEARCH_PREVIEW_ENTER);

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

  if (showMainCard) {
    return (
      <motion.div
        initial={shouldAnimateEntrance ? { opacity: 0, y: 8 } : false}
        animate={{ opacity: 1, y: 0 }}
        transition={enterTransition}
        className={[
          "mt-2 overflow-hidden rounded-xl border border-chat-border/50",
          "bg-surface-raised px-4 py-3",
          clickable
            ? "cursor-pointer transition-colors duration-[var(--duration-base)] hover:bg-surface"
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
          <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-[10px] bg-hover text-chat-text-muted">
            {view.loading ? (
              <Spinner className="size-4" />
            ) : view.stage === "report" ? (
              <FileTextIcon className="size-4" />
            ) : (
              <SearchIcon className="size-4" />
            )}
          </div>
          <div className="min-w-0 flex-1">
            <p className="truncate text-ui-base font-normal leading-snug text-chat-text">
              {view.query}
            </p>
            <p className="mt-0.5 truncate text-ui-sm text-chat-text-soft">
              {view.statusLabel}
              {view.description ? ` · ${view.description}` : ""}
            </p>
          </div>
          {clickable ? (
            <ChevronRightIcon className="size-4 shrink-0 text-chat-text-muted" />
          ) : null}
        </div>
      </motion.div>
    );
  }

  const doneCount = chapters.filter((chapter) => chapter.summary).length;

  return (
    <motion.div
      initial={shouldAnimateEntrance ? { opacity: 0, y: 8 } : false}
      animate={{ opacity: 1, y: 0 }}
      transition={enterTransition}
      className="mt-2"
      data-testid="deep-search-chapter-group"
    >
      {/* 组头：研究是什么、几章、到哪一步——一行说清，不占一张卡 */}
      <div className="flex items-baseline gap-2 px-1 pb-1.5">
        <span className="shrink-0 whitespace-nowrap text-ui-sm font-normal text-chat-text-soft">
          深度研究
        </span>
        <span className="min-w-0 truncate text-ui-sm text-chat-text-muted">
          {view.query}
        </span>
        <span className="ml-auto shrink-0 text-ui-sm tabular-nums text-chat-text-muted">
          {doneCount}/{chapters.length} 章 · {view.statusLabel}
        </span>
      </div>

      <div className="overflow-hidden rounded-xl border border-chat-border/50 bg-surface-raised">
        {chapters.map((chapter, index) => {
          const chapterId =
            chapter.chapterId || chapter.title || `chapter-${index + 1}`;
          const chapterDone = Boolean(chapter.summary);
          const iterationCount = chapter.iterations?.length ?? 0;
          const stopLabel = deepSearchStopReasonLabel(chapter.stopReason);
          const statusParts = [
            chapterDone
              ? stopLabel || "总结已完成"
              : view.loading
                ? "总结生成中"
                : "待总结",
            iterationCount > 0 ? `已迭代 ${iterationCount} 轮` : "",
          ].filter(Boolean);
          return (
            <button
              key={`${chapterId}-${index}`}
              type="button"
              className={[
                "flex w-full min-w-0 items-center gap-3 px-3.5 py-3 text-left",
                "transition-colors duration-[var(--duration-base)] hover:bg-surface active:bg-hover",
                index > 0 ? "border-t border-chat-border/40" : "",
              ].join(" ")}
              onClick={() =>
                onOpenChapter?.(chapterId, chapter.title || "章节")
              }
              aria-label={`${chapter.title || "章节"}，${statusParts.join("，")}，点击在右侧查看`}
              data-testid="deep-search-chapter-card"
            >
              <span className="w-5 shrink-0 text-center text-ui-sm tabular-nums text-chat-text-muted">
                {index + 1}
              </span>
              <span className="min-w-0 flex-1">
                <span className="block truncate text-ui-base font-normal leading-snug text-chat-text">
                  {chapter.title}
                </span>
                <span className="mt-0.5 block truncate text-ui-sm text-chat-text-soft">
                  {statusParts.join(" · ")}
                </span>
              </span>
              {chapterDone ? (
                <CheckCircle2Icon
                  className="size-4 shrink-0 text-status-success-text"
                  aria-hidden
                />
              ) : view.loading ? (
                <Spinner className="size-4 shrink-0 text-chat-text-muted" />
              ) : (
                <CircleDashedIcon
                  className="size-4 shrink-0 text-chat-text-muted"
                  aria-hidden
                />
              )}
              <ChevronRightIcon
                className="size-4 shrink-0 text-chat-text-muted"
                aria-hidden
              />
            </button>
          );
        })}
      </div>
    </motion.div>
  );
});

DeepSearchPreviewItem.displayName = "DeepSearchPreviewItem";
