import { memo } from "react";
import {
  ArrowRightIcon,
  CircleCheckIcon,
  CircleIcon,
  ListTodoIcon,
} from "lucide-react";
import { cn } from "@/lib/utils";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";
import { FlipMetricValue } from "./FlipMetricValue";
import {
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type TodoToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

const stepTextClass = {
  pending: "text-foreground-subtle",
  in_progress: "text-foreground",
  completed: "text-foreground-subtlest",
} as const;

function TodoStatusIcon({
  status,
}: {
  status: "pending" | "in_progress" | "completed";
}) {
  const icon =
    status === "completed" ? (
      <CircleCheckIcon className="size-3.5 shrink-0 text-success-text" />
    ) : status === "in_progress" ? (
      <ArrowRightIcon className="size-3.5 shrink-0 text-foreground" />
    ) : (
      <CircleIcon className="size-3.5 shrink-0 text-foreground-subtlest" />
    );
  return (
    <span
      key={status}
      // completed 只挂 check-pop 一个 animation：此前与 cute-icon-swap
      // 双挂，skin 层 check-pop 覆盖 icon-swap，后者是死代码（动效批6）。
      className={cn(
        "shrink-0",
        status === "completed" ? "cute-todo-check-pop" : "cute-icon-swap"
      )}
    >
      {icon}
    </span>
  );
}

export const TodoToolCall = memo(function TodoToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: TodoToolCallProps) {
  const display = model.display.kind === "todo" ? model.display : null;
  const steps = display?.steps ?? [];
  const completedCount = steps.filter(
    (step) => step.status === "completed"
  ).length;
  const activeStep =
    steps.find((step) => step.status === "in_progress") ??
    steps.find((step) => step.status !== "completed") ??
    steps.at(-1);
  const expandable = steps.length > 0;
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
      icon={<ListTodoIcon className="size-4 shrink-0" />}
      name="待办"
      arg={activeStep?.title || model.toolName || "当前任务"}
      secondary={
        steps.length > 0 ? (
          <span
            className="inline-flex shrink-0 items-center font-mono text-ui-base text-foreground-subtlest"
            role="text"
            aria-label={`已完成 ${completedCount}/${steps.length}`}
          >
            <FlipMetricValue value={String(completedCount)} />/{steps.length}
          </span>
        ) : undefined
      }
      animateSummary={model.status === "running"}
      statusTitle={
        model.status === "error"
          ? model.errorMessage || model.outputText
          : undefined
      }
      open={open}
      expandable={expandable}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (expandable) setOpen((value) => !value);
      }}
    >
      <div className="space-y-1 rounded-xl bg-surface px-3 py-2">
        {steps.map((step, index) => (
          <div
            key={step.id || `${step.title}-${index}`}
            className={cn(
              "cute-todo-row flex min-w-0 items-center gap-2 px-2 py-1",
              step.status === "in_progress" && "is-in-progress",
              TOOL_CONTENT_IN_CLASS
            )}
            style={toolStaggerStyle(index)}
          >
            <TodoStatusIcon status={step.status} />
            <span
              className={cn(
                "cute-todo-title min-w-0 break-words text-ui-base",
                step.status === "completed" && "is-completed",
                stepTextClass[step.status]
              )}
            >
              {step.title}
            </span>
          </div>
        ))}
      </div>
    </ToolRow>
  );
});
