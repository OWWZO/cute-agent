import { useState, type KeyboardEvent, type MouseEvent } from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { ArrowRightIcon, NotepadTextIcon } from "lucide-react";
import {
  COPY_FEEDBACK_MS,
  CopyFeedbackIcon,
} from "@/components/CopyFeedbackIcon";
import { AssistantMarkdown } from "@/components/cuteui/AssistantMarkdown";
import { copyToClipboard } from "@/utils";
import { toastErrorOnce } from "@/lib/toastActions";

type PlanPreviewCardProps = {
  markdown: string;
  planFilePath?: string;
  onOpenFull?: () => void;
};

function planFileLabel(path: string): string {
  const trimmed = path.trim();
  const parts = trimmed.split(/[\\/]/);
  return parts[parts.length - 1] || trimmed;
}

function isInteractiveDescendant(
  target: EventTarget | null,
  card: HTMLElement
): boolean {
  if (!(target instanceof Element)) return false;
  const interactive = target.closest(
    "button, a, input, textarea, select, [role='button']"
  );
  return interactive !== null && interactive !== card;
}

/**
 * ZCode `switch-mode` 同款只读计划预览卡。
 *
 * <p>时间线里的 ExitPlanMode / plan_approval 共用这一张卡：只展示计划正文、
 * 文件名、复制与“查看完整计划”，不承载审批交互。</p>
 */
export function PlanPreviewCard({
  markdown,
  planFilePath,
  onOpenFull,
}: PlanPreviewCardProps) {
  const [copiedMarkdown, setCopiedMarkdown] = useState<string | null>(null);
  const copied = copiedMarkdown === markdown;

  const handleCardClick = (event: MouseEvent<HTMLElement>) => {
    if (isInteractiveDescendant(event.target, event.currentTarget)) return;
    onOpenFull?.();
  };

  const handleCardKeyDown = (event: KeyboardEvent<HTMLElement>) => {
    if (event.key !== "Enter" && event.key !== " ") return;
    if (isInteractiveDescendant(event.target, event.currentTarget)) return;
    event.preventDefault();
    onOpenFull?.();
  };

  const handleCopy = async () => {
    const ok = await copyToClipboard(markdown);
    if (!ok) {
      toastErrorOnce("复制失败，请手动复制");
      return;
    }
    setCopiedMarkdown(markdown);
    window.setTimeout(() => setCopiedMarkdown(null), COPY_FEEDBACK_MS);
  };

  return (
    <section
      role={onOpenFull ? "button" : undefined}
      tabIndex={onOpenFull ? 0 : undefined}
      aria-label="查看完整计划"
      onClick={handleCardClick}
      onKeyDown={handleCardKeyDown}
      className="group w-full min-w-0 overflow-hidden rounded-xl border border-card-border bg-card text-foreground shadow-xs outline-none transition-colors hover:border-border-hover focus-visible:border-input-border-focused focus-visible:shadow-[var(--focus-ring)]"
    >
      <header className="flex h-10 min-w-0 items-start gap-2 px-4 pt-4">
        <div className="flex shrink-0 items-center gap-2">
          <NotepadTextIcon className="size-4 shrink-0 text-foreground-subtle" />
          <h3 className="text-ui-base font-semibold text-foreground-subtle">
            计划
          </h3>
        </div>
        {planFilePath ? (
          <SimpleTooltip label={planFilePath}>
            <code className="min-w-0 truncate text-ui-sm text-foreground-subtle">
              {planFileLabel(planFilePath)}
            </code>
          </SimpleTooltip>
        ) : null}
        <div className="ml-auto flex shrink-0 items-center gap-1">
          <SimpleTooltip label={copied ? "已复制" : "复制"}>
          <button
            type="button"
            aria-label={copied ? "已复制计划" : "复制计划"}
            className="inline-flex size-7 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-surface hover:text-foreground"
            onClick={(event) => {
              event.stopPropagation();
              handleCopy();
            }}
          >
            <CopyFeedbackIcon copied={copied} className="size-3.5" />
          </button>
          </SimpleTooltip>
        </div>
      </header>
      <div className="relative overflow-hidden">
        <div className="max-h-64 overflow-hidden px-4 pb-12 pt-2 [mask-image:linear-gradient(to_bottom,black_0%,black_30%,transparent_100%)]">
          <AssistantMarkdown
            content={markdown}
            className="min-w-0 break-words text-foreground [&_h1]:text-foreground [&_h2]:text-foreground [&_h3]:text-foreground [&_li]:text-foreground-subtle [&_p]:text-foreground-subtle"
          />
        </div>
        {onOpenFull ? (
          <button
            type="button"
            className="absolute bottom-6 left-1/2 inline-flex h-10 -translate-x-1/2 items-center gap-1.5 rounded-full bg-foreground pl-6 pr-4 text-ui-base font-normal text-background shadow-xs transition-opacity hover:opacity-90"
            onClick={(event) => {
              event.stopPropagation();
              onOpenFull();
            }}
          >
            查看完整计划
            <ArrowRightIcon className="size-4" />
          </button>
        ) : null}
      </div>
    </section>
  );
}
