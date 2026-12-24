import * as React from "react";
import { LoaderCircleIcon } from "lucide-react";

import { DURATION, EASE_OUT_CSS, SPIN_LOOP_MS } from "@/lib/motion";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { cn } from "@/lib/utils";

/**
 * The one inline/page loading spinner (MoonSpinner is the branded
 * exception in ChatView and stays untouched). Size and colour come
 * from className; pass aria-label when it is the only loading signal,
 * otherwise it stays aria-hidden like the hand-written icons it replaces.
 * cute-spinner 带 150ms 延迟淡入（--duration-layer-exit）：快请求
 * 不闪 spinner，慢请求平滑出现。
 */
function Spinner({
  className,
  "aria-label": ariaLabel,
  ...props
}: React.ComponentProps<"svg">) {
  return (
    <LoaderCircleIcon
      data-slot="spinner"
      role={ariaLabel ? "status" : undefined}
      aria-label={ariaLabel}
      aria-hidden={ariaLabel ? undefined : true}
      className={cn("cute-spinner size-4 animate-spin", className)}
      {...props}
    />
  );
}

/**
 * pending 按钮内的 spinner 预留槽：槽宽 0↔16px spring 过渡，按钮
 * 内容平滑让位而不是插入瞬间撑宽跳版；idle 时负 margin 抵掉
 * 按钮 gap，槽不占位。调用方按钮再给 min-w 定宽则外框纹丝不动。
 */
function SpinnerSlot({
  pending,
  className,
}: {
  pending: boolean;
  className?: string;
}) {
  return (
    <span
      aria-hidden="true"
      data-pending={pending || undefined}
      className={cn(
        "inline-flex shrink-0 items-center justify-center overflow-hidden transition-[width,margin,opacity] duration-[var(--duration-dropdown)] ease-[var(--ease-spring)] motion-reduce:transition-none",
        pending ? "mr-0 w-4 opacity-100" : "-mr-1.5 w-0 opacity-0",
        className
      )}
    >
      {pending ? <Spinner className="size-4 shrink-0" /> : null}
    </span>
  );
}

/**
 * 刷新图标停转回正：spinning 时 WAAPI 匀速旋转；停止时不瞬跳回
 * 0deg，而是从当前角度继续转到下一整圈停正（时长按剩余角度
 * 比例、封顶 feedback 档）。reduced-motion 时不旋转。
 */
function SpinningIcon({
  spinning,
  className,
  children,
}: {
  spinning: boolean;
  className?: string;
  children: React.ReactNode;
}) {
  const ref = React.useRef<HTMLSpanElement>(null);
  const animationRef = React.useRef<Animation | null>(null);
  const reduce = usePrefersReducedMotion();

  React.useEffect(() => {
    const el = ref.current;
    if (!el || typeof el.animate !== "function") {
      return;
    }
    if (spinning) {
      if (reduce) {
        return;
      }
      animationRef.current?.cancel();
      animationRef.current = el.animate(
        [{ transform: "rotate(0deg)" }, { transform: "rotate(360deg)" }],
        { duration: SPIN_LOOP_MS, iterations: Number.POSITIVE_INFINITY, easing: "linear" }
      );
      return;
    }
    const running = animationRef.current;
    animationRef.current = null;
    if (!running) {
      return;
    }
    const currentMs = Number(running.currentTime ?? 0);
    const angle = ((currentMs % SPIN_LOOP_MS) / SPIN_LOOP_MS) * 360;
    running.cancel();
    if (reduce || angle === 0) {
      return;
    }
    const remaining = 360 - angle;
    el.animate(
      [
        { transform: `rotate(${angle}deg)` },
        { transform: "rotate(360deg)" },
      ],
      {
        duration: Math.max(
          DURATION.press * 1000,
          (remaining / 360) * DURATION.feedback * 1000
        ),
        easing: EASE_OUT_CSS,
      }
    );
  }, [reduce, spinning]);

  React.useEffect(
    () => () => {
      animationRef.current?.cancel();
    },
    []
  );

  return (
    <span
      ref={ref}
      aria-hidden="true"
      className={cn("inline-flex shrink-0", className)}
    >
      {children}
    </span>
  );
}

export { Spinner, SpinnerSlot, SpinningIcon };
