import { useEffect, useRef, useState } from "react";
import { CheckIcon, CopyIcon } from "lucide-react";
import { cn } from "@/lib/utils";

/**
 * 工具详情段的复制按钮：参数 / 结果 / 错误 / 原始结果共用。
 * 复制成功给对勾反馈 1.6s，不弹 toast 打断阅读（HIG feedback 就近）。
 */
export function ToolCopyButton({
  text,
  label,
  className,
}: {
  text: string;
  /** 复制对象的人话名，如「参数」「结果」 */
  label: string;
  className?: string;
}) {
  const [copied, setCopied] = useState(false);
  const timerRef = useRef<number | null>(null);

  useEffect(
    () => () => {
      if (timerRef.current !== null) {
        window.clearTimeout(timerRef.current);
      }
    },
    []
  );

  const handleCopy = async () => {
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      return;
    }
    setCopied(true);
    if (timerRef.current !== null) {
      window.clearTimeout(timerRef.current);
    }
    timerRef.current = window.setTimeout(() => setCopied(false), 1600);
  };

  if (!text) {
    return null;
  }

  return (
    <button
      type="button"
      className={cn("cute-tool-copy", copied && "is-copied", className)}
      aria-label={copied ? `已复制${label}` : `复制${label}`}
      title={copied ? "已复制" : `复制${label}`}
      onClick={() => void handleCopy()}
    >
      {copied ? (
        <CheckIcon aria-hidden />
      ) : (
        <CopyIcon aria-hidden />
      )}
      <span aria-live="polite">{copied ? "已复制" : "复制"}</span>
    </button>
  );
}
