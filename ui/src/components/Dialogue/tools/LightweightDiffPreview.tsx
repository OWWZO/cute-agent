import { useMemo, type ReactNode } from "react";
import {
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";
import { cn } from "@/lib/utils";
import {
  parseLightweightDiffRows,
  type LightweightDiffLineNumbers,
  type LightweightDiffLineParts,
} from "@/lib/patchPreview";

type LightweightDiffPreviewProps = {
  lines: readonly string[];
  showLineNumbers?: boolean;
  wrapLongLines?: boolean;
  fontSizePx?: number;
  /**
   * 行号起点（1 基）。默认 1；read 的行片段要传真实起始行，
   * 否则「智能体读了第 120-140 行」在内联面板里会显示成 1-21。
   */
  firstLineNumber?: number;
  /**
   * 与 lines 等长对齐的真实 old/new 行号（来自 hunk 头双计数器）。
   * 有任意一行带行号就切双 gutter（旧 | 新，增行旧侧留空、删行新侧留空）；
   * 全 null / 不传时退回 firstLineNumber 顺序编号（read 片段、裸 @@ 简化 patch）。
   */
  lineNumbers?: readonly (LightweightDiffLineNumbers | null)[];
  /**
   * 自定义行内容渲染（用于叠加 shiki token）。返回 `undefined` 时回退到纯文本。
   * 注意：**不要**把 unified diff 的 `+/-/空格` 协议 marker 渲染成代码内容 ——
   * 增删只由行底色、3px 状态条和行号着色表达。
   */
  renderLineContent?: (line: LightweightDiffLineParts, index: number) => ReactNode;
  /**
   * 内容级逐行入场：每行按序号依次淡入，增删行额外扫高亮。
   * 只在内联卡（read 片段 / edit diff）开启；右侧大预览不逐行播。
   */
  animateRows?: boolean;
  className?: string;
};

/**
 * 轻量 diff 预览（对齐 ZCode `components/ui/lightweight-diff-preview.tsx`）。
 *
 * 不使用 `@pierre/diffs`：内联挂在聊天消息里时，它的 Shadow DOM 汇总渲染会把
 * 主线程压住，展开即掉帧。这里只画行级底色 + 左侧状态条 + 行号 gutter，
 * 语法高亮由 `EditInlineDiffContent` 异步补 shiki token。
 */
export function LightweightDiffPreview({
  lines,
  showLineNumbers = true,
  wrapLongLines = true,
  fontSizePx = 12,
  firstLineNumber = 1,
  lineNumbers,
  renderLineContent,
  animateRows = false,
  className,
}: LightweightDiffPreviewProps) {
  // lines 由上游 useMemo 稳定传入；这里再按引用缓存解析结果，
  // 父组件因高亮 token / 主题切换重渲染时不再重复解析全部行。
  const rows = useMemo(
    () => parseLightweightDiffRows(lines, lineNumbers),
    [lines, lineNumbers]
  );
  const dualGutter = rows.some(
    (row) =>
      row.kind === "line" &&
      row.lineNumbers !== null &&
      (row.lineNumbers.oldLineNumber !== null ||
        row.lineNumbers.newLineNumber !== null)
  );

  return (
    <div
      className={cn("cute-diff-view", wrapLongLines ? "is-wrap" : "is-nowrap", className)}
      data-testid="inline-diff-preview"
    >
      <div className="cute-diff-scroll" style={{ fontSize: fontSizePx }}>
        {rows.map((row, index) => {
          if (row.kind === "omitted") {
            return (
              <div className="cute-diff-omitted" key={`omitted-${index}`}>
                已省略 {row.omittedLineCount} 行
              </div>
            );
          }

          const { parts } = row;
          let lineStatusLabel = "";
          if (parts.kind === "added") {
            lineStatusLabel = "新增";
          } else if (parts.kind === "removed") {
            lineStatusLabel = "删除";
          }
          return (
            <div
              className={cn(
                "cute-diff-row",
                `is-${parts.kind}`,
                animateRows && TOOL_CONTENT_IN_CLASS
              )}
              style={animateRows ? toolStaggerStyle(index) : undefined}
              key={`${index}-${parts.raw}`}
            >
              {showLineNumbers ? (
                dualGutter ? (
                  <span
                    className="cute-diff-gutter is-dual"
                    aria-hidden="true"
                    data-testid="diff-dual-gutter"
                  >
                    <span className="cute-diff-gutter-num">
                      {row.lineNumbers?.oldLineNumber ?? ""}
                    </span>
                    <span className="cute-diff-gutter-num">
                      {row.lineNumbers?.newLineNumber ?? ""}
                    </span>
                  </span>
                ) : (
                  <span className="cute-diff-gutter" aria-hidden="true">
                    {firstLineNumber + index}
                  </span>
                )
              ) : null}
              {lineStatusLabel ? (
                <span className="sr-only">{lineStatusLabel}</span>
              ) : null}
              <code className="cute-diff-code">
                {renderLineContent?.(parts, index) ?? (parts.content || " ")}
              </code>
            </div>
          );
        })}
      </div>
    </div>
  );
}
