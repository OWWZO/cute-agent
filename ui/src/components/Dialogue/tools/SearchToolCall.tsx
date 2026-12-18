import { memo } from "react";
import { SearchIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";

type SearchToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
};

export const SearchToolCall = memo(function SearchToolCall({
  model,
  stackPosition = "single",
}: SearchToolCallProps) {
  const display = model.display.kind === "search" ? model.display : null;
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  if (!display) {
    return null;
  }
  const path = display.path?.trim() ?? "";
  const query = display.query?.trim() ?? "";
  const primary =
    display.mode === "list"
      ? path
        ? `列出 ${path}`
        : "列出"
      : query
        ? `查找 ${query}`
        : "查找";
  const failureText =
    model.errorMessage || model.outputText || display.query || "";

  return (
    <ToolRow
      status={model.status}
      icon={<SearchIcon className="size-4 shrink-0" />}
      name={isRunning ? "正在搜索" : "搜索"}
      arg={primary}
      animateSummary={isRunning}
      statusTitle={isError ? failureText : undefined}
      expandable={false}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
    />
  );
});
