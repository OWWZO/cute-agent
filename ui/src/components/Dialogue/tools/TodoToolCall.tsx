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

type TodoToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

const stepTextClass = {
  pending: "text-foreground-subtle",
  in_progress: "text-foreground",
  completed: "text-foreground-subtlest line-through",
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
    <span key={status} className="cute-icon-swap shrink-0">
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
          <span className="shrink-0 font-mono text-ui-base text-foreground-subtlest">
            {completedCount}/{steps.length}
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
            className="flex min-w-0 items-center gap-2 py-1"
          >
            <TodoStatusIcon status={step.status} />
            <span
              className={cn(
                "min-w-0 break-words text-ui-base",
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
