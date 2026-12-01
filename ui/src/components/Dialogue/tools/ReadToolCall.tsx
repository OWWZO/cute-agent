import { memo, useMemo } from "react";
import { SearchIcon } from "lucide-react";
import { pathBreadcrumb } from "@/lib/codeViewerSource";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolFileChip } from "./ToolFileChip";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { ToolArgStreamCard } from "./ToolArgStreamCard";
import { ReadInlineContent } from "./ReadInlineContent";
import { extractToolFilePath, toolLabel, toolSummary } from "./toolMeta";
import {
  resolveTaskToolArg,
  resolveTaskToolName,
  resolveTaskToolStatus,
  resolveToolKey,
} from "./toolTaskAdapter";
import { resolveTaskResultMap, resolveTaskToolResult } from "@/utils/chat/toolCalls";
import { isToolArgStreaming, shouldShowToolArgStream } from "./toolStreamPreview";
import { useToolCardOpen } from "./useToolCardOpen";
import {
  extractReadSnippet,
  extractReadNotice,
  parseReadStartLine,
  type OpenToolPreviewHandler,
} from "./toolPreviewSource";

type ReadToolCallProps = {
  tool: CHAT.Task;
  chat: CHAT.ChatItem;
  stackPosition?: ToolRowStackPosition;
  onOpenToolDiff?: OpenToolPreviewHandler;
};

/**
 * Read 工具卡（对齐 ZCode `ToolCallBlocks/renderers/read.tsx`）。
 *
 * 与 ZCode 原版（`canToggle={false}` + `content={null}`）的差异是**刻意的**：
 * 这里要求「内联面板展示智能体到底读了哪一段」，所以成功读取时会渲染一段
 * 只含本次读取范围的只读预览（行号用真实起始行），并且：
 * - 文件名 chip → 右侧打开**整份文件**；
 * - 内联面板右上角展开按钮 → 右侧打开**这段片段**。
 *
 * 没有正文时（`file_unchanged` 去重、空文件）渲染后端给的提示文案：
 * 这类调用仍然真实发生过，卡片不能只剩一行空壳。提示没有可展开的片段，
 * 因此不挂右侧展开按钮；纯失败仍由摘要行的状态词 tooltip 承载。
 */
export const ReadToolCall = memo(function ReadToolCall({
  tool,
  chat,
  stackPosition = "single",
  onOpenToolDiff,
}: ReadToolCallProps) {
  const name = resolveTaskToolName(tool);
  const arg = resolveTaskToolArg(tool);
  const status = resolveTaskToolStatus(tool);
  const argStreaming = isToolArgStreaming(tool);
  const showArgStream = shouldShowToolArgStream(tool);
  const summary = toolSummary(name, arg);
  const filePath = extractToolFilePath(arg);
  // ZCode `renderFilePath`：文件名之后补一段**父目录**路径。
  // chip 已经显示 basename（`ToolFileChip` 内部取 `pathBaseName`），这里再渲染全文
  // 会让 `src/a/bar.ts` 显示成 `bar.ts src/a/bar.ts` —— 文件名重复两遍。
  // 裸文件名时 `parents` 为空，同样不重复渲染。
  const parentDir = filePath ? pathBreadcrumb(filePath).parents.join("/") : "";
  const snippet = useMemo(
    () => (showArgStream || status === "error" ? null : extractReadSnippet(tool)),
    [showArgStream, status, tool, arg]
  );
  const readError = useMemo(() => {
    const resultMap = resolveTaskResultMap(tool) as Record<string, unknown>;
    const result = resolveTaskToolResult(tool);
    return (
      (typeof resultMap.errorMsg === "string" && resultMap.errorMsg.trim()) ||
      (typeof resultMap.error_message === "string" && resultMap.error_message.trim()) ||
      (typeof result?.toolResult === "string" && result.toolResult.trim()) ||
      ""
    );
  }, [tool]);
  const notice = useMemo(
    () =>
      showArgStream || status === "error" || snippet
        ? null
        : extractReadNotice(tool),
    [showArgStream, status, snippet, tool]
  );
  const [open, setOpen] = useToolCardOpen(resolveToolKey(tool), false);
  const errorBody =
    status === "error" ? readError || "工具执行失败，未返回错误详情" : "";

  if (showArgStream) {
    return (
      <ToolArgStreamCard
        icon={<SearchIcon className="size-4" />}
        name={toolLabel(name)}
        summary={summary}
        text={arg}
        streaming={argStreaming}
        truncated={tool.resultMap?.truncated === true}
        testId="read-tool-arg-stream"
      />
    );
  }

  if (status === "ok" && !filePath && !summary.trim()) {
    return null;
  }

  const openFile = onOpenToolDiff
    ? () => onOpenToolDiff(tool, chat, undefined, "file")
    : undefined;
  const openSnippet = onOpenToolDiff
    ? () => onOpenToolDiff(tool, chat, undefined, "detail")
    : undefined;

  return (
    <ToolRow
      status={status}
      icon={<SearchIcon className="size-4" />}
      name={toolLabel(name)}
      arg={summary}
      animateSummary={status === "running"}
      argNode={
        filePath ? (
          <ToolFileChip path={filePath} onOpen={openFile} />
        ) : undefined
      }
      secondary={
        parentDir ? (
          <span className="kimi-tool-row-secondary" title={filePath}>
            {parentDir}
          </span>
        ) : undefined
      }
      open={open}
      expandable={Boolean(snippet || notice || errorBody)}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      statusTitle={status === "error" ? readError : undefined}
      onToggle={() => setOpen((value) => !value)}
    >
      {snippet ? (
        <ReadInlineContent
          content={snippet.content}
          path={filePath}
          startLine={snippet.startLine ?? parseReadStartLine(arg)}
          streaming={status === "running"}
          onExpand={openSnippet}
        />
      ) : notice ? (
        <div className="kimi-tool-detail kimi-tool-section-body">
          <div className="kimi-tool-section-text" data-testid="read-inline-notice">
            {notice}
          </div>
        </div>
      ) : errorBody ? (
        <ToolOutputBlock errorText={errorBody} />
      ) : null}
    </ToolRow>
  );
});
