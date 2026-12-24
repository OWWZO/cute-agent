import { WrapText } from "lucide-react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";

interface CodeWrapToggleProps {
  wrap: boolean;
  onToggle: () => void;
  className?: string;
}

/**
 * 代码预览的「自动换行」开关。
 *
 * 做成图标按钮而不是文字分段控件：它要浮在代码区右上角，必须足够小、
 * 且不与 `PreviewModeToggle`（预览/源码）抢视觉重心。
 *
 * 视觉与 `PreviewModeToggle` 同源（同一套 `--chat-*` token、同样的圆角与
 * 选中态），保证同一块面板里的控件观感一致。
 */
export function CodeWrapToggle(props: CodeWrapToggleProps) {
  const { wrap, onToggle, className } = props;
  const label = wrap ? "自动换行：已开启" : "自动换行：已关闭";

  return (
    <SimpleTooltip label={label}>
    <button
      type="button"
      aria-pressed={wrap}
      aria-label="自动换行"
      onClick={onToggle}
      className={cn(
        "inline-flex h-7 w-7 items-center justify-center rounded-md border border-chat-border/60 shadow-sm backdrop-blur transition-colors",
        wrap
          ? "bg-chat-surface text-chat-text"
          : "bg-chat-surface/90 text-chat-text-muted hover:text-chat-text",
        className
      )}
    >
      <WrapText className="h-3.5 w-3.5" />
    </button>
    </SimpleTooltip>
  );
}

export default CodeWrapToggle;
