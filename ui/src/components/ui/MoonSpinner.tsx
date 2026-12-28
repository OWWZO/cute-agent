import { MoonLoader, type MoonLoaderState } from "./MoonLoader";
import { cn } from "@/lib/utils";

/**
 * MoonSpinner 等待图标（王个人印记）：2026-12-28 王拍板由月相 emoji
 * 升级为 Moon canvas 明暗界线球体；同日执行界面彩球抹去、主页彩球保留，
 * 运行状态改由 MoonLoader 按阶段转。默认 waiting 呼吸；fast 时 working 快转，
 * 调用方也可显式传 state（如首帧 waiting 位传 thinking 让它转）。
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
