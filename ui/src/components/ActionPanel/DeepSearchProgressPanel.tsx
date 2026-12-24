import { memo } from "react";
import { motion, useReducedMotion } from "motion/react";
import { ListTree } from "lucide-react";
import { DeepSearchStageRail } from "@/components/DeepSearchProcess";
import { Spinner } from "@/components/ui/spinner";
import { DURATION, EASE_OUT, staggerDelay } from "@/lib/motion";
import type { ToolDisplay } from "@/conversation/protocol/rows";

type DeepSearchStage = NonNullable<
  Extract<ToolDisplay, { kind: "deep_search" }>["stage"]
>;

type DeepSearchProgressPanelProps = {
  stage?: DeepSearchStage;
  query?: string;
  queries?: string[];
};

function stageDescription(stage?: DeepSearchStage): string {
  switch (stage) {
    case "report":
      return "章节研究已完成，正在生成最终报告。";
    case "chapter_summary":
      return "正在整理章节总结与检索来源。";
    case "search":
      return "正在检索相关来源，结果会逐步汇总到这里。";
    default:
      return "正在拆解研究问题，准备并行检索。";
  }
}

const DeepSearchProgressPanel = memo(function DeepSearchProgressPanel({
  stage,
  query,
  queries,
}: DeepSearchProgressPanelProps) {
  const reduce = !!useReducedMotion();
  const items = [...new Set((queries ?? []).filter((item) => item.trim()))];
  const fallbackQuery = query?.trim();
  return (
    <div className="mx-auto flex h-full w-full max-w-2xl flex-col gap-4 px-1 pb-8 pt-2">
      <section>
        <div className="flex items-start gap-3">
          <div className="mt-0.5 flex h-10 w-10 shrink-0 items-center justify-center rounded-[10px] bg-chat-surface-muted text-chat-text-muted">
            <Spinner className="h-5 w-5" strokeWidth={1.75} />
          </div>
          <div className="min-w-0 flex-1">
            <p className="text-ui-sm font-normal text-chat-text-soft">
              深度研究进行中
            </p>
            <p className="mt-1 text-ui-base font-normal leading-snug text-chat-text">
              {items[0] || fallbackQuery || "正在准备研究任务"}
            </p>
            <p className="mt-2 text-ui-caption leading-relaxed text-chat-text-soft">
              {stageDescription(stage)}
            </p>
          </div>
        </div>
        <div className="mt-5">
          <DeepSearchStageRail stage={stage ?? "extend"} loading />
        </div>
        {items.length > 0 ? (
          <div className="mt-6">
            <div className="mb-2 flex items-center gap-1.5 px-1 text-ui-sm font-normal text-chat-text-soft">
              <ListTree className="size-3.5" />
              <span>检索方向</span>
              <span className="tabular-nums text-chat-text-muted">
                {items.length} 个并行
              </span>
            </div>
            <div className="divide-y divide-chat-border/40 overflow-hidden rounded-xl border border-chat-border/50 bg-chat-surface">
            {items.map((item, index) => (
              <motion.div
                key={`${item}-${index}`}
                initial={reduce ? false : { opacity: 0, y: 4 }}
                animate={{ opacity: 1, y: 0 }}
                transition={{
                  duration: reduce ? 0 : DURATION.base,
                  delay: reduce ? 0 : staggerDelay(index),
                  ease: EASE_OUT,
                }}
                className="flex min-w-0 items-center gap-2.5 px-3.5 py-2.5"
              >
                <Spinner className="size-3.5 shrink-0 text-chat-text-muted" />
                <span className="min-w-0 flex-1 truncate text-ui-sm text-chat-text">
                  {item}
                </span>
              </motion.div>
            ))}
            </div>
          </div>
        ) : null}
      </section>
    </div>
  );
});

DeepSearchProgressPanel.displayName = "DeepSearchProgressPanel";

export default DeepSearchProgressPanel;
