import { memo } from "react";
import { motion, useReducedMotion } from "motion/react";
import { CheckIcon } from "lucide-react";

import { FlipMetricValue } from "@/components/Dialogue/tools/FlipMetricValue";
import { DURATION, EASE_OUT, staggerDelay } from "@/lib/motion";
import type { DeepSearchStage } from "@/types/deepSearch";
import { deepSearchDomainStats } from "@/utils/deepSearch";

/**
 * DeepResearch 过程可视化（时间线卡与右侧进度面板共用一套语言）。
 *
 * 只画真实状态：阶段来自后端 stage，域名/计数来自已到达的来源 URL，
 * 没有的进度不编百分比。动效克制——新域名淡入上移「亮起」，
 * 计数走既有 FlipMetricValue 翻页，阶段轨填充按真实阶段推进；
 * reduced-motion 时全部退化为静态呈现。
 */

const STAGES: { key: DeepSearchStage; label: string }[] = [
  { key: "extend", label: "拆解问题" },
  { key: "search", label: "并行检索" },
  { key: "chapter_summary", label: "章节总结" },
  { key: "report", label: "生成报告" },
];

export const DeepSearchStageRail = memo(function DeepSearchStageRail({
  stage,
  loading,
}: {
  stage: DeepSearchStage;
  loading: boolean;
}) {
  const reduce = !!useReducedMotion();
  const currentIndex = Math.max(
    0,
    STAGES.findIndex((item) => item.key === stage)
  );
  // 进行中：当前阶段之前的算完成；已落定：当前阶段本身也算完成。
  const doneThrough = loading ? currentIndex - 1 : currentIndex;
  const fillPercent =
    STAGES.length > 1
      ? (Math.max(0, Math.min(doneThrough, STAGES.length - 1)) /
          (STAGES.length - 1)) *
        100
      : 100;

  return (
    <div data-testid="deep-search-stage-rail" aria-label="研究阶段">
      <div className="relative mx-1 h-0.5 rounded-full bg-hover" aria-hidden>
        <motion.div
          className="absolute inset-y-0 left-0 rounded-full bg-[var(--apple-accent)]"
          initial={false}
          animate={{ width: `${fillPercent}%` }}
          transition={
            reduce
              ? { duration: 0 }
              : { duration: DURATION.slow, ease: EASE_OUT }
          }
        />
      </div>
      <ol className="mt-2 flex items-start justify-between gap-2">
        {STAGES.map((item, index) => {
          const done = index <= doneThrough;
          const current = loading && index === currentIndex;
          return (
            <li
              key={item.key}
              className="flex min-w-0 flex-col items-center gap-1 text-center"
              aria-current={current ? "step" : undefined}
            >
              <span
                className={[
                  "flex size-4 shrink-0 items-center justify-center rounded-full",
                  done
                    ? "bg-[var(--apple-accent)] text-white"
                    : current
                      ? "bg-[var(--apple-accent-soft)]"
                      : "bg-hover",
                ].join(" ")}
                aria-hidden
              >
                {done ? (
                  <CheckIcon className="size-2.5" strokeWidth={3} />
                ) : current ? (
                  <span className="size-1.5 animate-pulse rounded-full bg-[var(--apple-accent)] motion-reduce:animate-none" />
                ) : (
                  <span className="size-1.5 rounded-full bg-chat-text-muted/50" />
                )}
              </span>
              <span
                className={[
                  "whitespace-nowrap text-ui-caption leading-none",
                  current
                    ? "text-chat-text"
                    : done
                      ? "text-chat-text-soft"
                      : "text-chat-text-muted",
                ].join(" ")}
              >
                {item.label}
              </span>
            </li>
          );
        })}
      </ol>
    </div>
  );
});

const MAX_DOMAIN_CHIPS = 8;

export const DeepSearchDomainChips = memo(function DeepSearchDomainChips({
  urls,
  sourceCount,
  loading,
}: {
  urls: string[];
  sourceCount: number;
  loading: boolean;
}) {
  const reduce = !!useReducedMotion();
  const stats = deepSearchDomainStats(urls);
  if (sourceCount <= 0 && stats.length === 0) {
    return null;
  }
  const visible = stats.slice(0, MAX_DOMAIN_CHIPS);
  const hiddenCount = stats.length - visible.length;

  return (
    <div data-testid="deep-search-domains">
      <p className="flex items-center gap-1 text-ui-sm tabular-nums text-chat-text-soft">
        <span>{loading ? "已抓取" : "共"}</span>
        <FlipMetricValue value={String(sourceCount)} />
        <span>条来源</span>
        {stats.length > 0 ? <span>· {stats.length} 个站点</span> : null}
      </p>
      {visible.length > 0 ? (
        <div className="mt-2 flex flex-wrap gap-1.5">
          {visible.map((stat, index) => (
            <motion.span
              key={stat.host}
              initial={reduce ? false : { opacity: 0, y: 4, scale: 0.96 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              transition={{
                duration: reduce ? 0 : DURATION.base,
                delay: reduce ? 0 : staggerDelay(index, 0.03, 0.18),
                ease: EASE_OUT,
              }}
              className="inline-flex max-w-full items-center gap-1 rounded-full bg-hover px-2 py-0.5 text-ui-caption tabular-nums text-chat-text-soft"
            >
              <span className="truncate">{stat.host}</span>
              {stat.count > 1 ? (
                <span className="shrink-0 text-chat-text-muted">
                  ×{stat.count}
                </span>
              ) : null}
            </motion.span>
          ))}
          {hiddenCount > 0 ? (
            <span className="inline-flex items-center rounded-full px-1 py-0.5 text-ui-caption tabular-nums text-chat-text-muted">
              +{hiddenCount} 个站点
            </span>
          ) : null}
        </div>
      ) : null}
    </div>
  );
});
