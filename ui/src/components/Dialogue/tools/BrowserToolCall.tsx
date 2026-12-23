import { memo } from "react";
import { ToolIcon } from "@/lib/toolIcon";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolDisplay } from "@/conversation/protocol/rows";
import { ExecuteOutput } from "./ExecuteOutput";
import { toolCallIntent } from "./toolMeta";
import {
  ToolRow,
  type ToolRowStackPosition,
  type ToolRowStatus,
} from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";
import {
  BrowserThumb,
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type BrowserDisplay = Extract<ToolDisplay, { kind: "browser" }>;

type BrowserToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

function fallbackCommand(inputText: string): string {
  const trimmed = (inputText || "").trim();
  if (!trimmed.startsWith("{")) {
    return "";
  }
  try {
    const parsed = JSON.parse(trimmed) as Record<string, unknown>;
    const args = Array.isArray(parsed.args)
      ? parsed.args.filter((item): item is string => typeof item === "string")
      : [];
    if (args.length > 0) {
      return [typeof parsed.tool === "string" ? parsed.tool : "", ...args]
        .filter(Boolean)
        .join(" ");
    }
    return typeof parsed.command === "string" ? parsed.command.trim() : "";
  } catch {
    return "";
  }
}

function browserMeta(model: ToolCardModel, display: BrowserDisplay | null) {
  const command =
    (display?.command ?? "").trim() || fallbackCommand(model.inputText);
  const intent = toolCallIntent(
    display?.kind ?? model.toolName,
    model.inputText
  );
  const summary =
    intent ||
    (display?.summary ?? "").trim() ||
    (display?.title ?? "").trim() ||
    command ||
    "浏览器操作";
  const output = (display?.output ?? "").trim();
  const errorText =
    model.status === "error"
      ? output || model.errorMessage || model.outputText || "调用失败"
      : "";
  return { command, summary, output, errorText };
}

function stepStatus(status: string): ToolRowStatus {
  if (status === "completed" || status === "ok" || status === "done") {
    return "ok";
  }
  if (status === "failed" || status === "error") return "error";
  return "running";
}

/**
 * 浏览器工具卡：主行是 intent 摘要，展开看命令 / 输出 / 步骤。
 * 步骤与其它工具共用 ToolRow 行形态，完成步骤不消失、只变状态标记。
 */
export const BrowserToolCall = memo(function BrowserToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: BrowserToolCallProps) {
  const display = model.display.kind === "browser" ? model.display : null;
  const meta = browserMeta(model, display);
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  const steps = display?.steps ?? [];
  const stepsDone = steps.filter(
    (step) => stepStatus(step.status ?? "") === "ok"
  ).length;
  const outputText = isError
    ? meta.errorText
    : meta.output || (display?.url ? `当前页面：${display.url}` : "");
  const expandable = Boolean(
    meta.command || outputText || isRunning || steps.length > 0
  );
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  return (
    <ToolRow
      status={model.status}
      icon={<ToolIcon type="browser" className="size-4 shrink-0" />}
      name="浏览器"
      arg={meta.summary}
      animateSummary={isRunning}
      statusTitle={isError ? meta.errorText : undefined}
      open={open}
      expandable={expandable}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (expandable) setOpen((value) => !value);
      }}
    >
      <div className="mb-2 space-y-3 cute-tool-detail px-3 py-3">
        <BrowserThumb
          pageTitle={display?.title?.trim() || undefined}
          url={display?.url?.trim() || undefined}
          stepsTotal={steps.length}
          stepsDone={stepsDone}
          running={isRunning}
        />
        {meta.command ? (
          <div className="flex items-start gap-2 text-ui-caption text-foreground">
            <span className="shrink-0 text-foreground-subtle">$</span>
            <pre className="max-h-[3.75rem] min-w-0 flex-1 overflow-auto whitespace-pre-wrap break-words font-mono">
              {meta.command}
            </pre>
          </div>
        ) : null}
        {outputText ? (
          <ExecuteOutput text={outputText} running={isRunning} error={isError} />
        ) : isRunning ? null : (
          <p className="font-mono text-ui-caption text-foreground-subtle">
            没有输出。
          </p>
        )}
        {steps.length > 0 ? (
          <div className="border-t border-border pt-2">
            {steps.map((step, index) => (
              <div
                key={`${step.goal ?? ""}-${index}`}
                className={TOOL_CONTENT_IN_CLASS}
                style={toolStaggerStyle(index)}
              >
              <ToolRow
                status={stepStatus(step.status ?? "")}
                icon={<ToolIcon type="browser" className="size-4" />}
                name=""
                arg={step.goal}
                expandable={false}
                stacked={steps.length > 1}
                stackPosition={
                  steps.length <= 1
                    ? "single"
                    : index === 0
                      ? "first"
                      : index === steps.length - 1
                        ? "last"
                        : "middle"
                }
              />
              </div>
            ))}
          </div>
        ) : null}
      </div>
    </ToolRow>
  );
});
