"use client"

import * as React from "react"
import { AnimatePresence, motion, useReducedMotion } from "motion/react"

import { DURATION, EASE_OUT, staggerDelay } from "@/lib/motion"
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion"
import { cn } from "@/lib/utils"

/**
 * 内容互换容器（动效批5）：骨架 → 内容 / 空态的共享 swap。
 *
 * - stateKey 变化视为换一态：旧态 popLayout 脱离布局流淡出，
 *   新态 fade + translateY(4px) 进场，两态交叉不串行等待；
 *   时长走 feedback 160ms 唯一 token。
 * - 首次挂载不播（initial=false）：页面级进场已由
 *   tab-content-enter 承担，这里只管态与态之间的互换。
 * - reduced-motion：去掉位移，只留 reduced 120ms 纯 opacity。
 * - 同态内容更新（搜索过滤、流式文本）不要改 stateKey，
 *   否则每次更新都会重播互换动画。
 */
export function ContentSwap({
  stateKey,
  className,
  children,
}: {
  stateKey: string
  className?: string
  children: React.ReactNode
}) {
  const reduce = !!useReducedMotion()
  const transition = {
    duration: reduce ? DURATION.reduced : DURATION.feedback,
    ease: EASE_OUT,
  }
  return (
    <div data-slot="content-swap" className={cn("relative", className)}>
      <AnimatePresence initial={false} mode="popLayout">
        <motion.div
          key={stateKey}
          data-swap-state={stateKey}
          initial={{ opacity: 0, y: reduce ? 0 : 4 }}
          animate={{ opacity: 1, y: 0 }}
          exit={{ opacity: 0, y: reduce ? 0 : -4 }}
          transition={transition}
        >
          {children}
        </motion.div>
      </AnimatePresence>
    </div>
  )
}

/**
 * 管理列表增删动效（动效批5）：AnimatePresence mode="popLayout"
 * 的子项统一 props——layout FLIP 补位 + fade/translateY(4px)
 * 进出，feedback 160ms；reduced 去位移与 layout，只 opacity 120ms。
 * 用法：const listItem = useListItemMotion(); 子项 {...listItem()}，
 * 需要交错进场时传 index，延迟经 staggerDelay 封顶 0.24s。
 * 容器侧固定 <AnimatePresence initial={false} mode="popLayout">：
 * 首帧不播（页面进场已承担），只播增删。
 * reduced 走响应式 hook（动效批6）：系统设置中途切换即时生效，
 * 不再渲染期一次性读 matchMedia。
 */
export function useListItemMotion() {
  const reduce = usePrefersReducedMotion()
  return (index?: number) => ({
    layout: reduce ? (false as const) : ("position" as const),
    initial: { opacity: 0, y: reduce ? 0 : 4 },
    animate: { opacity: 1, y: 0 },
    exit: { opacity: 0, y: reduce ? 0 : -4 },
    transition: {
      duration: reduce ? DURATION.reduced : DURATION.feedback,
      delay: reduce || index === undefined ? 0 : staggerDelay(index),
      ease: EASE_OUT,
    },
  })
}
