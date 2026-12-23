"use client"

import * as React from "react"
import { Collapsible as CollapsiblePrimitive } from "radix-ui"

import { DURATION, prefersReducedMotion } from "@/lib/motion"
import { cn } from "@/lib/utils"

function Collapsible({
  ...props
}: React.ComponentProps<typeof CollapsiblePrimitive.Root>) {
  return <CollapsiblePrimitive.Root data-slot="collapsible" {...props} />
}

function CollapsibleTrigger({
  ...props
}: React.ComponentProps<typeof CollapsiblePrimitive.CollapsibleTrigger>) {
  return (
    <CollapsiblePrimitive.CollapsibleTrigger
      data-slot="collapsible-trigger"
      {...props}
    />
  )
}

/**
 * 统一展开/折叠高度动画（2026-12-23 ④批，去作用域洞 + 可打断）：
 *
 * - 作用域：动画规则挂在原语自带的 `.cute-collapsible-content` 类上
 *   （motion-utilities.css），所有使用处（Plan / Reasoning / Thinking /
 *   Tool 详情 / 过程区）同一套，不再只有 `.agent-step-timeline` 后代
 *   才有动画、其余瞬切。
 * - 首次展开/收起走 CSS keyframes（Radix Presence 靠 animation-name
 *   延迟卸载，收起动画才播得完）；中途反向（动画未播完就再点）时
 *   keyframes 会从 0/满高重播造成跳变，这里用 WAAPI 从当前实测高度
 *   接管：`element.animate` 在级联上压过 CSS animation，取消旧动画
 *   后从当前高度过渡到目标高度，任意时刻可打断。
 * - 时长只取 motion.ts DURATION（开 dropdown / 关 base，与 CSS 侧
 *   --duration-* 镜像同值）；reduced-motion 时 WAAPI 不启动、CSS
 *   animation 被 motion-utilities 的 reduced 规则关掉，只剩瞬时
 *   状态变化。
 * - 展开完成后取消 WAAPI 并清掉内联高度，回到 height:auto，流式
 *   内容继续长高不被锁死在 --radix-collapsible-content-height。
 */
function CollapsibleContent({
  className,
  ref: propRef,
  ...props
}: React.ComponentProps<typeof CollapsiblePrimitive.CollapsibleContent>) {
  const nodeRef = React.useRef<HTMLDivElement | null>(null)

  const setRef = React.useCallback(
    (node: HTMLDivElement | null) => {
      nodeRef.current = node
      if (typeof propRef === "function") {
        propRef(node)
      } else if (propRef && typeof propRef === "object") {
        ;(propRef as React.RefObject<HTMLDivElement | null>).current = node
      }
    },
    [propRef]
  )

  React.useEffect(() => {
    const el = nodeRef.current
    if (!el || typeof MutationObserver === "undefined") return

    let prevState = el.dataset.state
    let animation: Animation | null = null

    const runInterruptible = (state: string) => {
      if (prefersReducedMotion() || typeof el.animate !== "function") return
      const fromHeight = el.getBoundingClientRect().height
      const fromOpacity = Number.parseFloat(getComputedStyle(el).opacity)
      animation?.cancel()
      const opening = state === "open"
      const targetHeight = opening ? el.scrollHeight : 0
      animation = el.animate(
        [
          {
            height: `${fromHeight}px`,
            opacity: Number.isNaN(fromOpacity) ? (opening ? 0 : 1) : fromOpacity,
          },
          { height: `${targetHeight}px`, opacity: opening ? 1 : 0 },
        ],
        {
          duration:
            (opening ? DURATION.dropdown : DURATION.base) * 1000,
          easing: "cubic-bezier(0.32, 0.72, 0, 1)",
          fill: opening ? "none" : "forwards",
        }
      )
      animation.onfinish = () => {
        if (opening) {
          animation?.cancel()
          animation = null
        }
      }
    }

    const observer = new MutationObserver(() => {
      const state = el.dataset.state
      if (!state || state === prevState) return
      prevState = state
      runInterruptible(state)
    })
    observer.observe(el, {
      attributes: true,
      attributeFilter: ["data-state"],
    })
    return () => {
      observer.disconnect()
      animation?.cancel()
    }
  }, [])

  return (
    <CollapsiblePrimitive.CollapsibleContent
      ref={setRef}
      data-slot="collapsible-content"
      className={cn("cute-collapsible-content", className)}
      {...props}
    />
  )
}

export { Collapsible, CollapsibleTrigger, CollapsibleContent }
