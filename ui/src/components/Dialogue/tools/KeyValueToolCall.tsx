import { memo } from "react";
import { BrainIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type KeyValueToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

function toneClass(tone?: string): string {
  switch (tone) {
    case "success":
      return "text-success-text";
    case "warning":
      return "text-warning";
    case "danger":
      return "text-destructive";
    default:
      return "text-foreground";
  }
}

export const KeyValueToolCall = memo(function KeyValueToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: KeyValueToolCallProps) {
  const display = model.display.kind === "keyvalue" ? model.display : null;
  const fields = display?.fields ?? [];
  const expandable = Boolean(fields.length > 0 || display?.note);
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
      icon={<BrainIcon className="size-4 shrink-0" />}
      name={toolLabel(model.toolName)}
      arg={display.summary || model.toolName}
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
        {fields.length > 0 ? (
          <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-1.5 rounded-xl border border-border bg-panel px-3 py-2">
            {fields.map((field, index) => (
              <div key={`${field.label}-${index}`} className="contents">
                <dt className="whitespace-nowrap text-ui-sm text-foreground-subtlest">
                  {field.label}
                </dt>
                <dd
                  className={cn(
                    "min-w-0 break-words text-ui-base",
                    field.mono && "font-mono text-ui-sm",
                    toneClass(field.tone)
                  )}
                >
                  {field.value}
                </dd>
              </div>
            ))}
          </dl>
        ) : null}
        {display.note ? (
          <p className="text-ui-sm text-foreground-subtle">{display.note}</p>
        ) : null}
        <ToolCallDetails inputText={model.inputText} />
      </div>
    </ToolRow>
  );
});
