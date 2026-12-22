import { memo } from "react";
import { Table2Icon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { ToolFileChip } from "./ToolFileChip";
import { toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type TableToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
  onOpenWorkspace?: () => boolean | void;
};

export const TableToolCall = memo(function TableToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
  onOpenWorkspace,
}: TableToolCallProps) {
  const display = model.display.kind === "table" ? model.display : null;
  const columns = display?.columns ?? [];
  const rows = display?.rows ?? [];
  const planRows = display?.planRows ?? [];
  const file = display?.file;
  const expandable = Boolean(
    columns.length > 0 ||
      rows.length > 0 ||
      planRows.length > 0 ||
      file ||
      display?.hint
  );
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  if (!display) {
    return null;
  }

  const hiddenRows =
    typeof display.rowCount === "number" && display.rowCount > rows.length;

  return (
    <ToolRow
      status={model.status}
      icon={<Table2Icon className="size-4 shrink-0" />}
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
      onOpenWorkspace={file && onOpenWorkspace ? onOpenWorkspace : undefined}
    >
      <div className="mb-2 space-y-3">
        {planRows.length > 0 ? (
          <div className="max-h-64 space-y-1 overflow-auto rounded-xl border border-border bg-panel px-3 py-2 font-mono text-ui-sm leading-5 text-foreground-subtle">
            {planRows.map((line, index) => (
              <div key={index} className="whitespace-pre-wrap break-words">
                {line}
              </div>
            ))}
          </div>
        ) : null}

        {columns.length > 0 ? (
          <div className="overflow-hidden rounded-xl border border-border bg-panel">
            <div className="max-h-64 overflow-auto">
              <table className="w-full border-collapse text-left text-ui-sm">
                <thead className="sticky top-0 bg-card">
                  <tr>
                    {columns.map((column, index) => (
                      <th
                        key={`${column.name}-${index}`}
                        className="whitespace-nowrap border-b border-border px-3 py-1.5 font-medium text-foreground-subtle"
                      >
                        <span>{column.name || `列 ${index + 1}`}</span>
                        {column.type ? (
                          <span className="ml-1.5 font-mono text-ui-xs text-foreground-subtlest">
                            {column.type}
                          </span>
                        ) : null}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {rows.map((row, rowIndex) => (
                    <tr
                      key={rowIndex}
                      className="border-b border-border/50 last:border-b-0"
                    >
                      {columns.map((_, columnIndex) => (
                        <td
                          key={columnIndex}
                          className="max-w-[220px] truncate whitespace-nowrap px-3 py-1.5 text-foreground"
                          title={row[columnIndex] ?? ""}
                        >
                          {row[columnIndex] || "—"}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {rows.length === 0 ? (
              <p className="px-3 py-2 text-ui-base text-foreground-subtle">
                {display.hint || "查询成功，但没有返回数据。"}
              </p>
            ) : null}
          </div>
        ) : null}

        {file || hiddenRows || (display.hint && rows.length > 0) ? (
          <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-ui-sm text-foreground-subtlest">
            {file ? (
              <ToolFileChip
                path={file.path || file.name || ""}
                label={file.name}
                onOpen={onOpenWorkspace}
              />
            ) : null}
            {hiddenRows && rows.length > 0 ? (
              <span>仅展示前 {rows.length} 行</span>
            ) : null}
            {display.hint && rows.length > 0 ? (
              <span>{display.hint}</span>
            ) : null}
          </div>
        ) : null}

        {!columns.length && !planRows.length && display.hint ? (
          <p className="rounded-xl border border-border bg-card px-3 py-2 text-ui-base text-foreground-subtle">
            {display.hint}
          </p>
        ) : null}

        <ToolCallDetails inputText={model.inputText} />
      </div>
    </ToolRow>
  );
});
