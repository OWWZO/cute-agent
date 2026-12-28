import { memo, useEffect, useState, type ReactNode } from "react";
import { AppWindowIcon, SquareTerminalIcon, WrenchIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { ToolArgStreamCard } from "./ToolArgStreamCard";
import {
  normalizeToolName,
  toolLabel,
  toolSummary,
} from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";
import { getToolCardOpen } from "./toolCardOpenState";
import {
  resolveToolArgStreamTier,
  resolveToolStreamBody,
  resolveToolStreamChipMetric,
  resolveToolStreamPath,
  shouldAutoOpenToolArgStream,
} from "./toolStreamPreview";
import { parseToolJson } from "./ToolJsonBlock";

/**
 * 工具图标：与 ZCode `ToolCallBlocks/renderers/*` 逐一对齐
 * （read/search/explore 共用放大镜，edit/write 共用铅笔，execute 用方框终端），
 * 尺寸统一 `size-4`（16px），与 ZCode 的 `className="size-4 shrink-0"` 一致。
 */
function toolGlyph(name: string): ReactNode {
  const key = normalizeToolName(name);
  const cls = "size-4";
  switch (key) {
    case "exec_command":
    case "write_stdin":
    case "code_execution":
    case "code_mode":
    case "host_cli":
      return <SquareTerminalIcon className={cls} />;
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
  onOpenWorkspace?: () => boolean | void;
};

/**
 * 默认工具卡（对齐 kimi GenericTool）。
 * Edit / Read / Agent / AskUser / MCP 由 toolRegistry 分流，不走进这里。
 *
 * 展开体是「结果优先」：先展示本次调用产出的可读结果，参数与调试信息收进
 * 二级「调用详情」，默认不铺开。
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
  // 分档先行：第二档摘要行直接报已生成的查询词 / URL，第一档报路径
  // 或正文首行，MCP 不读 inputText 只报生成中。
  const streamBodyForTier = showArgStream ? resolveToolStreamBody(name, arg) : "";
  const streamTier = showArgStream
    ? resolveToolArgStreamTier(name, streamBodyForTier, model)
    : "standard";
  const bodyFirstLine = streamBodyForTier.split("\n")[0]?.trim() ?? "";
  const summary = !showArgStream
    ? toolSummary(name, arg)
    : streamTier === "none"
      ? "生成中…"
      : streamTier === "secondary"
        ? bodyFirstLine || streamPath || "生成中…"
        : streamPath ||
          (streamTier === "primary" && bodyFirstLine
            ? bodyFirstLine.length > 72
              ? `${bodyFirstLine.slice(0, 71)}…`
              : bodyFirstLine
            : argStreaming
              ? "生成中…"
              : toolSummary(name, arg));
  const inputJson = streamTier === "none" ? null : parseToolJson(arg);
  // 摘要行已不再挂任何文本 chip（ZCode 的摘要只有图标 + 类别 + 主文本 + diffCount）；
  // 仅入参流预览还保留一个生成计数 chip。解码正文只算一次：
  // chip 数它、展开预览也喂它，不再把转义 JSON 原文摊给用户。
  const streamBody = streamBodyForTier;
  // 第二档不计数、MCP 不读入参：只有第一档与常规工具挂计数 chip。
  const chipMetric =
    showArgStream && streamTier !== "secondary" && streamTier !== "none"
      ? resolveToolStreamChipMetric(name, arg, streamBody, model)
      : undefined;

  const hasOutput = output.length > 0;
  const isError = status === "error";
  /**
   * 失败态只保留可读错误文本：ZCode `ToolOutput` 在 `errorText` 存在时**不渲染**结构化输出，
   * `showInput` 也会被策略层强制关掉 —— 否则 `old_string`/`new_string` 整坨 JSON 会把报错顶下去。
   * Cute 的失败原因就藏在 output 里，所以这里直接把它当 errorText 交给结果段。
   */
  const errorText = isError ? output.join("\n").trim() : "";
  const hasParameters =
    !isError && streamTier !== "none" && Boolean(inputJson || arg.trim());

  const canExpand =
    hasParameters ||
    hasOutput ||
    Boolean(errorText) ||
    (showArgStream && streamTier !== "none");

  /**
   * 开合状态与流式卡共用同一条（行 id）：第一档流式半展开后切终态卡
   * 保持展开、高度不跳；历史回放没有流式阶段，种子仍是折叠。
   * 持久表里已有值说明用户手动开合过，自动展开不再插手 ——
   * 手动折叠后同轮内不强行再展开，跨重挂也靠持久表保留。
   */
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded) || (showArgStream && streamTier === "primary")
  );
  const [userToggled, setUserToggled] = useState(
    () => getToolCardOpen(model.rowId) !== undefined
  );

  useEffect(() => {
    if (userToggled) {
      return;
    }
    if (
      (defaultExpanded && canExpand) ||
      (showArgStream && shouldAutoOpenToolArgStream(streamTier, userToggled, open))
    ) {
      setOpen(true);
    }
  }, [canExpand, defaultExpanded, open, setOpen, showArgStream, streamTier, userToggled]);

  // 没有入参、输出、计数或可打开内容的已完成工具，不再留下一个只有图标和
  // 工具名的死行。运行态仍保留，因为它代表真实进行中的调用。
  const isContentlessCompletedTool =
    status === "ok" &&
    !showArgStream &&
    !summary.trim() &&
    output.length === 0;
  if (isContentlessCompletedTool) {
    return null;
  }

  const stacked = stackPosition !== "single";
  // `canExpand` 已包含 `showArgStream`，这里不再重复或运算。
  const expandable = canExpand;

  // 入参流：第一档默认半展开，第二档只报摘要行，MCP 不进流式卡。
  if (showArgStream && streamTier !== "none") {
    return (
      <ToolArgStreamCard
        key={model.rowId}
        icon={toolGlyph(name)}
        name={toolLabel(name)}
        summary={summary}
        chipMetric={chipMetric}
        text={streamBody || arg}
        textIsDecodedBody={Boolean(streamBody)}
        streaming={argStreaming}
        truncated={model.inputTruncated}
        testId="generic-tool-arg-stream"
        openKey={model.rowId}
        defaultOpen={streamTier === "primary"}
        open={open}
        onOpenChange={(next) => {
          setUserToggled(true);
          setOpen(next);
        }}
        expandable={streamTier !== "secondary"}
      />
    );
  }

  return (
    <ToolRow
      status={status}
      icon={toolGlyph(name)}
      name={toolLabel(name)}
      arg={summary}
      // ZCode 的失败状态词带 hover 提示展示报错原文；这里用富提示卡承载同一份文本。
      statusTitle={isError && output.length > 0 ? output.join("\n") : undefined}
      // 运行期间摘要文案随入参流式刷新，走上滚而不是硬切（对齐 ZCode animateSummaryContent）。
      animateSummary={status === "running"}
      open={open}
      expandable={expandable}
      stacked={stacked}
      stackPosition={stackPosition}
      onToggle={() => {
        setUserToggled(true);
        setOpen((v) => !v);
      }}
      onOpenWorkspace={onOpenWorkspace}
    >
      <ToolOutputBlock lines={output} errorText={errorText || undefined} />
      <ToolCallDetails
        inputText={isError ? undefined : arg}
        parameters={isError ? undefined : inputJson}
      />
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

