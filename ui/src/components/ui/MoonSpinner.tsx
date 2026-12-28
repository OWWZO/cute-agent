import { MoonLoader, type MoonLoaderState } from "./MoonLoader";
import { cn } from "@/lib/utils";

/**
 * MoonSpinner 等待图标（王个人印记）：2026-12-28 王拍板由月相 emoji
 * 升级为 Moon canvas 明暗界线球体，只换等待位本体，AnimatedOrb 不动。
 * 默认 waiting 呼吸；fast 时 working 快转。
 */
const SIZES = { sm: 14, md: 18, lg: 24 } as const;

export function MoonSpinner({
  size = "md",
  fast = false,
  state,
  label,
  className,
}: {
  size?: "sm" | "md" | "lg";
  fast?: boolean;
  state?: MoonLoaderState;
  label: string;
  className?: string;
}) {
  return (
    <MoonLoader
      state={state ?? (fast ? "working" : "waiting")}
      size={SIZES[size]}
      label={label}
      className={cn("ui-moon", `ui-moon--${size}`, className)}
    />
  );
}
