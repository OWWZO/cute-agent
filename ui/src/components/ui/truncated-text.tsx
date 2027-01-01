import * as React from "react";

import { SimpleTooltip } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";

/**
 * 中间截断的尾部保留规则（DESIGN §22.5/029）：文件名保留扩展名与
 * 扩展名前最后几个字，会话名/标识保留末几位——尾部省略号截掉的
 * 正是区分同前缀条目的部分。按字素簇切，不截在 emoji 序列中间。
 */
export function splitMiddleTruncation(text: string): {
  head: string;
  tail: string;
} {
  const graphemes =
    typeof Intl !== "undefined" && "Segmenter" in Intl
      ? Array.from(
          new Intl.Segmenter(undefined, { granularity: "grapheme" }).segment(
            text
          ),
          (part) => part.segment
        )
      : Array.from(text);
  const extMatch = text.match(/\.[A-Za-z0-9]{1,10}$/);
  const extLength = extMatch ? Array.from(extMatch[0]).length : 0;
  const tailLength = extLength > 0 ? extLength + 4 : 6;
  // 太短不切：头部至少留 4 个字素，否则中间截断没有意义。
  if (graphemes.length <= tailLength + 4) {
    return { head: text, tail: "" };
  }
  return {
    head: graphemes.slice(0, -tailLength).join(""),
    tail: graphemes.slice(-tailLength).join(""),
  };
}

/**
 * 中间截断文本：头部 flex 截断（省略号落在中间），尾部完整保留；
 * 放得下时原样显示。真被截断才出全文 Tooltip（500ms 首开、组内
 * 立即，走 SimpleTooltip/TooltipProvider 统一节拍），放得下永不
 * 弹。全文同时以 sr-only 保留给读屏与按钮无障碍名，视觉层
 * aria-hidden，避免读屏读到截断后的残句。
 */
function TruncatedText({
  text,
  className,
  tooltipSide = "top",
  tooltipLabel,
}: {
  text: string;
  className?: string;
  tooltipSide?: React.ComponentProps<typeof SimpleTooltip>["side"];
  /**
   * 全文 Tooltip 文案，默认 text；传 false 表示外层表面已有自己的
   * 信息 Tooltip（如文件树行带路径/大小），只借中间截断不叠第二层。
   */
  tooltipLabel?: string | false;
}) {
  const headRef = React.useRef<HTMLSpanElement>(null);
  const [truncated, setTruncated] = React.useState(false);
  const { head, tail } = splitMiddleTruncation(text);

  React.useLayoutEffect(() => {
    const el = headRef.current;
    if (!el) return;
    const measure = () => {
      setTruncated(el.scrollWidth > el.clientWidth + 1);
    };
    measure();
    if (typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, [text]);

  return (
    <SimpleTooltip
      label={tooltipLabel === false ? text : (tooltipLabel ?? text)}
      side={tooltipSide}
      suppressed={!truncated || tooltipLabel === false}
    >
      <span
        data-slot="truncated-text"
        data-truncated={truncated || undefined}
        aria-label={text}
        className={cn("flex min-w-0 items-baseline", className)}
      >
        <span className="sr-only">{text}</span>
        <span
          ref={headRef}
          aria-hidden="true"
          className="min-w-0 truncate"
        >
          {head}
        </span>
        {tail ? (
          <span aria-hidden="true" className="shrink-0 whitespace-nowrap">
            {tail}
          </span>
        ) : null}
      </span>
    </SimpleTooltip>
  );
}

export { TruncatedText };
