import { memo } from "react";
import { SearchIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { formatToolDuration, toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type SearchToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const SearchToolCall = memo(function SearchToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: SearchToolCallProps) {
  const display = model.display.kind === "search" ? model.display : null;
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  // 有入参 / 出参 / 错误才给展开入口；纯摘要行不留一个点开是空的箭头。
  const expandable = Boolean(
    model.inputText.trim() || model.outputText.trim() || model.errorMessage.trim()
  );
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

  return (
    <ToolRow
      status={model.status}
      icon={<SearchIcon className="size-4 shrink-0" />}
      name={toolLabel(model.toolName)}
      arg={arg}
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
      <ToolOutputBlock
        lines={model.output}
        errorText={isError ? failureText : undefined}
      />
      <ToolCallDetails inputText={model.inputText} />
    </ToolRow>
  );
});
