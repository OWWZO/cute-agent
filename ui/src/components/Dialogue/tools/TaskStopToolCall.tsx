import { memo } from "react";
import { CircleStopIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolDetailField } from "./ToolDetailField";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";

type TaskStopToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const TaskStopToolCall = memo(function TaskStopToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: TaskStopToolCallProps) {
  const display = model.display.kind === "task_stop" ? model.display : null;
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  const isLocalAgent = display?.taskType === "local_agent";
  const resultMessage = isError
    ? model.errorMessage || display?.message || ""
    : display?.message ?? "";
  const hasDetails = Boolean(
    display?.taskType ||
      display?.command ||
      resultMessage ||
      display?.truncated
  );
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && hasDetails)
  );

  if (!display) {
    return null;
  }

  return (
    <ToolRow
      status={model.status}
      icon={<CircleStopIcon className="size-4 shrink-0" />}
      name={isRunning ? "正在停止任务" : "停止任务"}
      argNode={
        <code className="min-w-0 truncate font-mono">
          {display.taskId || model.toolName || "task_stop"}
        </code>
      }
      animateSummary={isRunning}
      statusTitle={isError ? resultMessage : undefined}
      open={open}
      expandable={hasDetails}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (hasDetails) setOpen((value) => !value);
      }}
    >
      <div className="rounded-lg border border-border bg-panel px-4 py-3">
        <dl className="space-y-3">
          {display.taskType ? (
            <ToolDetailField label="任务类型" value={display.taskType} mono />
          ) : null}
          {display.command ? (
            <ToolDetailField
              label={isLocalAgent ? "任务描述" : "命令"}
              value={display.command}
              mono={!isLocalAgent}
            />
          ) : null}
          {resultMessage ? (
            <ToolDetailField label="结果" value={resultMessage} />
          ) : null}
        </dl>
        {display.truncated ? (
          <p className="mt-3 text-ui-sm text-foreground-subtle">
            部分任务详情已截断。
          </p>
        ) : null}
      </div>
    </ToolRow>
  );
});
