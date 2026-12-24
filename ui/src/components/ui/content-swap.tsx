"use client"

import * as React from "react"
import { AnimatePresence, motion, useReducedMotion } from "motion/react"

import { DURATION, EASE_OUT } from "@/lib/motion"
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
