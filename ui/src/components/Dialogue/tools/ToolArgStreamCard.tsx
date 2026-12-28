import { useId, useRef, type ReactNode } from "react";
import { ChevronRightIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import { FlipMetricValue } from "./FlipMetricValue";
import { ToolArgStreamPreview } from "./ToolArgStreamPreview";
import {
  clampToolStreamChipMetric,
  formatToolStreamChipMetric,
  type ToolStreamChipMetric,
} from "./toolStreamPreview";
import { useToolCardOpen } from "./useToolCardOpen";

type ToolArgStreamCardProps = {
  icon: ReactNode;
  /** 类别标签（ZCode `kindLabel`）：Bash / Read / Edit … */
  name: string;
  /** 摘要行补充说明：路径 / 命令前缀 */
  summary?: string;
  /** 摘要行尾部的生成计数（已生成 N 行 / N 字），数字走 FlipMetricValue 跳动 */
  chipMetric?: ToolStreamChipMetric;
  /** 展开预览正文：调用方已解码的 content，或解码不出时的累计入参原文回退 */
  text: string;
  /** text 是否为解码后的正文（是则标签报「内容」且不再按 JSON 格式化） */
  textIsDecodedBody?: boolean;
  /** 入参是否仍在流式生成 */
  streaming: boolean;
  /** 参数是否被安全截断 */
  truncated?: boolean;
  testId?: string;
};
/**
 * 工具入参流卡：工具执行期间铺在时间线里的入参预览。
 *
 * 默认**折叠** —— 入参属于调用细节，用户先看「调用了什么」，要看传参再点头部展开。
 * 这与工具执行完成后的卡片折叠态是同一口径（参数永远不自己摊开）。
 *
 * 头部整行可点：与工具卡（`ToolRow`）的展开手势一致，右箭头同步旋转。
 * 折叠态靠 chip 计数报进度：已生成多少行 / 字，数字只增不减地翻页跳动。
 */
export function ToolArgStreamCard({
  icon,
  name,
  summary = "",
  chipMetric,
  text,
  textIsDecodedBody = false,
  streaming,
  truncated = false,
  testId,
}: ToolArgStreamCardProps) {
  const [open, setOpen] = useToolCardOpen(testId ?? "", false);
  // aria-controls 指向展开区的 id：只在展开时挂，收起时不引用不存在的节点。
  const bodyId = useId();
  // 计数钳制：同单位只增不减。渲染期更新 ref 是幂等的 max，
  // 保证这一帧就不回退（effect 里补钳会先闪一帧小数字）。
  const clampedMetricRef = useRef<ToolStreamChipMetric | null>(null);
  if (chipMetric) {
    clampedMetricRef.current = clampToolStreamChipMetric(
      clampedMetricRef.current,
      chipMetric
    );
  }
  const clampedMetric = chipMetric ? clampedMetricRef.current : null;
  return (
    <div
      className={cn("cute-tool-arg-stream", open && "is-open")}
      data-testid={testId}
    >
      <button
        type="button"
        className="cute-tool-arg-stream-head"
        aria-expanded={open}
        aria-controls={open ? bodyId : undefined}
        aria-label={open ? "收起工具入参" : "展开工具入参"}
        onClick={() => setOpen((v) => !v)}
      >
        <span className="cute-tool-arg-stream-glyph">{icon}</span>
        <span className="cute-tool-arg-stream-name">{name}</span>
        {summary ? (
          <span className="cute-tool-arg-stream-meta" title={summary}>
            {summary}
          </span>
        ) : null}
        {clampedMetric ? (
          <span
            className="cute-tool-arg-stream-chip"
            data-testid="tool-arg-stream-chip"
            title={formatToolStreamChipMetric(clampedMetric)}
          >
            {clampedMetric.kind === "pending" ? (
              formatToolStreamChipMetric(clampedMetric)
            ) : (
              <>
                已生成{" "}
                <FlipMetricValue value={String(clampedMetric.value)} />{" "}
                {clampedMetric.kind === "lines" ? "行" : "字"}
              </>
            )}
          </span>
        ) : null}
        <ChevronRightIcon
          className={cn(
            "cute-tool-arg-stream-chevron size-3.5 shrink-0 transition-transform duration-[var(--duration-base)] ease-out",
            open ? "rotate-90" : "rotate-0"
          )}
        />
      </button>
      {open ? (
        <div id={bodyId}>
          <ToolArgStreamPreview
            text={text}
            label={textIsDecodedBody ? "内容" : "参数"}
            streaming={streaming}
            truncated={truncated}
            formatJson={!textIsDecodedBody}
            prominent
          />
        </div>
      ) : null}
    </div>
  );
}