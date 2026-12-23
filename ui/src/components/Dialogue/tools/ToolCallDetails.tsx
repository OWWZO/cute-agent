import { useMemo, useState, type ReactNode } from "react";
import { ChevronRightIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import {
  Collapsible,
  CollapsibleContent,
  CollapsibleTrigger,
} from "@/components/ui/collapsible";
import { usePinScrollOnToggle } from "@/hooks/usePinScrollOnToggle";
import { ToolCopyButton } from "./ToolCopyButton";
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

/** 常见参数键的人话标签；原 key 降为次级小字，内部命名不占主层级。 */
const FIELD_LABELS: Record<string, string> = {
  path: "文件路径",
  file_path: "文件路径",
  filePath: "文件路径",
  command: "命令",
  query: "查询",
  url: "链接",
  content: "内容",
  prompt: "提示词",
  pattern: "匹配模式",
  name: "名称",
  title: "标题",
  description: "说明",
  timeout: "超时",
  limit: "数量上限",
  offset: "起始位置",
};

export function ToolParametersView({ value }: { value: unknown }) {
  if (
    value &&
    typeof value === "object" &&
    !Array.isArray(value) &&
    Object.keys(value as Record<string, unknown>).length > 0
  ) {
    const entries = Object.entries(value as Record<string, unknown>).filter(
      ([key]) => !INTERNAL_FIELD.test(key)
    );
    if (entries.length === 0) {
      return (
        <p className="cute-tool-detail-empty">
          参数只有内部字段，已隐藏；原始值可复制查看。
        </p>
      );
    }
    return (
      <dl className="cute-tool-detail grid max-h-72 grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-1.5 overflow-auto px-3 py-2">
        {entries.map(
          ([key, rawValue]) => {
            const field = formatFieldValue(rawValue);
            return (
              <div key={key} className="contents">
                <dt className="whitespace-nowrap text-ui-sm text-foreground-subtle">
                  {FIELD_LABELS[key] ?? key}
                  {FIELD_LABELS[key] ? (
                    <span className="ml-1.5 font-mono text-ui-sm text-foreground-subtle">
                      {key}
                    </span>
                  ) : null}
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
      <div className="cute-tool-detail max-h-72 overflow-auto px-3 py-2">
        <pre className="whitespace-pre-wrap break-words font-mono text-ui-sm leading-5 text-foreground-subtle">
          {value}
        </pre>
      </div>
    );
  }
  return (
    <div className="cute-tool-detail max-h-72 overflow-auto px-3 py-2">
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
  const [headRef, pinScroll] = usePinScrollOnToggle<HTMLButtonElement>();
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
      onOpenChange={(next) => {
        pinScroll({ expanding: next });
        setOpen(next);
      }}
    >
      <CollapsibleTrigger asChild>
        <button
          ref={headRef}
          type="button"
          className="cute-tool-details-trigger -ml-2 inline-flex min-h-7 items-center gap-1 rounded-md px-2 py-1 text-ui-sm text-foreground-subtle transition-colors hover:text-foreground"
          aria-expanded={open}
          data-testid="tool-call-details-trigger"
        >
          <ChevronRightIcon
            className={cn(
              "cute-tool-row-chevron size-3.5 shrink-0",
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
              <div className="cute-tool-section-head">
                <h4 className="cute-tool-section-title">参数</h4>
                <ToolCopyButton
                  text={
                    typeof parameterValue === "string"
                      ? parameterValue
                      : JSON.stringify(parameterValue, null, 2)
                  }
                  label="参数"
                />
              </div>
              <ToolParametersView value={parameterValue} />
            </section>
          ) : null}
          {hasRawResult ? (
            <section className="space-y-1.5">
              <div className="cute-tool-section-head">
                <h4 className="cute-tool-section-title">原始结果</h4>
                <ToolCopyButton text={rawResult ?? ""} label="原始结果" />
              </div>
              <div className="cute-tool-detail max-h-72 overflow-auto px-3 py-2">
                <pre className="whitespace-pre-wrap break-words font-mono text-ui-sm leading-5 text-foreground-subtle">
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
