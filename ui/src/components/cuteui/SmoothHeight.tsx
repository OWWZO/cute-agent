import {
  useLayoutEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";

/**
 * 高度变化是否值得过渡：首次挂载、无变化、reduced-motion 直接落定；
 * 超大跳变（整页界面一次到位）也直接落定，避免长时间裁剪内容。
 */
export function shouldAnimateHeight(
  previous: number | null,
  next: number,
  reduceMotion: boolean
): boolean {
  if (reduceMotion || previous === null) return false;
  const delta = Math.abs(next - previous);
  return delta >= 2 && delta <= 640;
}

/**
 * 容器高度平滑过渡（FLIP 式：内层自然高度测量，外层 height 过渡）。
 *
 * 流式生成时界面一点点长高，外层高度用 --duration-message 过渡跟随，
 * 下方内容被平滑推开而不是每帧跳位；过渡结束恢复 height:auto +
 * overflow:visible，弹层/图表提示不被长期裁剪。内层自然高度不受
 * 外层裁剪影响，ResizeObserver 测到的始终是真实目标高度。
 */
export function SmoothHeight({ children, enabled = true }: { children: ReactNode; enabled?: boolean }) {
  const innerRef = useRef<HTMLDivElement | null>(null);
  const previousHeightRef = useRef<number | null>(null);
  const [height, setHeight] = useState<number | null>(null);
  const reduceMotion = usePrefersReducedMotion();
  const reduceMotionRef = useRef(reduceMotion);
  reduceMotionRef.current = reduceMotion;

  useLayoutEffect(() => {
    if (!enabled) return;
    const inner = innerRef.current;
    if (!inner || typeof ResizeObserver === "undefined") return;
    const measure = () => {
      const next = inner.offsetHeight;
      const previous = previousHeightRef.current;
      previousHeightRef.current = next;
      if (shouldAnimateHeight(previous, next, reduceMotionRef.current)) {
        setHeight(next);
      } else {
        setHeight(null);
      }
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(inner);
    return () => observer.disconnect();
  }, [enabled]);

  if (!enabled) return <>{children}</>;
  return (
    <div
      data-smooth-height=""
      style={
        height === null
          ? undefined
          : {
              height,
              overflow: "hidden",
              transition:
                "height var(--duration-message) var(--ease-out)",
            }
      }
      onTransitionEnd={(event) => {
        if (event.propertyName === "height") setHeight(null);
      }}
    >
      <div ref={innerRef}>{children}</div>
    </div>
  );
}
