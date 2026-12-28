import { memo } from "react";
import { SearchIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { formatToolDuration, toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";
import { FlipMetricValue } from "./FlipMetricValue";
import {
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type SearchToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/**
 * workspace_grep / glob / list 卡：主层级是结构化条目列表
 * （路径 / 行号 / 命中文本 / 类型大小 / 计数 + 总数与截断提示），
 * 原始 JSON 降到「调用详情」的原始结果里，不再整坨摊在展开区。
 * 旧帧没有 items 时退回原来的输出块渲染。
 */
export const SearchToolCall = memo(function SearchToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: SearchToolCallProps) {
  const display = model.display.kind === "search" ? model.display : null;
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  const items = display?.items;
  const hasItems = items !== undefined;
  // 有条目 / 入参 / 出参 / 错误才给展开入口；纯摘要行不留一个点开是空的箭头。
  // 2026-12-23 王定版：Glob/Grep/List 调用详情不展示，只留一行摘要；失败仍可展开看错误。
  const expandable = isError && Boolean(model.errorMessage.trim() || model.outputText.trim());
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  if (!display) {
    return null;
  }
  const path = display.path?.trim() ?? "";
  const query = display.query?.trim() ?? "";
  const arg = query || path || "工作区根目录";
  const failureText =
    model.errorMessage || model.outputText || display.query || "";
  const duration = formatToolDuration(model.durationMs, true);
  const totalCount = display.totalCount ?? items?.length;
  // 无匹配只在空块里说一次，标题行不再重复同一句。
  const summary = hasItems
    ? totalCount === 0
      ? null
      : display.mode === "list"
        ? `共 ${totalCount} 个条目`
        : display.matchCount != null && display.matchCount !== totalCount
          ? `共 ${totalCount} 条 · ${display.matchCount} 处匹配`
          : `共 ${totalCount} 条`
    : null;

  return (
    <ToolRow
      status={model.status}
      icon={<SearchIcon className="size-4 shrink-0" />}
      name={toolLabel(model.toolName)}
      arg={arg}
      chipNode={
        hasItems && totalCount != null && totalCount > 0 ? (
          <span
            className="cute-search-count"
            data-testid="search-result-count"
            role="text"
            aria-label={`共 ${totalCount} 条结果`}
          >
            <FlipMetricValue value={String(totalCount)} /> 条
          </span>
        ) : undefined
      }
      animateSummary={isRunning}
      statusTitle={isError ? failureText : undefined}
      trailing={duration || undefined}
      open={open}
      expandable={expandable}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (expandable) setOpen((value) => !value);
      }}
    >
      {hasItems && !isError ? (
        <section className="cute-tool-section" data-testid="search-results">
          <div className="cute-tool-section-head">
            <h4 className="cute-tool-section-title">结果</h4>
            {summary ? (
              <span className="text-ui-sm text-foreground-subtle">{summary}</span>
            ) : null}
          </div>
          {items.length > 0 ? (
            <ul className="cute-tool-detail max-h-72 overflow-auto px-3 py-2">
              {items.map((item, index) => (
                <li
                  key={`${index}-${item.path ?? ""}-${item.line ?? ""}`}
                  className={`flex min-w-0 items-baseline gap-2 py-0.5 ${index < 24 ? TOOL_CONTENT_IN_CLASS : ""}`}
                  style={index < 24 ? toolStaggerStyle(index) : undefined}
                >
                  {item.type ? (
                    <span className="shrink-0 text-ui-sm text-foreground-subtle">
                      {item.type === "DIR" ? "目录" : "文件"}
                    </span>
                  ) : null}
                  <span className="min-w-0 truncate font-mono text-ui-sm text-foreground">
                    {item.path}
                    {item.line != null ? (
                      <span className="text-foreground-subtle">:{item.line}</span>
                    ) : null}
                  </span>
                  {item.count != null ? (
                    <span className="shrink-0 text-ui-sm text-foreground-subtle">
                      {item.count} 处
                    </span>
                  ) : null}
                  {item.bytes != null ? (
                    <span className="shrink-0 text-ui-sm text-foreground-subtle">
                      {formatBytes(item.bytes)}
                    </span>
                  ) : null}
                  {item.text ? (
                    <span className="min-w-0 flex-1 truncate font-mono text-ui-sm text-foreground-subtle">
                      {item.text}
                    </span>
                  ) : null}
                </li>
              ))}
            </ul>
          ) : (
            <p className="cute-tool-detail-empty px-3 py-2">无匹配结果</p>
          )}
          {display.truncated && totalCount != null && totalCount > items.length ? (
            <p className="px-3 pt-1.5 text-ui-sm text-foreground-subtle">
              仅显示前 {items.length} 条，共 {totalCount} 条
            </p>
          ) : null}
        </section>
      ) : (
        <ToolOutputBlock
          lines={model.output}
          errorText={isError ? failureText : undefined}
        />
      )}
      <ToolCallDetails
        inputText={model.inputText}
        rawResult={hasItems && !isError ? model.outputText : undefined}
      />
    </ToolRow>
  );
});
