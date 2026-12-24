import { memo, useMemo, useState } from "react";
import { InlineError } from "@/components/ui/alert";
import {
  ChevronRightIcon,
  PlugIcon,
} from "lucide-react";
import { cn } from "@/lib/utils";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import {
  Collapsible,
  CollapsibleContent,
  CollapsibleTrigger,
} from "@/components/ui/collapsible";
import {
  CodeBlock,
  CodeBlockActions,
  CodeBlockCopyButton,
  CodeBlockHeader,
  CodeBlockTitle,
  CodeBlockWrapButton,
} from "@/components/ai-elements/code-block";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { parseToolJson } from "./ToolJsonBlock";
import { ToolParametersView } from "./ToolCallDetails";
import {
  formatMcpServerLabel,
  formatMcpToolLabel,
  isCompactMcpResult,
  looksLikeJson,
} from "./mcpToolName";
import { useToolCardOpen } from "./useToolCardOpen";
import { usePinScrollOnToggle } from "@/hooks/usePinScrollOnToggle";
import {
  McpNodeLink,
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type McpToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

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
  const resultLooksLikeJson = looksLikeJson(resultText);

  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );
  const [detailsOpen, setDetailsOpen] = useState(false);
  const [detailsHeadRef, pinDetailsScroll] =
    usePinScrollOnToggle<HTMLButtonElement>();

  const parametersJson = useMemo(
    () => parseToolJson(parameters),
    [parameters]
  );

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
        <McpNodeLink
          serverLabel={serverLabel}
          toolLabel={toolLabel}
          status={
            model.status === "running"
              ? "running"
              : model.status === "ok"
                ? "ok"
                : isError
                  ? "error"
                  : "other"
          }
          progressPercent={progressPercent}
        />
        {hasProgress ? (
          <p
            className={`break-words cute-tool-detail px-3 py-3 text-ui-base text-foreground-subtle ${TOOL_CONTENT_IN_CLASS}`}
            style={toolStaggerStyle(1)}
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
            <h4 className="text-ui-base font-semibold text-destructive">错误</h4>
            <InlineError className="whitespace-pre-wrap break-words rounded-lg bg-destructive/10 px-3 py-2 text-ui-base" data-testid="mcp-result-surface">
              {errorText}
            </InlineError>
          </section>
        ) : compactResult ? (
          <p
            className="break-words cute-tool-detail px-3 py-3 text-ui-base text-foreground-subtle"
            data-testid="mcp-result-surface"
          >
            {resultText}
          </p>
        ) : resultText ? (
          <div
            className="max-h-72 overflow-auto cute-tool-detail"
            data-testid="mcp-result-surface"
          >
            <CodeBlock
              className="bg-card"
              code={resultText}
              enableSyntaxHighlighting={resultLooksLikeJson}
              language={resultLooksLikeJson ? "json" : "log"}
              style={{ containIntrinsicSize: "none", contentVisibility: "visible" }}
              wrapLongLines
            >
              <CodeBlockHeader className="pl-3 pr-2 pt-2">
                <CodeBlockTitle>
                  <span className="text-ui-base font-normal text-foreground-subtle">
                    结果
                  </span>
                </CodeBlockTitle>
                <CodeBlockActions>
                  <CodeBlockWrapButton
                    aria-label="自动换行"
                    title="自动换行"
                  />
                  <CodeBlockCopyButton
                    aria-label="复制结果"
                    title="复制结果"
                  />
                </CodeBlockActions>
              </CodeBlockHeader>
            </CodeBlock>
          </div>
        ) : model.status === "running" ? (
          <p
            className="break-words cute-tool-detail px-3 py-3 text-ui-base text-foreground-subtle"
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
          <p className="text-ui-sm text-foreground-subtle">结果已截断。</p>
        ) : null}

        {hasCallDetails ? (
          <Collapsible
            className="group/details"
            open={detailsOpen}
            onOpenChange={(next) => {
              // 调用详情展开/收起钉住触发行，贴底时标题不被顶走。
              pinDetailsScroll({ expanding: next });
              setDetailsOpen(next);
            }}
          >
            <CollapsibleTrigger asChild>
              <button
                ref={detailsHeadRef}
                type="button"
                className="-ml-2 inline-flex items-center gap-1 rounded-md px-2 py-1 text-ui-sm text-foreground-subtle transition-colors hover:text-foreground"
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
                    <h4 className="text-ui-sm font-semibold text-foreground-subtle">
                      说明
                    </h4>
                    <p className="whitespace-pre-wrap break-words text-ui-base text-foreground-subtle">
                      {display.description}
                    </p>
                  </section>
                ) : null}
                {hasParameters ? (
                  <section className="space-y-1.5">
                    <h4 className="text-ui-sm font-semibold text-foreground-subtle">
                      参数
                    </h4>
                    {parametersJson ? (
                      <ToolParametersView value={parametersJson} />
                    ) : (
                      <div className="max-h-72 overflow-auto cute-tool-detail px-3 py-3">
                        <pre className="whitespace-pre-wrap break-words font-mono text-ui-sm leading-5 text-foreground-subtle">
                          {typeof parameters === "string"
                            ? parameters
                            : JSON.stringify(parameters, null, 2)}
                        </pre>
                      </div>
                    )}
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
