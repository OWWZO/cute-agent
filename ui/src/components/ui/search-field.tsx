import * as React from "react";
import { Search, X } from "lucide-react";

import { cn } from "@/lib/utils";

export interface SearchFieldProps
  extends Omit<
    React.ComponentProps<"input">,
    "type" | "value" | "onChange" | "onKeyDown"
  > {
  value: string;
  onValueChange: (value: string) => void;
  /** Esc 的去向：不传时 Esc 只清词；侧栏这类可收起的搜索传关闭动作。 */
  onEscape?: () => void;
  onKeyDown?: React.KeyboardEventHandler<HTMLInputElement>;
  /** 结果条数：只进 aria-live 播报，不占视觉位。 */
  resultCount?: number;
  /** 外层容器类名（宽度等布局），input 本身走 className。 */
  wrapperClassName?: string;
  inputRef?: React.Ref<HTMLInputElement>;
}

/**
 * 全站统一搜索框：放大镜图标、清除钮、Esc 清除/收起、结果计数播报。
 * 此前侧栏/FileList/工具目录各写一套，清除与 Esc 行为不一致。
 */
function SearchField({
  value,
  onValueChange,
  onEscape,
  onKeyDown,
  resultCount,
  wrapperClassName,
  className,
  inputRef,
  placeholder = "搜索",
  "aria-label": ariaLabel,
  ...props
}: SearchFieldProps) {
  const localRef = React.useRef<HTMLInputElement>(null);
  const setRef = (node: HTMLInputElement | null) => {
    localRef.current = node;
    if (typeof inputRef === "function") inputRef(node);
    else if (inputRef && typeof inputRef === "object") {
      (inputRef as React.MutableRefObject<HTMLInputElement | null>).current =
        node;
    }
  };

  return (
    <div className={cn("relative", wrapperClassName)}>
      <Search
        aria-hidden="true"
        className="pointer-events-none absolute left-3.5 top-1/2 size-4 -translate-y-1/2 text-foreground-subtlest"
      />
      <input
        ref={setRef}
        type="text"
        role="searchbox"
        value={value}
        placeholder={placeholder}
        aria-label={ariaLabel ?? placeholder}
        onChange={(event) => onValueChange(event.target.value)}
        onKeyDown={(event) => {
          if (event.key === "Escape" && !event.nativeEvent.isComposing) {
            event.preventDefault();
            event.stopPropagation();
            if (onEscape) onEscape();
            else if (value) onValueChange("");
            return;
          }
          onKeyDown?.(event);
        }}
        className={cn(
          // 与 inputPrimitiveClassName 同高同圆角；px-3.5 不带进来，
          // 左右内距由图标/清除钮位置单独定（cn 不合并 px 与 pl/pr）。
          "h-10 rounded-md w-full border border-chat-border bg-chat-surface pl-[2.375rem] pr-9 text-ui-caption text-chat-text outline-none transition-colors placeholder:text-chat-text-soft focus:border-chat-border-strong",
          className
        )}
        {...props}
      />
      {value ? (
        <button
          type="button"
          aria-label="清除搜索"
          onClick={() => {
            onValueChange("");
            localRef.current?.focus();
          }}
          // 28px 热区，图标仍 14px。
          className="absolute right-0.5 top-1/2 flex size-7 -translate-y-1/2 items-center justify-center rounded-md text-chat-text-muted transition-colors hover:text-chat-text"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      ) : null}
      {resultCount != null && value.trim() ? (
        <span role="status" className="sr-only">
          {resultCount} 条结果
        </span>
      ) : null}
    </div>
  );
}

export { SearchField };
