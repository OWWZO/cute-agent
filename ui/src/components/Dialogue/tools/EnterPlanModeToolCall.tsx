import { memo } from "react";
import { NotepadText } from "lucide-react";
import { AssistantMarkdown } from "@/components/cuteui/AssistantMarkdown";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";

type EnterPlanModeToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const EnterPlanModeToolCall = memo(function EnterPlanModeToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: EnterPlanModeToolCallProps) {
  const display =
    model.display.kind === "plan_guidance" ? model.display : null;
  const markdown = display?.markdown?.trim() ?? "";
  const isError = model.status === "error";
  const errorText = isError ? model.errorMessage || model.outputText : "";
  const hasOutput = model.output.length > 0 || Boolean(errorText);
  const expandable = Boolean(markdown || hasOutput);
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
      icon={<NotepadText className="size-4 shrink-0" />}
      name="已开启 Plan Mode"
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
      {markdown ? (
        <div className="ml-2 space-y-2 border-l border-border pl-3.5">
          <AssistantMarkdown
            content={markdown}
            className="min-w-0 break-words [&_h1]:text-foreground-subtlest [&_h2]:text-foreground-subtlest [&_h3]:text-foreground-subtlest [&_li]:text-foreground-subtlest [&_p]:text-foreground-subtlest"
          />
        </div>
      ) : (
        <ToolOutputBlock
          lines={model.output}
          errorText={errorText || undefined}
        />
      )}
    </ToolRow>
  );
});
