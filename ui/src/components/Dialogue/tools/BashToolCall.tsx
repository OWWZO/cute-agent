import { memo } from "react";
import { SquareTerminalIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ExecuteOutput } from "./ExecuteOutput";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";

type BashToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const BashToolCall = memo(function BashToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: BashToolCallProps) {
  const display =
    model.display.kind === "bash" || model.display.kind === "command"
      ? model.display
      : null;
  const command = display?.command?.trim() ?? "";
  const outputText =
    display?.kind === "bash"
      ? display.output ?? ""
      : [display?.stdoutTail, display?.stderrTail]
          .filter((part): part is string => Boolean(part?.trim()))
          .join("\n");
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  const failureText =
    model.errorMessage || outputText || model.outputText || "";
  const expandable = Boolean(command || outputText || isRunning);
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  if (!display) {
    return null;
  }

  return (
    <ToolRow
      status={model.status}
      icon={<SquareTerminalIcon className="size-4 shrink-0" />}
      name={isRunning ? "正在执行" : "终端"}
      arg={!open && !command ? "执行命令" : ""}
      secondary={
        !open && command ? (
          <code className="truncate font-sans">{command}</code>
        ) : undefined
      }
      animateSummary={isRunning}
      statusTitle={isError ? failureText : undefined}
      open={open}
      expandable={expandable}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (expandable) setOpen((value) => !value);
      }}
    >
      <div className="mb-2 space-y-3 rounded-xl border border-border bg-panel px-4 py-3">
        {command ? (
          <div className="flex items-start gap-2 font-sans text-ui-base text-foreground">
            <span className="shrink-0 text-foreground-subtle">$</span>
            <pre className="block max-h-[3.75rem] min-w-0 flex-1 overflow-auto whitespace-pre-wrap break-words font-mono">
              {command}
            </pre>
          </div>
        ) : null}
        {outputText ? (
          <ExecuteOutput
            text={outputText}
            running={isRunning}
            error={isError}
          />
        ) : !isRunning ? (
          <p className="font-mono text-ui-base text-foreground-subtle">
            没有输出。
          </p>
        ) : null}
      </div>
    </ToolRow>
  );
});
