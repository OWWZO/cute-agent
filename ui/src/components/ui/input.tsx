import * as React from "react"
import { cn } from "@/lib/utils"

/**
 * 表单输入原语的唯一几何：h-10 / rounded-md（--radius-md 11px）/ 左内距
 * px-3.5，与默认 Button（h-10）同高并排不跳。SearchField / InputGroup /
 * Select / Textarea / MultiSelect 都从这里取，调用方不要再用 h-* /
 * rounded-* / pl-* 覆写出第二套（紧凑场景走显式 size 变体）。
 */
export const inputPrimitiveClassName = "h-10 rounded-md px-3.5"

function Input({ className, type, ...props }: React.ComponentProps<"input">) {
  return (
    <input
      type={type}
      data-slot="input"
      className={cn(
        inputPrimitiveClassName,
        "w-full min-w-0 border border-input-border bg-input py-1 text-mobile-input-safe transition-colors outline-none file:inline-flex file:h-6 file:border-0 file:bg-transparent file:text-ui-base file:font-normal file:text-foreground placeholder:text-muted-foreground focus-visible:border-ring focus-visible:bg-background focus-visible:shadow-[var(--focus-ring)] disabled:pointer-events-none disabled:cursor-not-allowed disabled:bg-input/50 disabled:opacity-50 aria-invalid:border-destructive aria-invalid:ring-3 aria-invalid:ring-destructive/20 md:text-ui-base dark:aria-invalid:border-destructive/50 dark:aria-invalid:ring-destructive/40",
        className
      )}
      {...props}
    />
  )
}

export { Input }
