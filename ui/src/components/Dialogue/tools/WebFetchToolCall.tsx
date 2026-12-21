import { memo } from "react";
import { SquareArrowOutUpRightIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { formatToolDuration } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type WebFetchToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

function domainFromUrl(url?: string): string {
  if (!url) return "";
  try {
    const host = new URL(url).hostname.toLowerCase();
    return host.startsWith("www.") ? host.slice(4) : host;
  } catch {
    return "";
  }
}

export const WebFetchToolCall = memo(function WebFetchToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: WebFetchToolCallProps) {
  const display = model.display.kind === "web_fetch" ? model.display : null;
  // 有入参 / 出参 / 错误才展开；只有链接摘要时保持单行。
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

  const url = display.url?.trim() ?? "";
  const domain = display.domain?.trim() || domainFromUrl(url);
  // 服务端实测耗时优先；没有时退回行时间戳派生的约数。
  const duration =
    formatToolDuration(display.durationMs) ||
    formatToolDuration(model.durationMs, true);
  const isError = model.status === "error";
  const failureText =
    model.errorMessage || model.outputText || "调用失败";
  const label = domain || url || "网页";

  const content = (
    <>
      <span>阅读</span>
      <span className="min-w-0 truncate">{label}</span>
      {url ? (
        <SquareArrowOutUpRightIcon
          className="size-3.5 shrink-0"
          aria-hidden="true"
        />
      ) : null}
    </>
  );

  return (
    <ToolRow
      status={model.status}
      icon={<SquareArrowOutUpRightIcon className="size-4 shrink-0" />}
      name=""
      argNode={
        url ? (
          <a
            href={url}
            target="_blank"
            rel="noopener noreferrer"
            className="inline-flex min-w-0 items-center gap-2 text-foreground-subtle transition-colors hover:text-foreground"
            title={url}
            onClick={(event) => event.stopPropagation()}
          >
            {content}
          </a>
        ) : (
          <span className="inline-flex min-w-0 items-center gap-2 text-foreground-subtle">
            {content}
          </span>
        )
      }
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
