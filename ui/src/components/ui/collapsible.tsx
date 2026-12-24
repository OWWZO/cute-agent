"use client"

import * as React from "react"
import { Collapsible as CollapsiblePrimitive } from "radix-ui"

import {
  DURATION,
  EASE_SPRING_CSS,
  prefersReducedMotion,
  proportionalExpandDurationMs,
} from "@/lib/motion"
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
 * 统一展开/折叠高度动画（2026-12-23 ④批，去作用域洞 + 可打断；
 * 2026-12-24 动效批3 速度连续 + 流式目标校正）：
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
 * - 速度连续：反向时长按剩余距离占全程的比例缩放
 *   （proportionalExpandDurationMs），走一半反向只花一半时长，
 *   不再每次跑满一档造成先快后慢的跳变感。曲线共用 motion.ts
 *   EASE_SPRING_CSS（CSS --ease-spring 的 JS 镜像）。
 * - 流式目标校正：展开动画进行中内容还在长高（流式思考/工具输出）
 *   时，ResizeObserver 盯子元素尺寸，scrollHeight 变了就从当前
 *   高度重定向到新目标，比例时长续跑；CSS keyframes 阶段同样
 *   接管，避免播完 keyframes 后从旧 --radix 高度瞬跳到新高度。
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
    // reduced-motion 真停（动效批次 A，问题 1）：不只是动画时长压到
    // 瞬时——测量/重排副作用一并停，不装 Mutation/Resize 观察器、
    // 不读 scrollHeight。展开收起走 CSS reduced 规则瞬时到达。
    // 双套高度动画单路径化属批次 B，本批不动动画路径本身。
    if (prefersReducedMotion()) return

    let prevState = el.dataset.state
    let animation: Animation | null = null
    // 挂载即 open（默认展开）时 CSS keyframes 正在播，流式校正窗口从挂载算。
    let targetHeight = prevState === "open" ? el.scrollHeight : 0
    let openStartedAt = prevState === "open" ? performance.now() : 0

    const fullHeight = (fromHeight: number) => {
      const radixHeight = Number.parseFloat(
        getComputedStyle(el).getPropertyValue(
          "--radix-collapsible-content-height"
        )
      )
      return Math.max(
        el.scrollHeight,
        fromHeight,
        Number.isNaN(radixHeight) ? 0 : radixHeight
      )
    }

    const runInterruptible = (state: string) => {
      if (prefersReducedMotion() || typeof el.animate !== "function") return
      const fromHeight = el.getBoundingClientRect().height
      const fromOpacity = Number.parseFloat(getComputedStyle(el).opacity)
      animation?.cancel()
      animation = null
      const opening = state === "open"
      targetHeight = opening ? el.scrollHeight : 0
      const baseMs =
        (opening ? DURATION.dropdown : DURATION.base) * 1000
      const duration = proportionalExpandDurationMs({
        baseMs,
        fromHeight,
        targetHeight,
        fullHeight: fullHeight(fromHeight),
      })
      if (duration <= 0) {
        return
      }
      animation = el.animate(
        [
          {
            height: `${fromHeight}px`,
            opacity: Number.isNaN(fromOpacity) ? (opening ? 0 : 1) : fromOpacity,
          },
          { height: `${targetHeight}px`, opacity: opening ? 1 : 0 },
        ],
        {
          duration,
          easing: EASE_SPRING_CSS,
          fill: opening ? "none" : "forwards",
        }
      )
      const current = animation
      animation.onfinish = () => {
        if (animation !== current) return
        if (opening) {
          current.cancel()
          animation = null
        }
      }
    }

    const observer = new MutationObserver(() => {
      const state = el.dataset.state
      if (!state || state === prevState) return
      prevState = state
      if (state === "open") {
        openStartedAt = performance.now()
      }
      runInterruptible(state)
    })
    observer.observe(el, {
      attributes: true,
      attributeFilter: ["data-state"],
    })

    // 流式目标校正：展开中子内容长高时重定向到新 scrollHeight。
    // 只在展开窗口内（WAAPI 在跑，或 CSS keyframes 还没播完）接管，
    // 展开落定后的日常长高走 height:auto，不逐帧追赶。
    let resizeObserver: ResizeObserver | null = null
    if (typeof ResizeObserver !== "undefined") {
      let firstCallback = true
      resizeObserver = new ResizeObserver(() => {
        if (firstCallback) {
          firstCallback = false
          return
        }
        if (el.dataset.state !== "open") return
        const inCssWindow =
          performance.now() - openStartedAt < DURATION.dropdown * 1000
        if (!animation && !inCssWindow) return
        if (Math.abs(el.scrollHeight - targetHeight) <= 1) return
        runInterruptible("open")
      })
      const observeChildren = () => {
        for (const child of Array.from(el.children)) {
          resizeObserver?.observe(child)
        }
      }
      observeChildren()
      const childObserver = new MutationObserver(observeChildren)
      childObserver.observe(el, { childList: true })
      const disconnectResize = () => {
        childObserver.disconnect()
        resizeObserver?.disconnect()
      }
      return () => {
        observer.disconnect()
        disconnectResize()
        animation?.cancel()
      }
    }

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
