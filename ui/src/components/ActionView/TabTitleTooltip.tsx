import type { ComponentProps, ReactNode } from "react";
import {
  Tooltip,
  TooltipContent,
  TooltipProvider,
  TooltipTrigger,
  TOOLTIP_DELAY_MS,
} from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";

/**
 * tab 标题的悬停提示（移植 ZCode `SidePaneTabTitleTooltip.tsx`）。
 *
 * 契约三条，缺一条手感就不对：
 * - delay 与全站统一（TOOLTIP_DELAY_MS）：标题本身是**渐隐**裁切而不是
 *   省略号，不悬停看不到全名，提示节奏与其它 tooltip 一致即可。
 * - `skipDelayDuration={0}`：关掉「刚看过一个就立刻显示下一个」的快通道 ——
 *   鼠标横扫一排 tab 时不该连续弹提示。
 * - `side="bottom"`：提示在 tab 条下方，不遮住 tab 自己。
 *
 * 组件内部自带 Provider（ZCode 也是每个 tab 一个）：这样调用方只需替换原来的
 * `<button>`，不用在 tab 列表外面多套一层容器、也不必给整块内容重排缩进。
 */
type TabTitleTooltipProps = Omit<
  ComponentProps<"button">,
  "type" | "onClick" | "children"
> & {
  label: string;
  onActivate: () => void;
  children: ReactNode;
};

export function TabTitleTooltip({
  label,
  onActivate,
  children,
  className,
  ...buttonProps
}: TabTitleTooltipProps) {
  return (
    <TooltipProvider delayDuration={TOOLTIP_DELAY_MS} skipDelayDuration={0}>
      <Tooltip>
        <TooltipTrigger asChild>
          <button
            {...buttonProps}
            type="button"
            onClick={onActivate}
            className={cn(
              "flex min-w-0 flex-1 items-center gap-1.5 text-left",
              className
            )}
          >
            {children}
          </button>
        </TooltipTrigger>
        <TooltipContent side="bottom" sideOffset={6}>
          {label}
        </TooltipContent>
      </Tooltip>
    </TooltipProvider>
  );
}
