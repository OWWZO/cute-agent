import { memo } from "react";
import { cn } from "@/lib/utils";

/**
 * 全站唯一的流式光标：终答、思考、工具入参共用同一视觉与节拍。
 * 闪烁与 reduced-motion 全部由 .ai-stream-cursor CSS 承担，
 * 不再各组件自带 interval/spring 双重动画。
 */
export const StreamingCursor = memo(function StreamingCursor({
  className,
}: {
  className?: string;
}) {
  return <span aria-hidden className={cn("ai-stream-cursor", className)} />;
});
