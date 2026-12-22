import { memo, type ReactNode } from "react";
import {
  BotIcon,
  DatabaseIcon,
  SearchIcon,
  Table2Icon,
  WandSparkles,
} from "lucide-react";
import { cn } from "@/lib/utils";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { normalizeToolName, toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type ListToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

function listGlyph(name: string): ReactNode {
  switch (normalizeToolName(name)) {
    case "agent_list":
      return <BotIcon className="size-4 shrink-0" />;
    case "skills_search":
    case "tool_search":
      return <WandSparkles className="size-4 shrink-0" />;
    case "list_data_sources":
      return <DatabaseIcon className="size-4 shrink-0" />;
    case "recall_schema":
    case "get_model_schema":
    case "list_mcp_resources":
      return <Table2Icon className="size-4 shrink-0" />;
    default:
      return <SearchIcon className="size-4 shrink-0" />;
  }
}

function statusTone(status?: string): string {
  switch ((status ?? "").toLowerCase()) {
    case "running":
    case "in_progress":
    case "working":
      return "bg-foreground-subtle";
    case "completed":
    case "success":
    case "succeeded":
    case "done":
      return "bg-success";
    case "failed":
    case "error":
      return "bg-destructive";
    case "cancelled":
    case "stopped":
      return "bg-warning";
    default:
      return "bg-foreground-subtlest";
  }
}

export const ListToolCall = memo(function ListToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: ListToolCallProps) {
  const display = model.display.kind === "list" ? model.display : null;
  const items = display?.items ?? [];
  const expandable = Boolean(
    items.length > 0 || display?.emptyText || display?.hint
  );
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
      icon={listGlyph(model.toolName)}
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
      <div className="mb-2 space-y-2">
        {items.length > 0 ? (
          <div className="space-y-0.5 rounded-xl border border-border bg-panel px-3 py-1.5">
            {items.map((item, index) => (
              <div
                key={`${item.title}-${index}`}
                className="flex min-w-0 items-start gap-2 py-1.5"
              >
                <span
                  className={cn(
                    "mt-1.5 size-1.5 shrink-0 rounded-full",
                    statusTone(item.status)
                  )}
                />
                <div className="min-w-0 flex-1">
                  <div className="flex min-w-0 items-baseline gap-2">
                    <span className="truncate text-ui-base font-medium text-foreground">
                      {item.title || item.subtitle || "未命名"}
                    </span>
                    {item.subtitle && item.subtitle !== item.title ? (
                      <span className="truncate font-mono text-ui-xs text-foreground-subtlest">
                        {item.subtitle}
                      </span>
                    ) : null}
                    {item.meta ? (
                      <span className="ml-auto shrink-0 text-ui-xs text-foreground-subtlest">
                        {item.meta}
                      </span>
                    ) : null}
                  </div>
                  {item.description ? (
                    <p className="mt-0.5 whitespace-pre-wrap break-words text-ui-sm leading-5 text-foreground-subtle">
                      {item.description}
                    </p>
                  ) : null}
                </div>
              </div>
            ))}
          </div>
        ) : (
          <div className="rounded-xl border border-border bg-card px-3 py-2">
            <p className="text-ui-base text-foreground-subtle">
              {display.emptyText || "没有结果"}
            </p>
            {display.hint ? (
              <p className="mt-0.5 text-ui-sm text-foreground-subtlest">
                {display.hint}
              </p>
            ) : null}
          </div>
        )}
        {display.truncated ? (
          <p className="text-ui-xs text-foreground-subtlest">结果已截断。</p>
        ) : null}
        <ToolCallDetails inputText={model.inputText} />
      </div>
    </ToolRow>
  );
});
