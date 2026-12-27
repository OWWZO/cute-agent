import { cn } from "@/lib/utils";

type AnimatedOrbProps = {
  className?: string;
  variant?: "default" | "red";
  size?: number;
};

/**
 * Cute 品牌玻璃球：复用产品页 `/images/cute-wave.webp` 的通透玻璃球裁切，
 * 不再用多层 blur 圆点叠加 hue-rotate（大尺寸下像失焦色雾、且每帧重算滤镜）。
 * `variant="red"` 保留给告警/特殊品牌位做色相偏移。
 */
export function AnimatedOrb({
  className,
  variant = "default",
  size = 32,
}: AnimatedOrbProps) {
  return (
    <span
      className={cn("cute-glass-orb inline-block shrink-0 select-none rounded-full", className)}
      style={{ width: size, height: size }}
      data-orb-variant={variant === "red" ? "red" : undefined}
      aria-hidden="true"
    />
  );
}
