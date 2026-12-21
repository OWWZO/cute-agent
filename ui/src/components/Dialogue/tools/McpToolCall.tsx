import { memo, useMemo, useState } from "react";
import { InlineError } from "@/components/ui/alert";
import {
  CheckIcon,
  ChevronRightIcon,
  CopyIcon,
  PlugIcon,
  WrapTextIcon,
} from "lucide-react";
import { cn } from "@/lib/utils";
import { copyText } from "@/utils";
import { useCodePreviewWrap } from "@/hooks/useCodePreviewWrap";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import {
  Collapsible,
  CollapsibleContent,
  CollapsibleTrigger,
} from "@/components/ui/collapsible";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolJsonBlock, parseToolJson } from "./ToolJsonBlock";
import {
  formatMcpServerLabel,
  formatMcpToolLabel,
  isCompactMcpResult,
} from "./mcpToolName";
import { useToolCardOpen } from "./useToolCardOpen";

type McpToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

const iconBtn =
  "inline-flex size-6 shrink-0 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-surface hover:text-foreground";

export const McpToolCall = memo(function McpToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: McpToolCallProps) {
  const display = model.display.kind === "mcp" ? model.display : null;
  const serverLabel = display?.serverName
    ? formatMcpServerLabel(display.serverName)
    : "";
  const toolLabel = display?.toolName
    ? formatMcpToolLabel(display.toolName, serverLabel)
    : model.toolName || "";
  const resultText = display?.result?.trim() ?? "";
  const progressText = display?.progressText ?? "";
  const progressPercent = display?.progressPercent;
  const parameters = display?.parameters;
  const hasParameters = parameters !== undefined && parameters !== null;
  const hasCallDetails = Boolean(display?.description || hasParameters);
  const isError = model.status === "error";
  const errorText = isError
    ? model.errorMessage || resultText || "调用失败"
    : "";
  const isSummaryOnlyLifecycle = model.status === "suspended";
  const hasProgress = Boolean(progressText) || progressPercent != null;
  const expandable =
    !isSummaryOnlyLifecycle &&
    (Boolean(resultText) || isError || hasProgress || hasCallDetails);
  const isContentlessCompleted =
    model.status === "ok" && !resultText && !hasProgress && !hasCallDetails;
  const compactResult = isCompactMcpResult(resultText);

  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );
  const [detailsOpen, setDetailsOpen] = useState(false);
  const [copied, setCopied] = useState(false);
  const [wrap, , toggleWrap] = useCodePreviewWrap();

  const parametersJson = useMemo(
    () => parseToolJson(parameters),
    [parameters]
  );
  const resultJson = useMemo(() => parseToolJson(resultText), [resultText]);

  const handleCopy = () => {
    copyText(resultText);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1200);
  };

  if (!display || isContentlessCompleted) {
    return null;
  }

  return (
    <ToolRow
      status={model.status}
      icon={<PlugIcon className="size-4 shrink-0" />}
      name="MCP"
      kindDetail={
        serverLabel ? (
          <span className="text-foreground-subtle">{serverLabel}</span>
        ) : undefined
      }
      separator={serverLabel ? "·" : undefined}
      arg={toolLabel}
      animateSummary={model.status === "running"}
      statusTitle={isError ? errorText : undefined}
      open={open}
      expandable={expandable}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (expandable) setOpen((value) => !value);
      }}
    >
      <div className="mb-2 space-y-3 py-1" data-testid="mcp-expanded-content">
        {hasProgress ? (
          <p
            className="break-words rounded-xl border border-border bg-card px-3 py-2 text-ui-base text-foreground-subtle"
            data-testid="mcp-progress-surface"
          >
            {progressText || "处理中"}
            {progressPercent != null
              ? ` · ${Math.round(progressPercent)}%`
              : ""}
          </p>
        ) : null}

        {isError ? (
          <section className="space-y-1.5">
            <h4 className="text-ui-base font-medium text-destructive">错误</h4>
            <InlineError className="whitespace-pre-wrap break-words rounded-lg bg-destructive/10 px-3 py-2 text-ui-base" data-testid="mcp-result-surface">
              {errorText}
            </InlineError>
          </section>
        ) : compactResult ? (
          <p
            className="break-words rounded-xl border border-border bg-card px-3 py-2 text-ui-base text-foreground-subtle"
            data-testid="mcp-result-surface"
          >
            {resultText}
          </p>
        ) : resultText ? (
          <section className="space-y-1.5">
            <div className="flex items-center justify-between gap-2">
              <h4 className="text-ui-base font-medium text-foreground-subtle">
                结果
              </h4>
              <div className="flex shrink-0 items-center gap-0.5">
                <button
                  type="button"
                  className={iconBtn}
                  aria-pressed={wrap}
                  aria-label="自动换行"
                  title={wrap ? "自动换行：已开启" : "自动换行：已关闭"}
                  onClick={toggleWrap}
                >
                  <WrapTextIcon className="size-3.5" />
                </button>
                <button
                  type="button"
                  className={iconBtn}
                  aria-label="复制结果"
                  title="复制结果"
                  disabled={!resultText}
                  onClick={handleCopy}
                >
                  {copied ? (
                    <CheckIcon className="size-3.5" />
                  ) : (
                    <CopyIcon className="size-3.5" />
                  )}
                </button>
              </div>
            </div>
            <div
              className="max-h-72 overflow-auto rounded-xl border border-border bg-card"
              data-testid="mcp-result-surface"
            >
              {resultJson ? (
                <div className="px-3 py-2">
                  <ToolJsonBlock data={resultJson} />
                </div>
              ) : (
                <pre
                  className={cn(
                    "px-3 py-2 font-mono text-ui-base text-foreground-subtle",
                    wrap
                      ? "whitespace-pre-wrap break-words"
                      : "whitespace-pre"
                  )}
                >
                  {resultText}
                </pre>
              )}
            </div>
          </section>
        ) : model.status === "running" ? (
          <p
            className="break-words rounded-xl border border-border bg-card px-3 py-2 text-ui-base text-foreground-subtle"
            data-testid="mcp-pending-surface"
          >
            调用中…
          </p>
        ) : (
          <p
            className="text-ui-base text-foreground-subtle"
            data-testid="mcp-result-surface"
          >
            暂无结果
          </p>
        )}

        {display.truncated ? (
          <p className="text-ui-xs text-foreground-subtle">结果已截断。</p>
        ) : null}

        {hasCallDetails ? (
          <Collapsible
            className="group/details"
            open={detailsOpen}
            onOpenChange={setDetailsOpen}
          >
            <CollapsibleTrigger asChild>
              <button
                type="button"
                className="-ml-2 inline-flex items-center gap-1 rounded-md px-2 py-1 text-ui-sm text-foreground-subtlest transition-colors hover:text-foreground"
                data-testid="mcp-call-details-trigger"
              >
                <ChevronRightIcon
                  className={cn(
                    "size-3.5 shrink-0 transition-transform",
                    detailsOpen && "rotate-90"
                  )}
                />
                调用详情
              </button>
            </CollapsibleTrigger>
            <CollapsibleContent>
              <div className="space-y-3 pt-2">
                {display.description ? (
                  <section className="space-y-1.5">
                    <h4 className="text-ui-sm font-medium text-foreground-subtlest">
                      说明
                    </h4>
                    <p className="whitespace-pre-wrap break-words text-ui-base text-foreground-subtle">
                      {display.description}
                    </p>
                  </section>
                ) : null}
                {hasParameters ? (
                  <section className="space-y-1.5">
                    <h4 className="text-ui-sm font-medium text-foreground-subtlest">
                      参数
                    </h4>
                    <div className="max-h-72 overflow-auto rounded-xl border border-border bg-card px-3 py-2">
                      {parametersJson ? (
                        <ToolJsonBlock data={parametersJson} />
                      ) : (
                        <pre className="whitespace-pre-wrap break-words font-mono text-ui-base text-foreground-subtle">
                          {typeof parameters === "string"
                            ? parameters
                            : JSON.stringify(parameters, null, 2)}
                        </pre>
                      )}
                    </div>
                  </section>
                ) : null}
              </div>
            </CollapsibleContent>
          </Collapsible>
        ) : null}
      </div>
    </ToolRow>
  );
});
