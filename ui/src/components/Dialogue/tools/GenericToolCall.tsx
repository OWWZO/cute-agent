import { memo, useEffect, useState, type ReactNode } from "react";
import {
  AppWindowIcon,
  BotIcon,
  FolderIcon,
  GlobeIcon,
  HelpCircleIcon,
  PencilIcon,
  SearchIcon,
  SquareTerminalIcon,
  WrenchIcon,
} from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { ToolParametersBlock } from "./ToolParametersBlock";
import { ToolArgStreamCard } from "./ToolArgStreamCard";
import {
  extractExecuteCommand,
  normalizeToolName,
  toolLabel,
  toolSummary,
} from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";
import {
  formatToolStreamChip,
  resolveToolStreamBody,
  resolveToolStreamPath,
} from "./toolStreamPreview";
import { parseToolJson } from "./ToolJsonBlock";
import { editDiffStats } from "./toolDiff";
import { ToolDiffCount } from "./ToolDiffCount";
import { ExecuteOutput } from "./ExecuteOutput";

/**
 * 工具图标：与 ZCode `ToolCallBlocks/renderers/*` 逐一对齐
 * （read/search/explore 共用放大镜，edit/write 共用铅笔，execute 用方框终端），
 * 尺寸统一 `size-4`（16px），与 ZCode 的 `className="size-4 shrink-0"` 一致。
 */
function toolGlyph(name: string): ReactNode {
  const key = normalizeToolName(name);
  const cls = "size-4";
  switch (key) {
    case "read":
    case "grep":
    case "search":
    case "glob":
      return <SearchIcon className={cls} />;
    case "bash":
      return <SquareTerminalIcon className={cls} />;
    case "edit":
    case "multi_edit":
    case "write":
      return <PencilIcon className={cls} />;
    case "ls":
      return <FolderIcon className={cls} />;
    case "web_fetch":
      return <GlobeIcon className={cls} />;
    case "task":
      return <BotIcon className={cls} />;
    case "askuserquestion":
      return <HelpCircleIcon className={cls} />;
    case "canvas_publish":
    case "html":
      return <AppWindowIcon className={cls} />;
    default:
      return <WrenchIcon className={cls} />;
  }
}

type GenericToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
  onOpenWorkspace?: () => void;
};

/**
 * 默认工具卡（对齐 kimi GenericTool）。
 * Edit / Read / Agent / AskUser / MCP 由 toolRegistry 分流，不走进这里。
 *
 * 展开体顺序对齐 ZCode `ToolCallBody.tsx`：Parameters → Result → 原始 JSON 兜底。
 */
