import { memo } from "react";
import { SearchIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { SearchSiteIcon } from "@/components/SearchSiteIcon";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";
import { FlipMetricValue } from "./FlipMetricValue";
import {
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type WebSearchToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

function formatDuration(seconds?: number): string {
  if (
    typeof seconds !== "number" ||
    !Number.isFinite(seconds) ||
    seconds < 0
  ) {
    return "";
  }
  return `${Math.max(0.1, seconds).toFixed(1)} 秒`;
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

function shortPublishedDate(raw?: string): string {
  const value = raw?.trim() ?? "";
  if (!value || value.toLowerCase() === "unknown") {
    return "";
  }
  const match =
    /^(\d{4}-\d{2}-\d{2})/.exec(value) ?? /^(\d{4})/.exec(value);
  return match ? match[1] : "";
}

export const WebSearchToolCall = memo(function WebSearchToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: WebSearchToolCallProps) {
  const display =
    model.display.kind === "web_search" ? model.display : null;
  const hits = display?.hits ?? [];
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  const expandable = Boolean(
    hits.length > 0 || isError || model.outputText.trim()
  );
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  if (!display) {
    return null;
  }

  const query = display.query?.trim() ?? "";
  const summary = query ? `聚合检索「${query}」` : "聚合检索";
  const duration = formatDuration(display.durationSec);
  const failureText =
    model.errorMessage || model.outputText || "调用失败";

  return (
    <ToolRow
      status={model.status}
      icon={<SearchIcon className="size-4 shrink-0" />}
      name=""
      arg={summary}
      chipNode={
        hits.length > 0 ? (
          <span
            className="cute-search-count"
            data-testid="web-search-result-count"
            role="text"
            aria-label={`共 ${hits.length} 条结果`}
          >
            <FlipMetricValue value={String(hits.length)} /> 条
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
      rootData={{ "data-tool-kind": "web_search" }}
      onToggle={() => {
        if (expandable) setOpen((value) => !value);
      }}
    >
      {isError ? (
        <p className="mb-2 ml-2 whitespace-pre-wrap break-words border-l border-border pl-3.5 font-sans text-ui-base leading-6 text-destructive">
          {failureText}
        </p>
      ) : null}
      {hits.length > 0 ? (
        <ul
          className="mb-2 ml-2 space-y-2.5 border-l border-border pl-3.5 font-sans"
          data-testid="web-search-results"
        >
          {hits.map((hit, index) => {
            const title = hit.title?.trim() || hit.url?.trim() || "";
            const url = hit.url?.trim() || "";
            const domain = hit.domain?.trim() || domainFromUrl(url);
            const publishedDate = shortPublishedDate(hit.publishedDate);
            const imageUrls = (hit.imageUrls ?? [])
              .map((imageUrl) => imageUrl?.trim())
              .filter((imageUrl): imageUrl is string => Boolean(imageUrl))
              .slice(0, 3);
            return (
              <li
                key={`${url || title}-${index}`}
                className={`flex min-w-0 items-start gap-2.5 ${TOOL_CONTENT_IN_CLASS}`}
                style={toolStaggerStyle(index)}
              >
                <span className="mt-1">
                  <SearchSiteIcon domain={domain} faviconUrl={hit.faviconUrl} />
                </span>
                <div className="min-w-0 flex-1">
                  <div className="flex min-w-0 items-center gap-2">
                    {url ? (
                      <a
                        href={url}
                        target="_blank"
                        rel="noopener noreferrer"
                        className="min-w-0 truncate text-ui-base text-foreground underline decoration-foreground-subtle/50 underline-offset-[5px] transition-colors hover:decoration-foreground"
                        title={title}
                      >
                        {title}
                      </a>
                    ) : (
                      <span className="min-w-0 truncate text-ui-base text-foreground underline decoration-foreground-subtle/50 underline-offset-[5px]">
                        {title}
                      </span>
                    )}
                    {domain ? (
                      <span className="min-w-0 max-w-[45%] truncate text-ui-base text-foreground-subtlest">
                        {domain}
                      </span>
                    ) : null}
                    {publishedDate ? (
                      <span
                        className="shrink-0 text-ui-sm tabular-nums text-foreground-subtle"
                        data-testid="web-search-date"
                      >
                        {publishedDate}
                      </span>
                    ) : null}
                  </div>
                  {imageUrls.length > 0 ? (
                    <div
                      className="mt-2 flex gap-2"
                      data-testid="web-search-images"
                    >
                      {imageUrls.map((imageUrl) => (
                        <a
                          key={imageUrl}
                          href={imageUrl}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="block size-14 overflow-hidden rounded-lg border border-border bg-foreground/5"
                        >
                          <img
                            src={imageUrl}
                            alt=""
                            width={56}
                            height={56}
                            className="size-full object-cover"
                            loading="lazy"
                            decoding="async"
                            referrerPolicy="no-referrer"
                          />
                        </a>
                      ))}
                    </div>
                  ) : null}
                </div>
              </li>
            );
          })}
        </ul>
      ) : null}
    </ToolRow>
  );
});
