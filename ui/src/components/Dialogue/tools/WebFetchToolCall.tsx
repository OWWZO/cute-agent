import { memo } from "react";
import { SquareArrowOutUpRightIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";

type WebFetchToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
};

function formatDuration(ms?: number): string {
  if (typeof ms !== "number" || !Number.isFinite(ms) || ms < 0) {
    return "";
  }
  return `${(ms / 1000).toFixed(1)}s`;
}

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
}: WebFetchToolCallProps) {
  const display = model.display.kind === "web_fetch" ? model.display : null;
  if (!display) {
    return null;
  }

  const url = display.url?.trim() ?? "";
  const domain = display.domain?.trim() || domainFromUrl(url);
  const duration = formatDuration(display.durationMs);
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
      expandable={false}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
    />
  );
});
