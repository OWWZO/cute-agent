import * as React from "react"
import { cn } from "@/lib/utils"
import { Tooltip as TooltipPrimitive } from "radix-ui"

/**
 * 全站 tooltip 统一节拍（DESIGN §22.4/025 标签档）：悬停 500ms 才出
 * （不抢戏），与触发器间隔 8px（§22.3/026）；刚关掉一个后 400ms 内
 * 移到相邻触发器立即显示，超时恢复 500ms。
 */
export const TOOLTIP_DELAY_MS = 500
export const TOOLTIP_SKIP_DELAY_MS = 400
export const TOOLTIP_SIDE_OFFSET = 8

/**
 * Provider 作用域标记：SimpleTooltip 据此判断祖先是否已有
 * TooltipProvider。有则共用（侧栏几十行共用一个，不再每行
 * 各挂一个 Provider），没有则自带，保持随处可用的旧语义。
 */
const TooltipProviderScopeContext = React.createContext(false)

function TooltipProvider({
  delayDuration = TOOLTIP_DELAY_MS,
  skipDelayDuration = TOOLTIP_SKIP_DELAY_MS,
  ...props
}: React.ComponentProps<typeof TooltipPrimitive.Provider>) {
  return (
    <TooltipProviderScopeContext.Provider value={true}>
      <TooltipPrimitive.Provider
        data-slot="tooltip-provider"
        delayDuration={delayDuration}
        skipDelayDuration={skipDelayDuration}
        {...props}
      />
    </TooltipProviderScopeContext.Provider>
  )
}

function Tooltip({
  ...props
}: React.ComponentProps<typeof TooltipPrimitive.Root>) {
  return <TooltipPrimitive.Root data-slot="tooltip" {...props} />
}

function TooltipTrigger({
  ...props
}: React.ComponentProps<typeof TooltipPrimitive.Trigger>) {
  return <TooltipPrimitive.Trigger data-slot="tooltip-trigger" {...props} />
}

function TooltipContent({
  className,
  sideOffset = TOOLTIP_SIDE_OFFSET,
  collisionPadding = 16,
  children,
  ...props
}: React.ComponentProps<typeof TooltipPrimitive.Content>) {
  return (
    <TooltipPrimitive.Portal>
      <TooltipPrimitive.Content
        data-slot="tooltip-content"
        sideOffset={sideOffset}
        collisionPadding={collisionPadding}
        className={cn(
          "apple-material-menu z-50 inline-flex w-fit max-w-xs origin-(--radix-tooltip-content-transform-origin) items-center gap-1.5 px-3 py-1.5 text-ui-sm text-foreground has-data-[slot=kbd]:pr-1.5 duration-[var(--duration-tooltip)] ease-[var(--ease-out)] **:data-[slot=kbd]:relative **:data-[slot=kbd]:isolate **:data-[slot=kbd]:z-50 **:data-[slot=kbd]:rounded-sm apple-layer-enter data-closed:animate-out data-closed:fade-out-0 data-closed:zoom-out-95",
          className
        )}
        {...props}
      >
        {children}
        <TooltipPrimitive.Arrow className="z-50 size-2.5 translate-y-[calc(-50%_-_2px)] rotate-45 rounded-xs fill-[var(--apple-material-menu)]" />
      </TooltipPrimitive.Content>
    </TooltipPrimitive.Portal>
  )
}

/**
 * 原生 title 的统一替代：祖先有 TooltipProvider 时共用它，
 * 没有时自带一个，任何位置可直接包住一个触发元素，
 * 不依赖祖先有没有 TooltipProvider（与 TabTitleTooltip 同一理由）。
 * label 为空时不挂 tooltip，原样渲染 children。
 * 禁用按钮不会派发指针事件，调用方需用 span 包一层再传进来，
 * 否则禁用原因永远看不见。
 */
function SimpleTooltip({
  label,
  side = "top",
  suppressed = false,
  children,
}: {
  label: React.ReactNode
  side?: React.ComponentProps<typeof TooltipPrimitive.Content>["side"]
  /**
   * 触发器同时挂菜单时传菜单 open：菜单打开即收起 tooltip，且关闭后
   * 焦点回到触发器 / 指针还停在上面时不立刻复活（受控 open 已落 false，
   * 要等下一次 hover/focus 事件才再出），避免菜单关了 tooltip 还挂着。
   */
  suppressed?: boolean
  children: React.ReactElement
}) {
  const [open, setOpen] = React.useState(false)
  const hasProviderScope = React.useContext(TooltipProviderScopeContext)
  React.useEffect(() => {
    if (suppressed) setOpen(false)
  }, [suppressed])
  if (label == null || label === "") return children
  const tooltip = (
    <Tooltip
      open={suppressed ? false : open}
      onOpenChange={(next) => {
        if (!suppressed) setOpen(next)
      }}
    >
      <TooltipTrigger asChild>{children}</TooltipTrigger>
      <TooltipContent side={side}>{label}</TooltipContent>
    </Tooltip>
  )
  return hasProviderScope ? tooltip : <TooltipProvider>{tooltip}</TooltipProvider>
}

export { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger, SimpleTooltip }
