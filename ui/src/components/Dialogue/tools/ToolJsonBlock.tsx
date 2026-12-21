import ReactJsonPretty from "react-json-pretty";
import { memo } from "react";
import { cn } from "@/lib/utils";

export type ToolJsonValue = Record<string, unknown> | unknown[];

const jsonTheme = {
  main:
    "margin:0;padding:0;background:transparent;color:var(--apple-syntax-fg);font-family:var(--font-mono);font-size:12.5px;line-height:1.6;letter-spacing:0;white-space:pre-wrap;word-break:break-word;overflow-wrap:anywhere;tab-size:2",
  key: "color:var(--apple-syntax-key);font-weight:500",
  string: "color:var(--apple-syntax-string)",
  value: "color:var(--apple-syntax-number)",
  boolean: "color:var(--apple-syntax-boolean);font-weight:500",
  error: "color:var(--apple-status-failed-text)",
};

/**
 * 把工具入参 / 出参解析成可渲染的 JSON 值。
 *
 * 部分后端工具会把 JSON **再序列化一层**当字符串返回（例如 `"{\"a\":1}"`），
 * 所以字符串解析成功、但结果仍是字符串时再解一层。解不出来（含 `"hello"`
 * 这种合法但非对象的字符串）统一返回 `undefined`，由调用方退回纯文本渲染。
 */
export function parseToolJson(value: unknown): ToolJsonValue | undefined {
  if (value && typeof value === "object") {
    return value as ToolJsonValue;
  }
  if (typeof value !== "string" || !value.trim()) {
    return undefined;
  }

  try {
    const parsed = JSON.parse(value);
    if (parsed && typeof parsed === "object") {
      return parsed as ToolJsonValue;
    }
    if (typeof parsed === "string" && parsed.trim()) {
      // 双重编码：第一层解出来还是 JSON 字符串，再解一层。
      const nested = JSON.parse(parsed);
      return nested && typeof nested === "object"
        ? (nested as ToolJsonValue)
        : undefined;
    }
  } catch {
    return undefined;
  }
  return undefined;
}

/**
 * JSON 展示块。
 *
 * `memo` 是这里的关键：`ReactJsonPretty` 每次渲染都要把整个对象
 * `JSON.stringify` 一遍再逐 token 上色（实测 2000 条约 15ms）。调用方
 * （`ToolOutputBlock`）用内容哈希缓存解析结果，拿到的是**同一个对象引用**，
 * 只有配上 `memo` 才能真正跳过重渲染 —— 两者缺一不可。
 */
export const ToolJsonBlock: CuteType.FC<{
  data: ToolJsonValue;
  className?: string;
}> = memo(({ data, className }) => (
  <div className={cn("cute-tool-json", className)} data-testid="tool-json-block">
    <ReactJsonPretty
      data={data as object}
      space={2}
      theme={jsonTheme}
      themeClassName="__tool-inline-json__"
    />
  </div>
));

ToolJsonBlock.displayName = "ToolJsonBlock";
