"use client"

import * as React from "react"

import { DURATION } from "@/lib/motion"
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion"
import { cn } from "@/lib/utils"

/**
 * 共享展开容器（动效批3）：grid-template-rows 0fr↔1fr 高度过渡，
 * 替代散落的 cute-expand-enter 条件渲染（只有进场、收起瞬切）。
 *
 * - 可打断：grid fr 过渡本身可中途反向，从当前高度续跑，不重播。
 * - 延迟卸载：收起时内容保留到过渡结束再卸载（重 DOM 不常驻）；
 *   延迟内重新打开取消卸载，内容状态不丢。
 * - 首次挂载即 open 不播进场（默认展开的树/轮次不该每次进页面都
 *   展开一遍）；之后 false→true 才动画。打开时先以 0fr 挂载、
 *   下一帧切 1fr，保证过渡有起点。
 * - reduced-motion：高度瞬时到达，只留 DURATION.reduced 淡入淡出，
 *   延迟卸载同步缩短。
 * - 收起中内容 inert + aria-hidden + 不可点，避免键盘/读屏进入
 *   正在消失的区域。
 */
export function Expandable({
  open,
  className,
  innerClassName,
  children,
  ...props
}: {
  open: boolean
  className?: string
  innerClassName?: string
  children: React.ReactNode
} & Omit<React.HTMLAttributes<HTMLDivElement>, "children">) {
  const reduce = usePrefersReducedMotion()
  const [mounted, setMounted] = React.useState(open)
  const [entered, setEntered] = React.useState(open)
  const unmountTimerRef = React.useRef<number | null>(null)
  const frameRef = React.useRef<number | null>(null)

  React.useEffect(() => {
    if (open) {
      if (unmountTimerRef.current !== null) {
        window.clearTimeout(unmountTimerRef.current)
        unmountTimerRef.current = null
      }
      setMounted(true)
      frameRef.current = window.requestAnimationFrame(() => {
        frameRef.current = window.requestAnimationFrame(() => {
          frameRef.current = null
          setEntered(true)
        })
      })
      return () => {
        if (frameRef.current !== null) {
          window.cancelAnimationFrame(frameRef.current)
          frameRef.current = null
        }
      }
    }
    setEntered(false)
    const delay =
      (reduce ? DURATION.reduced : DURATION.base) * 1000
    unmountTimerRef.current = window.setTimeout(() => {
      unmountTimerRef.current = null
      setMounted(false)
    }, delay)
    return () => {
      if (unmountTimerRef.current !== null) {
        window.clearTimeout(unmountTimerRef.current)
        unmountTimerRef.current = null
      }
    }
  }, [open, reduce])

  if (!mounted) {
    return null
  }

  return (
    <div
      data-slot="expandable"
      data-state={entered ? "open" : "closed"}
      className={cn("cute-expandable", className)}
      style={{
        display: "grid",
        gridTemplateRows: entered ? "1fr" : "0fr",
        opacity: entered ? 1 : 0,
        transition: reduce
          ? `opacity var(--duration-reduced) ease`
          : entered
            ? `grid-template-rows var(--duration-dropdown) var(--ease-spring), opacity var(--duration-dropdown) var(--ease-spring)`
            : `grid-template-rows var(--duration-base) var(--ease-spring), opacity var(--duration-base) var(--ease-spring)`,
      }}
      {...props}
    >
      <div
        className={cn("min-h-0 overflow-hidden", innerClassName)}
        aria-hidden={!entered || undefined}
        inert={!entered ? true : undefined}
      >
        {children}
      </div>
    </div>
  )
}
