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

import {
  DeepSearchDomainChips,
  DeepSearchStageRail,
} from "@/components/DeepSearchProcess";
import { DEEP_SEARCH_PREVIEW_ENTER, useEnterTransition } from "@/lib/motion";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import {
  deepSearchChapterIterationStats,
  deepSearchStopReasonLabel,
} from "@/utils/deepSearch";
import { useToolEntranceAnimation } from "./tools/useToolEntranceAnimation";

/**
 * 时间线内联的深度搜索卡。
 *
 * <p>对话区只保留可点击的工具卡，不内联来源、章节正文或报告正文；
 * 这些内容统一由右侧工作区按工具行身份渲染。</p>
 *
 * <p>形态（Apple 分组列表）：章节不再一张张独立描边大卡——那会让
 * 每章都像一个独立工具、状态 pill 与副标题还重复说同一件事。
 * 改为一个 inset grouped list：组头拆两行（深度研究+状态/进度一行，
 * 查询词单独一行截断），下面章节行以 hairline 分隔；行内状态图标在
 * 标题前，副行只报真实数据（迭代轮数、迭代新增/筛除来源、停止原因），
 * 没有的数据不编。进行中时组头下有阶段轨与已抓取站点 chips，
 * 让大规模爬取的过程看得见；完成态收起过程，只留结果。</p>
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
          <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-[11px] bg-hover text-chat-text-muted">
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
        {view.loading || view.resultCount > 0 ? (
          <div className="mt-3.5 flex flex-col gap-3 border-t border-chat-border/40 pt-3.5">
            <DeepSearchStageRail stage={view.stage} loading={view.loading} />
            <DeepSearchDomainChips
              urls={(view.sources ?? []).map((source) => source.url)}
              sourceCount={view.resultCount}
              loading={view.loading}
            />
          </div>
        ) : null}
      </motion.div>
    );
  }

  const doneCount = chapters.filter((chapter) => chapter.summary).length;
  const chapterStats = chapters.map((chapter) =>
    deepSearchChapterIterationStats(chapter)
  );
  const totalDropped = chapterStats.reduce(
    (sum, stat) => sum + stat.droppedSources,
    0
  );
  const progressPercent = chapters.length
    ? Math.round((doneCount / chapters.length) * 100)
    : 0;
  const domainUrls = [
    ...(view.sources ?? []).map((source) => source.url),
    ...chapters.flatMap((chapter) =>
      (chapter.iterations ?? []).flatMap((iteration) =>
        (iteration.addedSources ?? []).map((source) => source.url)
      )
    ),
  ];

  return (
    <motion.div
      initial={shouldAnimateEntrance ? { opacity: 0, y: 8 } : false}
      animate={{ opacity: 1, y: 0 }}
      transition={enterTransition}
      className="mt-2"
      data-testid="deep-search-chapter-group"
    >
      {/* 组头两行：第一行研究名+状态/进度，第二行查询词独占截断 */}
      <div className="px-1 pb-2">
        <div className="flex items-baseline gap-2">
          <span className="shrink-0 whitespace-nowrap text-ui-sm font-normal text-chat-text-soft">
            深度研究
          </span>
          <span className="ml-auto shrink-0 text-ui-sm tabular-nums text-chat-text-muted">
            {doneCount}/{chapters.length} 章 · {view.statusLabel}
            {view.resultCount > 0 ? ` · ${view.resultCount} 条来源` : ""}
            {totalDropped > 0 ? ` · 筛除 ${totalDropped} 条` : ""}
          </span>
        </div>
        <p className="mt-0.5 truncate text-ui-sm text-chat-text-muted">
          {view.query}
        </p>
        <div
          className="mt-2 h-0.5 overflow-hidden rounded-full bg-hover"
          role="progressbar"
          aria-valuenow={progressPercent}
          aria-valuemin={0}
          aria-valuemax={100}
          aria-label="章节完成进度"
        >
          <motion.div
            className="h-full rounded-full bg-[var(--apple-accent)]"
            initial={false}
            animate={{ width: `${progressPercent}%` }}
            transition={enterTransition}
          />
        </div>
        {view.loading ? (
          <div className="mt-3 flex flex-col gap-3">
            <DeepSearchStageRail stage={view.stage} loading={view.loading} />
            <DeepSearchDomainChips
              urls={domainUrls}
              sourceCount={view.resultCount}
              loading={view.loading}
            />
          </div>
        ) : null}
      </div>

      <div className="overflow-hidden rounded-xl border border-chat-border/50 bg-surface-raised">
        {chapters.map((chapter, index) => {
          const chapterId =
            chapter.chapterId || chapter.title || `chapter-${index + 1}`;
          const chapterDone = Boolean(chapter.summary);
          const stats = chapterStats[index];
          const stopLabel = deepSearchStopReasonLabel(chapter.stopReason);
          const statusParts = [
            chapterDone
              ? stopLabel || "总结已完成"
              : view.loading
                ? "总结生成中"
                : "待总结",
            stats.rounds > 0 ? `迭代 ${stats.rounds} 轮` : "",
            stats.addedSources > 0
              ? `迭代新增 ${stats.addedSources} 条来源`
              : "",
            stats.droppedSources > 0 ? `筛除 ${stats.droppedSources} 条` : "",
          ].filter(Boolean);
          const generating = !chapterDone && view.loading;
          return (
            <button
              key={`${chapterId}-${index}`}
              type="button"
              className={[
                "relative flex w-full min-w-0 items-center gap-2.5 px-3.5 py-3 text-left",
                "transition-colors duration-[var(--duration-base)] hover:bg-surface active:bg-hover",
                index > 0 ? "border-t border-chat-border/40" : "",
              ].join(" ")}
              onClick={() =>
                onOpenChapter?.(chapterId, chapter.title || "章节")
              }
              aria-label={`${chapter.title || "章节"}，${statusParts.join("，")}，点击在右侧查看`}
              data-testid="deep-search-chapter-card"
            >
              {chapterDone ? (
                <motion.span
                  initial={view.loading ? { scale: 0.6, opacity: 0 } : false}
                  animate={{ scale: 1, opacity: 1 }}
                  transition={enterTransition}
                  className="shrink-0"
                  aria-hidden
                >
                  <CheckCircle2Icon className="size-4 text-status-success-text" />
                </motion.span>
              ) : generating ? (
                <Spinner
                  className="size-4 shrink-0 text-chat-text-muted"
                  aria-hidden
                />
              ) : (
                <CircleDashedIcon
                  className="size-4 shrink-0 text-chat-text-muted"
                  aria-hidden
                />
              )}
              <span className="min-w-0 flex-1">
                <span className="block truncate text-ui-base font-normal leading-snug text-chat-text">
                  <span className="mr-1.5 text-ui-sm tabular-nums text-chat-text-muted">
                    {index + 1}
                  </span>
                  {chapter.title}
                </span>
                <span className="mt-0.5 block truncate text-ui-sm tabular-nums text-chat-text-soft">
                  {statusParts.join(" · ")}
                </span>
              </span>
              <ChevronRightIcon
                className="size-4 shrink-0 text-chat-text-muted"
                aria-hidden
              />
              {generating ? (
                <span
                  className="absolute inset-x-3.5 bottom-0 h-0.5 overflow-hidden rounded-full bg-hover"
                  aria-hidden
                >
                  <span className="block h-full w-1/3 animate-pulse rounded-full bg-[var(--apple-accent)] motion-reduce:animate-none" />
                </span>
              ) : null}
            </button>
          );
        })}
      </div>
    </motion.div>
  );
});

DeepSearchPreviewItem.displayName = "DeepSearchPreviewItem";
