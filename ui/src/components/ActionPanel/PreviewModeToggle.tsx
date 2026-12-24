import { Code2, Eye, type LucideIcon } from "lucide-react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";

export type PreviewViewMode = "preview" | "source";

interface PreviewModeToggleProps {
  mode: PreviewViewMode;
  onChange: (mode: PreviewViewMode) => void;
  className?: string;
  previewLabel?: string;
  sourceLabel?: string;
}

/**
 * 「预览 ⇄ 源码」分段切换控件，供 Markdown / SVG 等双模式预览共用。
 */
export function PreviewModeToggle(props: PreviewModeToggleProps) {
  const {
    mode,
    onChange,
    className,
    previewLabel = "预览",
    sourceLabel = "源码",
  } = props;

  const items: Array<{ key: PreviewViewMode; label: string; Icon: LucideIcon }> = [
    { key: "preview", label: previewLabel, Icon: Eye },
    { key: "source", label: sourceLabel, Icon: Code2 },
  ];

  return (
    <div
      role="group"
      aria-label="预览模式"
      className={cn(
        "inline-flex shrink-0 items-center gap-0.5 rounded-lg border border-chat-border/60 bg-chat-surface-muted p-0.5",
        className
      )}
    >
      {items.map(({ key, label, Icon }) => {
        const active = mode === key;
        return (
          <SimpleTooltip key={key} label={label}>
          <button
            type="button"
            aria-pressed={active}
            aria-label={label}
            onClick={() => {
              if (!active) onChange(key);
            }}
            className={cn(
              "inline-flex items-center gap-1 rounded-md px-2 py-1 text-ui-sm transition-colors",
              active
                ? "bg-chat-surface text-chat-text shadow-sm"
                : "text-chat-text-muted hover:text-chat-text"
            )}
          >
            <Icon className="h-3.5 w-3.5" />
            <span className="hidden sm:inline">{label}</span>
          </button>
          </SimpleTooltip>
        );
      })}
    </div>
  );
}

export default PreviewModeToggle;
