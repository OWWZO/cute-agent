import { memo } from "react";
import { WrenchIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type DescribeToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const DescribeToolCall = memo(function DescribeToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: DescribeToolCallProps) {
  const display = model.display.kind === "describe" ? model.display : null;
  const name = display?.name?.trim() || model.toolName;
  const description = display?.description?.trim() || "";
  const source = display?.sourceName || display?.source || "";
  const hasParameters =
    display?.parameters !== undefined && display?.parameters !== null;
  const expandable = Boolean(description || source || hasParameters);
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
      icon={<WrenchIcon className="size-4 shrink-0" />}
      name={toolLabel(model.toolName)}
      arg={name}
      secondary={source || undefined}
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
      <div className="mb-2 space-y-3">
        {description ? (
          <div className="rounded-xl border border-border bg-panel px-3 py-2">
            <p className="whitespace-pre-wrap break-words text-ui-base leading-6 text-foreground-subtle">
              {description}
            </p>
          </div>
        ) : null}
        <ToolCallDetails
          inputText={model.inputText}
          parameters={display.parameters}
        />
      </div>
    </ToolRow>
  );
});
