import { memo } from "react";
import { LoaderCircleIcon, ListTree } from "lucide-react";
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
  const items = [...new Set((queries ?? []).filter((item) => item.trim()))];
  const fallbackQuery = query?.trim();
  return (
    <div className="mx-auto flex h-full w-full max-w-2xl flex-col gap-4 px-1 pb-8 pt-2">
      <section className="rounded-2xl border border-[var(--chat-border)]/50 bg-[var(--chat-surface)] px-4 py-4">
        <div className="flex items-start gap-3">
          <div className="mt-0.5 flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border border-[var(--chat-border)]/40 bg-[var(--chat-surface-muted)] text-[var(--chat-text-muted)]">
            <LoaderCircleIcon className="h-5 w-5 animate-spin" strokeWidth={1.75} />
          </div>
          <div className="min-w-0 flex-1">
            <p className="text-ui-sm font-medium text-[var(--chat-text-muted)]">
              深度研究进行中
            </p>
            <p className="mt-1 text-ui-base font-medium leading-snug text-[var(--chat-text)]">
              {items[0] || fallbackQuery || "正在准备研究任务"}
            </p>
            <p className="mt-2 text-ui-caption leading-relaxed text-[var(--chat-text-soft)]">
              {stageDescription(stage)}
            </p>
          </div>
        </div>
        {items.length > 0 ? (
          <div className="mt-4 flex flex-col gap-2">
            <div className="flex items-center gap-1.5 text-ui-xs font-medium text-[var(--chat-text-muted)]">
              <ListTree className="size-3.5" />
              <span>检索方向</span>
            </div>
            {items.map((item, index) => (
              <div
                key={`${item}-${index}`}
                className="flex min-w-0 items-center gap-2 rounded-xl border border-[var(--chat-border)]/40 bg-[var(--chat-surface-soft)] px-3 py-2"
              >
                <LoaderCircleIcon className="size-3.5 shrink-0 animate-spin text-[var(--chat-text-muted)]" />
                <span className="min-w-0 flex-1 truncate text-ui-sm text-[var(--chat-text)]">
                  {item}
                </span>
              </div>
            ))}
          </div>
        ) : null}
      </section>
    </div>
  );
});

DeepSearchProgressPanel.displayName = "DeepSearchProgressPanel";

export default DeepSearchProgressPanel;
