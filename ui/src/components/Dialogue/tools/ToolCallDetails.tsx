import { useMemo, useState, type ReactNode } from "react";
import { ChevronRightIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import {
  Collapsible,
  CollapsibleContent,
  CollapsibleTrigger,
} from "@/components/ui/collapsible";
import { ToolJsonBlock, parseToolJson } from "./ToolJsonBlock";

function formatFieldValue(value: unknown): { text: string; mono: boolean } {
  if (value === null || value === undefined) {
    return { text: "—", mono: false };
  }
  if (typeof value === "string") {
    return { text: value, mono: value.includes("\n") };
  }
  if (typeof value === "number" || typeof value === "boolean") {
    return { text: String(value), mono: false };
  }
  try {
    return { text: JSON.stringify(value, null, 2), mono: true };
  } catch {
    return { text: String(value), mono: true };
  }
}

const INTERNAL_FIELD = /(^id$|_id$|Id$|session|request|caller|trace|token$)/i;

export function ToolParametersView({ value }: { value: unknown }) {
  if (
    value &&
    typeof value === "object" &&
    !Array.isArray(value) &&
    Object.keys(value as Record<string, unknown>).length > 0
  ) {
    return (
      <dl className="grid max-h-72 grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-1.5 overflow-auto rounded-xl border border-border bg-card px-3 py-2">
        {Object.entries(value as Record<string, unknown>)
          .filter(([key]) => !INTERNAL_FIELD.test(key))
          .map(
          ([key, rawValue]) => {
            const field = formatFieldValue(rawValue);
            return (
              <div key={key} className="contents">
                <dt className="whitespace-nowrap font-mono text-ui-sm text-foreground-subtlest">
                  {key}
                </dt>
                <dd
                  className={
                    field.mono
                      ? "min-w-0 whitespace-pre-wrap break-words font-mono text-ui-sm leading-5 text-foreground-subtle"
                      : "min-w-0 whitespace-pre-wrap break-words text-ui-base leading-5 text-foreground"
                  }
                >
                  {field.text}
                </dd>
              </div>
            );
          }
        )}
      </dl>
    );
  }
  if (typeof value === "string") {
    return (
      <div className="max-h-72 overflow-auto rounded-xl border border-border bg-card px-3 py-2">
        <pre className="whitespace-pre-wrap break-words font-mono text-ui-base text-foreground-subtle">
          {value}
        </pre>
      </div>
    );
  }
  return (
    <div className="max-h-72 overflow-auto rounded-xl border border-border bg-card px-3 py-2">
      <ToolJsonBlock data={value as Record<string, unknown> | unknown[]} />
    </div>
  );
}

type ToolCallDetailsProps = {
  inputText?: string;
  parameters?: unknown;
  rawResult?: string;
  children?: ReactNode;
};

/**
 * 工具卡的二级“调用详情”。
 *
 * 参数、原始 JSON 这类调试信息默认不出现在主内容区，只在用户主动展开时展示。
 * MCP 卡与列表 / 结构 / 产物 / 通用兜底卡共用这一个入口。
 */
export function ToolCallDetails({
  inputText,
  parameters,
  rawResult,
  children,
}: ToolCallDetailsProps) {
  const [open, setOpen] = useState(false);
  const parameterValue = useMemo(() => {
    if (parameters !== undefined && parameters !== null) {
      return parseToolJson(parameters) ?? parameters;
    }
    return parseToolJson(inputText);
  }, [inputText, parameters]);
  const parameterText =
    typeof parameterValue === "string" ? parameterValue : "";
  const hasParameters =
    parameterValue !== undefined &&
    parameterValue !== null &&
    (typeof parameterValue !== "string" || parameterText.trim().length > 0);
  const hasRawResult = Boolean(rawResult?.trim());

  if (!hasParameters && !hasRawResult && !children) {
    return null;
  }

  return (
    <Collapsible
      className="group/details"
      open={open}
      onOpenChange={setOpen}
    >
      <CollapsibleTrigger asChild>
        <button
          type="button"
          className="-ml-2 inline-flex items-center gap-1 rounded-md px-2 py-1 text-ui-sm text-foreground-subtlest transition-colors hover:text-foreground"
          data-testid="tool-call-details-trigger"
        >
          <ChevronRightIcon
            className={cn(
              "size-3.5 shrink-0 transition-transform",
              open && "rotate-90"
            )}
          />
          调用详情
        </button>
      </CollapsibleTrigger>
      <CollapsibleContent>
        <div className="space-y-3 pt-2">
          {hasParameters ? (
            <section className="space-y-1.5">
              <h4 className="text-ui-sm font-medium text-foreground-subtlest">
                参数
              </h4>
              <ToolParametersView value={parameterValue} />
            </section>
          ) : null}
          {hasRawResult ? (
            <section className="space-y-1.5">
              <h4 className="text-ui-sm font-medium text-foreground-subtlest">
                原始结果
              </h4>
              <div className="max-h-72 overflow-auto rounded-xl border border-border bg-card px-3 py-2">
                <pre className="whitespace-pre-wrap break-words font-mono text-ui-base text-foreground-subtle">
                  {rawResult}
                </pre>
              </div>
            </section>
          ) : null}
          {children}
        </div>
      </CollapsibleContent>
    </Collapsible>
  );
}
