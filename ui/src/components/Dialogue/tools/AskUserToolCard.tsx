import { memo } from "react";
import { CircleHelpIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";

type AskUserToolCardProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const AskUserToolCard = memo(function AskUserToolCard({
  model,
  stackPosition = "single",
  defaultExpanded,
}: AskUserToolCardProps) {
  const display = model.display.kind === "ask_user" ? model.display : null;
  const isRunning = model.status === "running";
  const questions = display?.questions ?? [];
  const autoContinued = display?.autoContinued === true;
  const noAnswerText = autoContinued
    ? "未回答，已自动继续"
    : "未提供回答";
  const secondary = isRunning
    ? undefined
    : autoContinued
      ? noAnswerText
      : questions.length > 0
        ? `${questions.length} 个问题`
        : noAnswerText;
  const expandable = !isRunning && questions.length > 0;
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
      icon={<CircleHelpIcon className="size-4 shrink-0" />}
      name={isRunning ? "正在询问" : "已询问"}
      secondary={secondary}
      animateSummary={isRunning}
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
      <div className="ml-2 space-y-2 border-l border-border pl-3.5">
        {questions.length === 0 ? (
          <p className="text-ui-base leading-5 text-foreground-subtle">
            {noAnswerText}
          </p>
        ) : (
          questions.map((question, index) => (
            <div
              key={question.id || `${question.question}-${index}`}
              className="space-y-1"
            >
              <p className="text-ui-base font-medium leading-5 text-foreground">
                {question.question}
              </p>
              <p className="text-ui-base leading-5 text-foreground-subtle">
                {question.answer || noAnswerText}
              </p>
            </div>
          ))
        )}
      </div>
    </ToolRow>
  );
});
