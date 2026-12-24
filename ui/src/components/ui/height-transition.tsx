"use client"

import * as React from "react"

import {
  DURATION,
  EASE_SPRING_CSS,
  prefersReducedMotion,
  proportionalExpandDurationMs,
} from "@/lib/motion"
import { cn } from "@/lib/utils"

/**
 * dock 高度容器（动效批3）：内容进出/互换时高度过渡 + 交叉淡入，
 * 底边锚定——dock 贴在聊天区底部，高度变化只往上长/往下收，
 * 输入框底边与工具条位置不跳。
 *
 * - contentKey 变化视为换内容：旧内容留一帧快照绝对定位贴底淡出
 *   （inert + 不可点），新内容淡入，容器高度从旧高 WAAPI 过渡到
 *   新高，时长按距离比例（速度连续）。keepExiting 可拒绝保留
 *   某类旧内容——HITL 审批时 composer 必须立刻卸载不许发消息，
 *   那条路径只做高度过渡 + 新内容淡入，不留 composer 快照。
 * - animateHeightChanges：同 key 内容高度变化也过渡（附件区
 *   chip 增减换行），ResizeObserver 测高后从上一高度续跑。
 *   默认关：条内 Expandable 已逐帧动画高度，容器再追赶会打架。
 * - 首次挂载不播动画；reduced-motion 高度瞬时、只留短淡入，
 *   旧快照直接卸载。
 * - overflow 只在动画期间 hidden，落定后放开，composer 的
 *   向上弹出菜单不被裁。
 */
export function HeightTransition({
  contentKey,
  keepExiting = true,
  animateHeightChanges = false,
  className,
  children,
}: {
  contentKey: string
  keepExiting?: boolean | ((previousKey: string) => boolean)
  animateHeightChanges?: boolean
  className?: string
  children: React.ReactNode
}) {
  const wrapperRef = React.useRef<HTMLDivElement | null>(null)
  const innerRef = React.useRef<HTMLDivElement | null>(null)
  const exitingRef = React.useRef<HTMLDivElement | null>(null)
  const lastHeightRef = React.useRef<number | null>(null)
  const animationRef = React.useRef<Animation | null>(null)
  const prevKeyRef = React.useRef(contentKey)
  const prevNodeRef = React.useRef<React.ReactNode>(children)
  const [exiting, setExiting] = React.useState<{
    key: string
    node: React.ReactNode
  } | null>(null)
  const [animating, setAnimating] = React.useState(false)

  const animateHeight = React.useCallback(
    (fromHeight: number, toHeight: number) => {
      const wrapper = wrapperRef.current
      if (
        !wrapper ||
        prefersReducedMotion() ||
        typeof wrapper.animate !== "function" ||
        Math.abs(toHeight - fromHeight) <= 0.5
      ) {
        return
      }
      animationRef.current?.cancel()
      const duration = proportionalExpandDurationMs({
        baseMs:
          (toHeight > fromHeight ? DURATION.dropdown : DURATION.base) *
          1000,
        fromHeight,
        targetHeight: toHeight,
        fullHeight: Math.max(fromHeight, toHeight),
      })
      if (duration <= 0) {
        return
      }
      setAnimating(true)
      const animation = wrapper.animate(
        [{ height: `${fromHeight}px` }, { height: `${toHeight}px` }],
        { duration, easing: EASE_SPRING_CSS }
      )
      animationRef.current = animation
      animation.onfinish = () => {
        if (animationRef.current !== animation) return
        animationRef.current = null
        setAnimating(false)
      }
      animation.oncancel = () => {
        if (animationRef.current === animation) {
          animationRef.current = null
          setAnimating(false)
        }
      }
    },
    []
  )

  // contentKey 变化：留旧快照交叉淡出 + 高度过渡 + 新内容淡入。
  // 必须排在下面「刷新 prevNode」effect 之前，读到的才是旧内容。
  React.useLayoutEffect(() => {
    if (prevKeyRef.current === contentKey) {
      return
    }
    const previousKey = prevKeyRef.current
    const previousNode = prevNodeRef.current
    prevKeyRef.current = contentKey
    const shouldKeep =
      typeof keepExiting === "function"
        ? keepExiting(previousKey)
        : keepExiting
    if (shouldKeep && previousNode && !prefersReducedMotion()) {
      setExiting({ key: previousKey, node: previousNode })
    } else {
      setExiting(null)
    }
    const fromHeight = lastHeightRef.current
    const toHeight = innerRef.current?.getBoundingClientRect().height ?? 0
    if (fromHeight !== null) {
      animateHeight(fromHeight, toHeight)
    }
    const inner = innerRef.current
    if (
      inner &&
      !prefersReducedMotion() &&
      typeof inner.animate === "function"
    ) {
      inner.animate([{ opacity: 0 }, { opacity: 1 }], {
        duration: DURATION.dropdown * 1000,
        easing: EASE_SPRING_CSS,
      })
    }
    // keepExiting 只在换内容瞬间读一次，不进依赖避免重复触发。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [contentKey, animateHeight])

  React.useLayoutEffect(() => {
    prevNodeRef.current = children
  })

  // 旧快照淡出后卸载。
  React.useEffect(() => {
    if (!exiting) {
      return
    }
    const el = exitingRef.current
    const duration = DURATION.base * 1000
    el?.animate?.([{ opacity: 1 }, { opacity: 0 }], {
      duration,
      easing: EASE_SPRING_CSS,
      fill: "forwards",
    })
    const timer = window.setTimeout(() => setExiting(null), duration)
    return () => window.clearTimeout(timer)
  }, [exiting])

  // 测高：记录当前内容高度供下次换内容作起点；
  // animateHeightChanges 时高度变化本身也过渡。
  React.useEffect(() => {
    const inner = innerRef.current
    if (!inner || typeof ResizeObserver === "undefined") {
      return
    }
    const observer = new ResizeObserver(() => {
      const height = inner.getBoundingClientRect().height
      const previous = lastHeightRef.current
      lastHeightRef.current = height
      if (
        animateHeightChanges &&
        previous !== null &&
        Math.abs(height - previous) > 0.5
      ) {
        animateHeight(previous, height)
      }
    })
    observer.observe(inner)
    return () => observer.disconnect()
  }, [animateHeight, animateHeightChanges])

  React.useEffect(
    () => () => {
      animationRef.current?.cancel()
    },
    []
  )

  return (
    <div
      ref={wrapperRef}
      data-slot="height-transition"
      data-content-key={contentKey}
      className={cn("relative flex w-full flex-col justify-end", className)}
      style={animating ? { overflow: "hidden" } : undefined}
    >
      {exiting ? (
        <div
          ref={exitingRef}
          aria-hidden
          inert={true}
          className="pointer-events-none absolute inset-x-0 bottom-0"
        >
          {exiting.node}
        </div>
      ) : null}
      <div ref={innerRef} className="w-full shrink-0">
        {children}
      </div>
    </div>
  )
}
