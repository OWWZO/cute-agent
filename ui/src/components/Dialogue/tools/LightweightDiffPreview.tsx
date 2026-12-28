import { useEffect, useMemo, useState, type ReactNode } from "react";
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

/** 展开首帧只挂载的行数：240px 视口约 12 行，120 行足够滚动缓冲，
 * 避免 500+ 行 diff 在展开当帧全量建 DOM（实测 515 行约 3092 个标签、
 * 515 个入场动画，grid 高度过渡逐帧重排全部行）。其余行空闲分片补挂。 */
export const DIFF_INITIAL_RENDER_ROWS = 120;
const DIFF_RENDER_CHUNK_ROWS = 160;
/** 逐行入场只播首屏量级：屏外行播动画纯属主线程浪费。 */
export const DIFF_ANIMATE_MAX_ROWS = 24;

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
  // 渐进挂载：首帧 DIFF_INITIAL_RENDER_ROWS 行，其余 requestIdleCallback
  // 分片补齐；未挂载段用等高占位撑住滚动高度，滚动条不跳。
  // visibleCount 只增不减：父组件换新 lines 数组（token 补齐重渲染）不回退。
  const [visibleCount, setVisibleCount] = useState(DIFF_INITIAL_RENDER_ROWS);
  const renderedCount = Math.min(
    Math.max(visibleCount, Math.min(rows.length, DIFF_INITIAL_RENDER_ROWS)),
    rows.length
  );
  useEffect(() => {
    if (renderedCount >= rows.length) return;
    let idleId: number | undefined;
    let timer: number | undefined;
    const grow = () =>
      setVisibleCount((count) => count + DIFF_RENDER_CHUNK_ROWS);
    if (typeof window.requestIdleCallback === "function") {
      idleId = window.requestIdleCallback(grow, { timeout: 120 });
    } else {
      timer = window.setTimeout(grow, 32);
    }
    return () => {
      if (idleId !== undefined) window.cancelIdleCallback(idleId);
      if (timer !== undefined) window.clearTimeout(timer);
    };
  }, [renderedCount, rows.length]);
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
        {rows.slice(0, renderedCount).map((row, index) => {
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
                animateRows && index < DIFF_ANIMATE_MAX_ROWS && TOOL_CONTENT_IN_CLASS
              )}
              style={
                animateRows && index < DIFF_ANIMATE_MAX_ROWS
                  ? toolStaggerStyle(index)
                  : undefined
              }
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
        {renderedCount < rows.length ? (
          <div
            aria-hidden="true"
            data-testid="diff-render-placeholder"
            style={{
              height: (rows.length - renderedCount) * fontSizePx * 1.65,
            }}
          />
        ) : null}
      </div>
    </div>
  );
}
