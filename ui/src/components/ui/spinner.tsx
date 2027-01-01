import * as React from "react";

import { DURATION, EASE_OUT_CSS, SPIN_LOOP_MS } from "@/lib/motion";
import { useDelayedFlag } from "@/hooks/useDelayedFlag";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { cn } from "@/lib/utils";

/**
 * The one inline/page loading spinner (MoonSpinner is the branded
 * exception in ChatView and stays untouched). Size and colour come
 * from className; pass aria-label when it is the only loading signal,
 * otherwise it stays aria-hidden like the hand-written icons it replaces.
 * cute-spinner 带 150ms 延迟淡入（--duration-layer-exit）：快请求
 * 不闪 spinner，慢请求平滑出现。
 * reduced-motion 下停转（DESIGN §8.2）：不挂 cute-spinner/animate-spin，
 * 只留静态图标 + aria-label/aria-busy 或调用方可见文案表达等待。
 * motion-utilities.css 里 reduced 保留旋转的规则因此不再命中本组件，
 * 集成人可删那条冲突规则。
 */
function Spinner({
  className,
  "aria-label": ariaLabel,
  ...props
}: React.ComponentProps<"svg">) {
  const reduce = usePrefersReducedMotion();
  // 内联 lucide loader-circle 的 path（ISC），不 import 图标 barrel 包：
  // Spinner 在入口链上（App/Loading），barrel 会让 dev 逐个请求上千图标模块。
  return (
    <svg
      xmlns="http://www.w3.org/2000/svg"
      width="24"
      height="24"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      data-slot="spinner"
      role={ariaLabel ? "status" : undefined}
      aria-label={ariaLabel}
      aria-busy={ariaLabel ? true : undefined}
      aria-hidden={ariaLabel ? undefined : true}
      className={cn(
        "size-4",
        reduce ? undefined : "cute-spinner animate-spin",
        className
      )}
      {...props}
    >
      <path d="M21 12a9 9 0 1 1-6.219-8.56" />
    </svg>
  );
}

/**
 * pending 按钮内的 spinner 预留槽：槽宽 0↔16px spring 过渡，按钮
 * 内容平滑让位而不是插入瞬间撑宽跳版；idle 时负 margin 抵掉
 * 按钮 gap，槽不占位。调用方按钮再给 min-w 定宽则外框纹丝不动。
 * 显隐经 useDelayedFlag(300/500) 防闪（DESIGN §22.4/017）：
 * 快请求槽根本不展开。能用 Button 的地方优先 Button loading，
 * 本槽留给原生按钮/审批行等非 Button 表面。
 */
function SpinnerSlot({
  pending,
  className,
}: {
  pending: boolean;
  className?: string;
}) {
  const show = useDelayedFlag(pending, 300, 500);
  return (
    <span
      aria-hidden="true"
      data-pending={pending || undefined}
      className={cn(
        "inline-flex shrink-0 items-center justify-center overflow-hidden transition-[width,margin,opacity] duration-[var(--duration-dropdown)] ease-[var(--ease-spring)] motion-reduce:transition-none",
        show ? "mr-0 w-4 opacity-100" : "-mr-1.5 w-0 opacity-0",
        className
      )}
    >
      {show ? <Spinner className="size-4 shrink-0" /> : null}
    </span>
  );
}

type SpinHandle = {
  animation: Animation;
  from: number;
  span: number;
  duration: number;
  infinite: boolean;
};

/** 当前呈现角度：按句柄记录的起点/跨度/时长从 currentTime 推。 */
function angleOf(handle: SpinHandle): number {
  const currentMs = Number(handle.animation.currentTime ?? 0);
  if (!Number.isFinite(currentMs) || handle.duration <= 0) {
    return handle.from;
  }
  const cycles = currentMs / handle.duration;
  const progress = handle.infinite
    ? cycles - Math.floor(cycles)
    : Math.min(1, Math.max(0, cycles));
  return handle.from + handle.span * progress;
}

/**
 * 刷新图标停转回正：spinning 时 WAAPI 匀速旋转；停止时不瞬跳回
 * 0deg，而是从当前角度继续转到下一整圈停正（时长按剩余角度
 * 比例、封顶 feedback 档）。
 * 单句柄：旋转与回正共用一个 ref，任何切换（再刷新、开启
 * reduced、离屏、卸载）先取消旧句柄再决定下一步，同一时刻至多
 * 一个有效动画；再刷新从回正的当前角度继续，不叠加、不跳角。
 * reduced-motion 时不旋转、不回正，静态图标靠 label/调用方文案。
 */
function SpinningIcon({
  spinning,
  className,
  label,
  children,
}: {
  spinning: boolean;
  className?: string;
  /** 图标单独表达工作状态时传：给出 role=status 与 aria-busy。 */
  label?: string;
  children: React.ReactNode;
}) {
  const ref = React.useRef<HTMLSpanElement>(null);
  const handleRef = React.useRef<SpinHandle | null>(null);
  const angleRef = React.useRef(0);
  const [visible, setVisible] = React.useState(true);
  const reduce = usePrefersReducedMotion();

  React.useEffect(() => {
    const el = ref.current;
    if (!el || typeof IntersectionObserver !== "function") {
      return;
    }
    const observer = new IntersectionObserver(
      (entries) => {
        setVisible(entries[0]?.isIntersecting ?? true);
      },
      { rootMargin: "64px" }
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, []);

  React.useEffect(() => {
    const el = ref.current;
    const previous = handleRef.current;
    if (previous) {
      angleRef.current = angleOf(previous);
      previous.animation.cancel();
      handleRef.current = null;
    }
    if (!el || typeof el.animate !== "function" || reduce || !visible) {
      return;
    }
    const angle = angleRef.current;
    if (spinning) {
      const animation = el.animate(
        [
          { transform: `rotate(${angle}deg)` },
          { transform: `rotate(${angle + 360}deg)` },
        ],
        {
          duration: SPIN_LOOP_MS,
          iterations: Number.POSITIVE_INFINITY,
          easing: "linear",
        }
      );
      handleRef.current = {
        animation,
        from: angle,
        span: 360,
        duration: SPIN_LOOP_MS,
        infinite: true,
      };
      return;
    }
    const normalized = ((angle % 360) + 360) % 360;
    if (!previous || normalized === 0) {
      angleRef.current = 0;
      return;
    }
    const remaining = 360 - normalized;
    const duration = Math.max(
      DURATION.press * 1000,
      (remaining / 360) * DURATION.feedback * 1000
    );
    const animation = el.animate(
      [
        { transform: `rotate(${angle}deg)` },
        { transform: `rotate(${angle + remaining}deg)` },
      ],
      { duration, easing: EASE_OUT_CSS }
    );
    handleRef.current = {
      animation,
      from: angle,
      span: remaining,
      duration,
      infinite: false,
    };
    angleRef.current = angle + remaining;
  }, [reduce, spinning, visible]);

  React.useEffect(
    () => () => {
      handleRef.current?.animation.cancel();
      handleRef.current = null;
    },
    []
  );

  return (
    <span
      ref={ref}
      role={label ? "status" : undefined}
      aria-label={label}
      aria-busy={label ? spinning : undefined}
      aria-hidden={label ? undefined : true}
      className={cn("inline-flex shrink-0", className)}
    >
      {children}
    </span>
  );
}

export { Spinner, SpinnerSlot, SpinningIcon };
