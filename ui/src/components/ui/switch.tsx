"use client"

import * as React from "react"
import { cn } from "@/lib/utils"
import { Switch as SwitchPrimitive } from "radix-ui"

function Switch({
  className,
  size = "default",
  ...props
}: React.ComponentProps<typeof SwitchPrimitive.Root> & {
  size?: "sm" | "default"
}) {
  return (
    <SwitchPrimitive.Root
      data-slot="switch"
      data-size={size}
      className={cn(
        "cute-switch peer group/switch relative inline-flex shrink-0 items-center rounded-full border border-transparent transition-[background-color,border-color,box-shadow] duration-[var(--duration-base)] ease-out outline-none group-has-[:focus-visible]/field-label:border-transparent group-has-[:focus-visible]/field-label:ring-0 after:absolute after:-inset-x-3 after:-inset-y-2 focus-visible:border-ring focus-visible:shadow-[var(--focus-ring)] aria-invalid:border-destructive aria-invalid:ring-3 aria-invalid:ring-destructive/20 data-[size=default]:h-[24px] data-[size=default]:w-[42px] data-[size=sm]:h-[14px] data-[size=sm]:w-[24px] dark:aria-invalid:border-destructive/50 dark:aria-invalid:ring-destructive/40 data-[state=checked]:bg-[var(--apple-switch-on)] data-[state=unchecked]:bg-[var(--apple-switch-off)] disabled:cursor-not-allowed disabled:opacity-50",
        className
      )}
      {...props}
    >
      <SwitchPrimitive.Thumb
        data-slot="switch-thumb"
        // 几何单坐标（边框盒）：default 内宽 40-圆点 22=行程 18；
        // sm 内宽 22-12=10；按压拉长（28/16，motion-utilities.css）
        // 时选中端右缘固定，行程回收到 12/6，reduced 不拉长保持
        // 18/10。坐标只走 translate 一处。
        className="cute-switch-thumb pointer-events-none block rounded-full bg-[var(--apple-switch-thumb)] ring-0 transition-[translate,width] duration-[var(--duration-base)] ease-[var(--ease-spring)] motion-reduce:transition-none group-data-[size=default]/switch:size-[22px] group-data-[size=default]/switch:shadow-[0_1px_3px_rgba(0,0,0,0.22)] group-data-[size=sm]/switch:size-3 data-[state=unchecked]:translate-x-0 group-data-[size=default]/switch:data-[state=checked]:translate-x-[18px] group-data-[size=sm]/switch:data-[state=checked]:translate-x-[10px] group-data-[size=default]/switch:group-active/switch:data-[state=checked]:translate-x-[12px] group-data-[size=sm]/switch:group-active/switch:data-[state=checked]:translate-x-[6px] motion-reduce:group-data-[size=default]/switch:group-active/switch:data-[state=checked]:translate-x-[18px] motion-reduce:group-data-[size=sm]/switch:group-active/switch:data-[state=checked]:translate-x-[10px]"
      />
    </SwitchPrimitive.Root>
  )
}

export { Switch }
