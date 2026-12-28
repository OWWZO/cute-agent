import { memo } from "react";
import { FileTextIcon, SearchIcon } from "lucide-react";
import { pathBreadcrumb } from "@/lib/codeViewerSource";
import type { ReadToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolFileChip } from "./ToolFileChip";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { ToolArgStreamCard } from "./ToolArgStreamCard";
import { ReadInlineContent } from "./ReadInlineContent";
import { ReadLineDashes } from "./ToolContentMotion";
import {
  extractToolFilePath,
  normalizeToolName,
  toolLabel,
  toolSummary,
} from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";
import { resolveToolStreamPath } from "./toolStreamPreview";
import {
  parseReadStartLine,
  type OpenToolPreviewHandler,
} from "./toolPreviewSource";

type ReadToolCallProps = {
  model: ReadToolCardModel;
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
  model,
  stackPosition = "single",
  onOpenToolDiff,
}: ReadToolCallProps) {
  const name = model.toolName;
  const arg = model.inputText;
  const status = model.status;
  const argStreaming = model.argsStreaming;
  const showArgStream = model.showArgStream;
  const isMcpResource = normalizeToolName(name) === "read_mcp_resource";
  const snippet =
    showArgStream || status === "error" ? null : model.presentation.snippet;
  const filePath = snippet?.path || extractToolFilePath(arg);
  // 第二档：流式期间摘要行直接报已生成的路径（半截 JSON 也抽得出），
  // 不计数、不展开；还没抽到路径时只报生成中。
  const summary = showArgStream
    ? resolveToolStreamPath(arg) || "生成中…"
    : toolSummary(name, arg) || (isMcpResource ? filePath || "" : "");
  // ZCode `renderFilePath`：文件名之后补一段**父目录**路径。
  // chip 已经显示 basename（`ToolFileChip` 内部取 `pathBaseName`），这里再渲染全文
  // 会让 `src/a/bar.ts` 显示成 `bar.ts src/a/bar.ts` —— 文件名重复两遍。
  // 裸文件名时 `parents` 为空，同样不重复渲染。
  const parentDir = filePath ? pathBreadcrumb(filePath).parents.join("/") : "";
  const readError = model.errorMessage.trim() || model.outputText.trim();
  const notice =
    showArgStream || status === "error" || snippet
      ? null
      : model.presentation.notice;
  const [open, setOpen] = useToolCardOpen(model.rowId, false);
  // 内容级形态：运行中短横线依次亮起；拿到真实片段后定格并报真实行数。
  const snippetLineCount = snippet
    ? snippet.content.replace(/\r\n/g, "\n").replace(/\n$/, "").split("\n").length
    : undefined;
  const errorBody =
    status === "error" ? readError || "工具执行失败，未返回错误详情" : "";

  if (showArgStream) {
    return (
      <ToolArgStreamCard
        key={model.rowId}
        icon={<SearchIcon className="size-4" />}
        name={toolLabel(name)}
        summary={summary}
        text={arg}
        streaming={argStreaming}
        truncated={model.inputTruncated}
        testId="read-tool-arg-stream"
        openKey={model.rowId}
        open={open}
        onOpenChange={setOpen}
        expandable={false}
      />
    );
  }

  if (status === "ok" && !filePath && !summary.trim()) {
    return null;
  }

  const openFile = onOpenToolDiff
    ? () => onOpenToolDiff(model, undefined, "file")
    : undefined;
  const openSnippet = onOpenToolDiff
    ? () => onOpenToolDiff(model, undefined, "detail")
    : undefined;

  return (
    <ToolRow
      status={status}
      icon={
        isMcpResource ? (
          <FileTextIcon className="size-4 shrink-0" />
        ) : (
          <SearchIcon className="size-4" />
        )
      }
      name={toolLabel(name)}
      arg={summary}
      animateSummary={status === "running"}
      argNode={
        filePath && !isMcpResource ? (
          <ToolFileChip path={filePath} onOpen={openFile} />
        ) : undefined
      }
      chipNode={
        status === "running" || snippet ? (
          <ReadLineDashes
            running={status === "running"}
            lineCount={snippetLineCount}
          />
        ) : undefined
      }
      secondary={
        parentDir && !isMcpResource ? (
          <span className="cute-tool-row-secondary" title={filePath}>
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
          onExpand={isMcpResource ? undefined : openSnippet}
        />
      ) : notice ? (
        <div className="cute-tool-detail cute-tool-section-body">
          <div className="cute-tool-section-text" data-testid="read-inline-notice">
            {notice}
          </div>
        </div>
      ) : errorBody ? (
        <ToolOutputBlock errorText={errorBody} />
      ) : null}
    </ToolRow>
  );
});
