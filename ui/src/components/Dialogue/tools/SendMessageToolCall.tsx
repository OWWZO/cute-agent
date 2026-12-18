import { memo } from "react";
import { SendIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolDetailField } from "./ToolDetailField";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";

type SendMessageToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const SendMessageToolCall = memo(function SendMessageToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: SendMessageToolCallProps) {
  const display = model.display.kind === "message" ? model.display : null;
  const isRunning = model.status === "running";
  const isFailed =
    model.status === "error" || display?.status?.toLowerCase() === "failed";
  const failureText = isFailed
    ? model.errorMessage ||
      display?.error ||
      display?.resultMessage ||
      display?.message ||
      ""
    : "";
  const hasDetails = Boolean(
    display?.to || display?.summary || display?.message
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
      status={isFailed ? "error" : model.status}
      icon={<SendIcon className="size-4 shrink-0" />}
      name={isRunning ? "正在发送消息" : "消息"}
      arg={display.summary || model.toolName || "SendMessage"}
      secondary={
        !open && display.to ? (
          <span className="inline-flex min-w-0 items-center gap-1">
            <span className="shrink-0">给</span>
            <code className="min-w-0 truncate font-mono">{display.to}</code>
          </span>
        ) : undefined
      }
      animateSummary={isRunning}
      statusTitle={isFailed ? failureText : undefined}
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
          {display.to ? (
            <ToolDetailField label="目标子智能体" value={display.to} mono />
          ) : null}
          {display.summary ? (
            <ToolDetailField label="摘要" value={display.summary} />
          ) : null}
          {display.message ? (
            <ToolDetailField label="消息正文" value={display.message} />
          ) : null}
        </dl>
      </div>
    </ToolRow>
  );
});
