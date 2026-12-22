import { memo } from "react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { PlanPreviewCard } from "./PlanPreviewCard";
import { ToolOutputBlock } from "./ToolOutputBlock";

type ExitPlanModeToolCallProps = {
  model: ToolCardModel;
  onOpenWorkspace?: () => boolean | void;
};

export const ExitPlanModeToolCall = memo(function ExitPlanModeToolCall({
  model,
  onOpenWorkspace,
}: ExitPlanModeToolCallProps) {
  const display = model.display.kind === "plan" ? model.display : null;
  const markdown = display?.markdown?.trim() ?? "";
  const planFilePath = display?.planFilePath?.trim() ?? "";
  const isError = model.status === "error";
  const errorText = isError ? model.errorMessage || model.outputText : "";

  if (!display) {
    return null;
  }

  if (!markdown) {
    if (!errorText && model.output.length === 0) {
      return null;
    }
    return (
      <div className="w-full">
        <ToolOutputBlock
          lines={model.output}
          errorText={errorText || undefined}
        />
      </div>
    );
  }

  return (
    <PlanPreviewCard
      markdown={markdown}
      planFilePath={planFilePath || undefined}
      onOpenFull={onOpenWorkspace}
    />
  );
});
