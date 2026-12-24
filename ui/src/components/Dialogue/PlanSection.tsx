import { FC, memo } from "react";
import { motion } from "motion/react";
import { Layers } from "lucide-react";
import { enterTransition, staggerDelay, useMotionConfig } from "@/lib/motion";

export type PlanSectionProps = {
  plan?: CHAT.Plan;
  versionLabel?: string;
  onPrev?: () => void;
  onNext?: () => void;
  canPrev?: boolean;
  canNext?: boolean;
  staticSnapshot?: boolean;
};

const resolvePlanStepDetail = (
  plan: CHAT.Plan,
  index: number
) => {
  if (!plan) {
    return "";
  }

  // stage 与 step 相同表示没有额外说明，避免重复渲染同一段文本。
  if (
    Array.isArray(plan.stages) &&
    Array.isArray(plan.steps) &&
    plan.stages[index] === plan.steps[index]
  ) {
    return "";
  }

  return plan.steps[index] || "";
};

/** 进度徽标与历史快照共用同一套容器样式。 */
const PLAN_PROGRESS_BADGE_CLASS =
  "shrink-0 rounded-full bg-chat-surface px-3 py-1 text-ui-sm font-normal text-chat-text-soft";

const resolvePlanStepTone = (status?: string) => {
  // 状态只决定颜色、圆点和文案，未知值按未开始处理以保持安全默认值。
  switch (status) {
    case "completed":
      return {
        badgeClass: "bg-chat-accent/10 text-chat-accent",
        dotClass: "bg-chat-accent",
        label: "已完成",
      };
    case "in_progress":
      return {
        badgeClass: "bg-hover text-foreground-subtle",
        dotClass: "bg-foreground-subtle",
        label: "进行中",
      };
    default:
      return {
        badgeClass: "bg-chat-surface-muted text-chat-text-muted",
        dotClass: "bg-chat-text-muted",
        label: "未开始",
      };
  }
};

/**
 * 步骤入场只首次：时间线虚拟列表滚动重挂载时，已见过的步骤
 * 不再重播交错入场。模块级集合跨挂载保留，上限防无限增长。
 */
const seenPlanStepKeys = new Set<string>();

export const PlanSection: FC<PlanSectionProps> = memo(({
  plan,
  versionLabel,
  onPrev,
  onNext,
  canPrev,
  canNext,
  staticSnapshot = false,
}) => {
  const { reduce } = useMotionConfig();
  if (!plan || !plan.stages.length) {
    return null;
  }

  const completedCount = plan.stepStatus.filter(
    (status) => status === "completed"
  ).length;

  return (
    <motion.div
      initial={{
        opacity: 0,
        y: 10
      }}
      animate={{
        opacity: 1,
        y: 0
      }}
      transition={enterTransition(reduce)}
      className="overflow-hidden rounded-xl bg-chat-surface-soft/60 px-4 py-4 ring-0"
    >
      <div className="mb-4 flex items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-chat-surface/95 text-chat-text-soft">
            <Layers className="h-5 w-5" strokeWidth={1.75} />
          </div>
          <div className="min-w-0">
            <p className="text-ui-caption font-semibold uppercase tracking-[0.12em] text-chat-text-soft">
              研究路线
            </p>
            <p className="font-sans text-ui-lg font-semibold leading-snug text-chat-text">
              {plan.title}
            </p>
          </div>
        </div>
        <div className="flex items-center gap-2">
          {versionLabel ? (
            <div className="inline-flex items-center gap-1 rounded-full bg-chat-surface px-2 py-1 text-ui-xs font-normal text-chat-text-soft">
              <button
                type="button"
                className="rounded px-1 disabled:opacity-40"
                onClick={onPrev}
                disabled={!canPrev}
              >
                {"<"}
              </button>
              <span>{versionLabel}</span>
              <button
                type="button"
                className="rounded px-1 disabled:opacity-40"
                onClick={onNext}
                disabled={!canNext}
              >
                {">"}
              </button>
            </div>
          ) : null}
          <div className={PLAN_PROGRESS_BADGE_CLASS}>
            {!staticSnapshot
              ? `${completedCount}/${plan.stages.length}`
              : "历史快照"}
          </div>
        </div>
      </div>
      <div className="">
        {plan.stages.map((stage, index) => {
          const status = plan.stepStatus[index];
          const tone = resolvePlanStepTone(status);
          const stepDetail = resolvePlanStepDetail(plan, index);
          const stepKey = `${plan.title}:${stage}-${index}`;
          const firstEntrance = !seenPlanStepKeys.has(stepKey);
          if (firstEntrance) {
            if (seenPlanStepKeys.size > 500) {
              seenPlanStepKeys.clear();
            }
            seenPlanStepKeys.add(stepKey);
          }

          return (
            <motion.div
              key={`${stage}-${index}`}
              initial={
                firstEntrance
                  ? {
                      opacity: 0,
                      x: -6
                    }
                  : false
              }
              animate={{
                opacity: 1,
                x: 0
              }}
              transition={enterTransition(
                reduce,
                undefined,
                staggerDelay(index, 0.06, 0.36)
              )}
              className="border-t border-chat-border/50 px-1 py-3 first:border-t-0"
            >
              <div className="flex items-start gap-3">
                <span className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-sm bg-chat-surface-muted text-ui-sm font-semibold tabular-nums text-chat-text-soft">
                  {index + 1}
                </span>
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2">
                    <span className="text-ui-base font-normal leading-snug tracking-[-0.01em] text-chat-text">
                      {stage}
                    </span>
                    {!staticSnapshot ? (
                      <span
                        className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-ui-xs font-normal ${tone.badgeClass}`}
                      >
                        <span className={`h-1.5 w-1.5 rounded-full ${tone.dotClass}`}></span>
                        {tone.label}
                      </span>
                    ) : null}
                  </div>
                  {stepDetail ? (
                    <p className="mt-2 text-ui-caption leading-relaxed text-chat-text-soft">
                      {stepDetail}
                    </p>
                  ) : null}
                </div>
              </div>
            </motion.div>
          );
        })}
      </div>
    </motion.div>
  );
});

PlanSection.displayName = "PlanSection";
