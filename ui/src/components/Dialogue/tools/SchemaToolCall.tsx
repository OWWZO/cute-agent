import { memo } from "react";
import { Table2Icon } from "lucide-react";
import { cn } from "@/lib/utils";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type SchemaToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const SchemaToolCall = memo(function SchemaToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: SchemaToolCallProps) {
  const display = model.display.kind === "schema" ? model.display : null;
  const models = display?.models ?? [];
  const expandable = Boolean(
    models.length > 0 || display?.missing?.length || display?.hint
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
    >
      <div className="mb-2 space-y-3">
        {display.missing?.length ? (
          <p className="rounded-xl border border-warning/30 bg-warning/10 px-3 py-2 text-ui-sm text-foreground-subtle">
            未找到模型：{display.missing.join("、")}
          </p>
        ) : null}
        {display.hint && !display.missing?.length ? (
          <p className="text-ui-sm text-foreground-subtlest">{display.hint}</p>
        ) : null}

        {models.map((schemaModel, modelIndex) => (
          <section
            key={`${schemaModel.code || schemaModel.name}-${modelIndex}`}
            className="overflow-hidden rounded-xl border border-border bg-panel"
          >
            <header className="flex min-w-0 items-baseline gap-2 border-b border-border px-3 py-2">
              <span className="truncate text-ui-base font-medium text-foreground">
                {schemaModel.name || schemaModel.code || "未命名模型"}
              </span>
              {schemaModel.code ? (
                <code className="truncate font-mono text-ui-xs text-foreground-subtlest">
                  {schemaModel.code}
                </code>
              ) : null}
              <span className="ml-auto shrink-0 text-ui-xs text-foreground-subtlest">
                {schemaModel.columns?.length ?? 0} 字段
              </span>
            </header>

            <div className="max-h-64 overflow-auto px-3 py-1.5">
              {schemaModel.columns?.length ? (
                schemaModel.columns.map((column, columnIndex) => (
                  <div
                    key={`${column.id || column.name}-${columnIndex}`}
                    className="flex min-w-0 items-baseline gap-2 border-b border-border/50 py-1.5 last:border-b-0"
                  >
                    <code className="min-w-0 flex-1 truncate font-mono text-ui-base text-foreground">
                      {column.name || column.id || "字段"}
                    </code>
                    {column.type ? (
                      <span className="shrink-0 font-mono text-ui-xs text-foreground-subtlest">
                        {column.type}
                      </span>
                    ) : null}
                    {column.metric ? (
                      <span className="shrink-0 rounded-full bg-surface px-1.5 py-0.5 text-[10px] text-foreground-subtle">
                        指标
                      </span>
                    ) : null}
                    {column.timeField ? (
                      <span className="shrink-0 rounded-full bg-surface px-1.5 py-0.5 text-[10px] text-foreground-subtle">
                        时间
                      </span>
                    ) : null}
                    {column.comment ? (
                      <span className="max-w-[38%] shrink-0 truncate text-ui-xs text-foreground-subtlest">
                        {column.comment}
                      </span>
                    ) : null}
                  </div>
                ))
              ) : (
                <p className="py-2 text-ui-sm text-foreground-subtlest">
                  暂无字段。
                </p>
              )}
            </div>

            {schemaModel.metrics?.length ? (
              <div className="border-t border-border px-3 py-2">
                <h4 className="mb-1.5 text-ui-sm font-medium text-foreground-subtlest">
                  指标
                </h4>
                <div className="space-y-1">
                  {schemaModel.metrics.map((metric, metricIndex) => (
                    <div
                      key={`${metric.code || metric.name}-${metricIndex}`}
                      className="flex min-w-0 items-baseline gap-2"
                    >
                      <code className="shrink-0 font-mono text-ui-sm text-foreground">
                        {metric.code || metric.name}
                      </code>
                      {metric.name && metric.name !== metric.code ? (
                        <span className="truncate text-ui-sm text-foreground-subtle">
                          {metric.name}
                        </span>
                      ) : null}
                      {metric.formula ? (
                        <span className="min-w-0 flex-1 truncate text-right font-mono text-ui-xs text-foreground-subtlest">
                          {metric.formula}
                        </span>
                      ) : null}
                    </div>
                  ))}
                </div>
              </div>
            ) : null}

            {schemaModel.joinHints?.length ? (
              <div className="border-t border-border px-3 py-2">
                <h4 className="mb-1.5 text-ui-sm font-medium text-foreground-subtlest">
                  JOIN 提示
                </h4>
                <div className="space-y-1">
                  {schemaModel.joinHints.map((hint, hintIndex) => (
                    <pre
                      key={`${hint}-${hintIndex}`}
                      className="whitespace-pre-wrap break-words font-mono text-ui-xs leading-5 text-foreground-subtle"
                    >
                      {hint}
                    </pre>
                  ))}
                </div>
              </div>
            ) : null}

            {schemaModel.defaultFilters?.length ? (
              <div className="border-t border-border px-3 py-2">
                <h4 className="mb-1.5 text-ui-sm font-medium text-foreground-subtlest">
                  默认过滤
                </h4>
                <div className="space-y-1">
                  {schemaModel.defaultFilters.map((filter, filterIndex) => (
                    <code
                      key={`${filter}-${filterIndex}`}
                      className={cn(
                        "block whitespace-pre-wrap break-words font-mono text-ui-xs text-foreground-subtle"
                      )}
                    >
                      {filter}
                    </code>
                  ))}
                </div>
              </div>
            ) : null}
          </section>
        ))}

        {!models.length ? (
          <div className="rounded-xl border border-border bg-card px-3 py-2 text-ui-base text-foreground-subtle">
            {display.hint || "没有可展示的表结构。"}
          </div>
        ) : null}

        <ToolCallDetails inputText={model.inputText} />
      </div>
    </ToolRow>
  );
});
