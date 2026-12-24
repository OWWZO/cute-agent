import { CheckIcon, CopyIcon } from "lucide-react";
import { cn } from "@/lib/utils";

/** 复制成功反馈停留时长：全站复制按钮统一一档，不再 1400~2000 各写。 */
export const COPY_FEEDBACK_MS = 1600;

/**
 * 复制成功图标交叉淡入（140ms）：复制/对勾同槽叠放，靠 opacity+scale
 * 切换，不瞬切、不占位跳动。各复制按钮共用，避免五处各写一遍。
 */
export function CopyFeedbackIcon({
  copied,
  className,
}: {
  copied: boolean;
  className?: string;
}) {
  const iconClass =
    "absolute inset-0 size-full transition-[opacity,transform] duration-[var(--duration-fast)] ease-out motion-reduce:transition-none";
  return (
    <span
      aria-hidden
      className={cn("relative inline-block size-4 shrink-0", className)}
    >
      <CopyIcon
        className={cn(iconClass, copied ? "scale-[0.8] opacity-0" : "scale-100 opacity-100")}
      />
      <CheckIcon
        className={cn(iconClass, copied ? "scale-100 opacity-100" : "scale-[0.8] opacity-0")}
      />
    </span>
  );
}