export const GenericToolCall = memo(function GenericToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
  onOpenWorkspace,
}: GenericToolCallProps) {
  const name = model.toolName;
  const arg = model.inputText;
  const status = model.status;
  const output = model.output;
  const argStreaming = model.argsStreaming;
  const showArgStream = model.showArgStream;
  const streamPath = showArgStream ? resolveToolStreamPath(arg) : "";
  const summary = showArgStream
    ? streamPath || (argStreaming ? "生成参数中…" : toolSummary(name, arg))
    : toolSummary(name, arg);
  const inputJson = parseToolJson(arg);
  // 摘要行已不再挂任何文本 chip（ZCode 的摘要只有图标 + 类别 + 主文本 + diffCount）；
  // 仅入参流预览还保留一个参数统计 chip。
  const chip = showArgStream
    ? formatToolStreamChip(arg, resolveToolStreamBody(name, arg))
    : "";

  // 变更计数走翻页节点（对齐 ZCode）。Edit/Write 正常由 EditToolCall 接管，
  // 这里只是让 registry 分流变化时同一份 diff 语义不会退化成静态字符串。
  // 优先用后端 unified diff（带真实行号 + 上下文），缺失时 toolDiff 自己回退 LCS。
  const backendPatch =
    model.display.kind === "file_diff" ? model.display.patch ?? null : null;
  const diffStats = showArgStream
    ? null
    : editDiffStats(name, arg, backendPatch);
  const chipNode = diffStats ? (
    <ToolDiffCount added={diffStats.added} removed={diffStats.removed} />
  ) : undefined;

  const isRunningBash =
    status === "running" && normalizeToolName(name) === "bash";
  const hasOutput = output.length > 0;
  /** execute/bash 卡：展开区走 `$ 命令` + 吸底输出（对齐 ZCode execute.tsx）。 */
  const isExecute = normalizeToolName(name) === "bash";
  const executeCommand = isExecute ? extractExecuteCommand(arg) : "";
  const isError = status === "error";
  const displayFiles =
    model.display.kind === "artifacts" ? model.display.files ?? [] : [];
  const opensCanvas = displayFiles.length > 0;

  /**
   * 失败态只保留可读错误文本：ZCode `ToolOutput` 在 `errorText` 存在时**不渲染**结构化输出，
   * `showInput` 也会被策略层强制关掉 —— 否则 `old_string`/`new_string` 整坨 JSON 会把报错顶下去。
   * Cute 的失败原因就藏在 output 里，所以这里直接把它当 errorText 交给结果段。
   */
  const errorText = isError ? output.join("\n").trim() : "";
  const hasParameters = !isError && Boolean(inputJson || arg.trim());

  const canExpand =
    hasParameters ||
    hasOutput ||
    Boolean(errorText) ||
    isRunningBash ||
    showArgStream;

  /**
   * 默认折叠：种子只认 `defaultExpanded`，**不再把 `showArgStream` 也算进去**。
   * 入参流分支在上面提前 return 了自己的预览面板，根本不看 `open`；旧逻辑却把它
   * 种成 `open=true` 并写进持久表，于是参数流一结束卡片就带着入参/出参摊开，
   * 而且再也不会自己收起来（时间线此前还额外传了 `defaultExpanded={step.active}`）。
   */
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded)
  );
  const [userToggled, setUserToggled] = useState(false);

  useEffect(() => {
    // 用户手动开合过就不再自动展开，避免把用户的操作顶掉。
    if (userToggled) {
      return;
    }
    if (defaultExpanded && canExpand) {
      setOpen(true);
    }
  }, [canExpand, defaultExpanded, userToggled, setOpen]);

  // 没有入参、输出、计数或可打开内容的已完成工具，不再留下一个只有图标和
  // 工具名的死行。运行态仍保留，因为它代表真实进行中的调用。
  const isContentlessCompletedTool =
    status === "ok" &&
    !showArgStream &&
    !summary.trim() &&
    output.length === 0 &&
    !chipNode &&
    !opensCanvas;
  if (isContentlessCompletedTool) {
    return null;
  }

  const stacked = stackPosition !== "single";
  // `canExpand` 已包含 `showArgStream`，这里不再重复或运算。
  const expandable = canExpand;

  // 入参流：铺在工具名下方（不依赖折叠 body / status），入参本身默认折叠
  if (showArgStream) {
    return (
      <ToolArgStreamCard
        icon={toolGlyph(name)}
        name={toolLabel(name)}
        summary={summary}
        chip={chip}
        text={arg}
        streaming={argStreaming}
        truncated={model.truncated}
        testId="generic-tool-arg-stream"
      />
    );
  }

  return (
    <ToolRow
      status={status}
      icon={toolGlyph(name)}
      name={toolLabel(name)}
      arg={!open ? summary : ""}
      // ZCode 的失败状态词带 hover 提示展示报错原文；这里用富提示卡承载同一份文本。
      statusTitle={isError && output.length > 0 ? output.join("\n") : undefined}
      // 运行期间摘要文案随入参流式刷新，走上滚而不是硬切（对齐 ZCode animateSummaryContent）。
      animateSummary={status === "running"}
      chipNode={chipNode}
      open={open}
      expandable={expandable}
      stacked={stacked}
      stackPosition={stackPosition}
      onToggle={() => {
        setUserToggled(true);
        setOpen((v) => !v);
      }}
      onOpenWorkspace={
        opensCanvas ? onOpenWorkspace : undefined
      }
    >
      {isExecute ? (
        // execute：展开区 = 等宽完整命令 + 吸底输出。
        // 命令用 `$` 前缀保持终端观感；输出交给 ExecuteOutput 做程序吸底 / 上滚冻结。
        <div className="kimi-tool-detail kimi-tool-execute">
          {executeCommand ? (
            <div className="kimi-tool-execute-command">
              <span className="kimi-tool-execute-prompt">$</span>
              <pre className="kimi-tool-execute-script">{executeCommand}</pre>
            </div>
          ) : null}
          {output.length > 0 || isRunningBash ? (
            <ExecuteOutput
              text={output.join("\n")}
              running={isRunningBash}
              className={isError ? "is-error" : undefined}
            />
          ) : (
            // ZCode execute 的无输出态：一行等宽次浅色文本，**不套卡片**。
            <p className="kimi-tool-execute-no-output">暂无输出</p>
          )}
        </div>
      ) : (
        <>
          {hasParameters ? (
            <ToolParametersBlock
              value={inputJson}
              text={inputJson ? undefined : arg}
            />
          ) : null}
          <ToolOutputBlock
            lines={output}
            errorText={errorText || undefined}
          />
        </>
      )}
    </ToolRow>
  );
});

export function resolveStackPosition(
  index: number,
  total: number
): ToolRowStackPosition {
  if (total <= 1) return "single";
  if (index === 0) return "first";
  if (index === total - 1) return "last";
  return "middle";
}

