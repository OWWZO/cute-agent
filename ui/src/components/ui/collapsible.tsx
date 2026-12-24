"use client"

import * as React from "react"
import { Collapsible as CollapsiblePrimitive } from "radix-ui"

import {
  createFrameCoalescer,
  DURATION,
  EASE_SPRING_CSS,
  prefersReducedMotion,
  proportionalExpandDurationMs,
} from "@/lib/motion"
import { cn } from "@/lib/utils"

/**
 * 展开单路径的共享状态（动效批次 B，问题 5 + 问题 1 后半）：
 * Root 自管 open 与 closing，Content 只播一条 WAAPI 高度动画。
 * Radix Presence 靠 CSS animation-name 延迟卸载的旧路已停用——
 * 收起时 Root 在渲染期同步置 closing，Content 以 forceMount 留在
 * DOM 里播 WAAPI，onfinish 手动 finishClose 解除 forceMount 卸载。
 */
type CollapsibleMotionContextValue = {
  open: boolean
  closing: boolean
  finishClose: () => void
}

const CollapsibleMotionContext =
  React.createContext<CollapsibleMotionContextValue | null>(null)

function Collapsible({
  open: openProp,
  defaultOpen,
  onOpenChange,
  ...props
}: React.ComponentProps<typeof CollapsiblePrimitive.Root>) {
  const [uncontrolledOpen, setUncontrolledOpen] = React.useState(
    defaultOpen ?? false
  )
  const open = openProp ?? uncontrolledOpen

  // 渲染期同步 closing：收起的同一 commit 里 Content 必须已经
  // forceMount，否则 Radix Presence 无 CSS 动画可等、立即卸载，
  // WAAPI 收起动画无处可播。reduced 时不延迟卸载，瞬时到达。
  const [prevOpen, setPrevOpen] = React.useState(open)
  const [closing, setClosing] = React.useState(false)
  if (open !== prevOpen) {
    setPrevOpen(open)
    setClosing(!open && !prefersReducedMotion())
  }

  const finishClose = React.useCallback(() => setClosing(false), [])

  // 兜底：Content 被消费方条件卸载、动画被外部取消等情况下
  // finishClose 可能永远不来，超时强制解除延迟卸载，不常驻重 DOM。
  React.useEffect(() => {
    if (!closing) return
    const timer = window.setTimeout(
      finishClose,
      DURATION.base * 1000 + 200
    )
    return () => window.clearTimeout(timer)
  }, [closing, finishClose])

  const handleOpenChange = React.useCallback(
    (next: boolean) => {
      if (openProp === undefined) {
        setUncontrolledOpen(next)
      }
      onOpenChange?.(next)
    },
    [openProp, onOpenChange]
  )

  const contextValue = React.useMemo(
    () => ({ open, closing, finishClose }),
    [open, closing, finishClose]
  )

  return (
    <CollapsibleMotionContext.Provider value={contextValue}>
      <CollapsiblePrimitive.Root
        data-slot="collapsible"
        open={open}
        onOpenChange={handleOpenChange}
        {...props}
      />
    </CollapsibleMotionContext.Provider>
  )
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
 * 统一展开/折叠高度动画——WAAPI 单路径（动效批次 B）：
 *
 * - 只留一条主路径：删除 CSS 高度 keyframes（cuteCollapsibleOpen/
 *   Close），不再 CSS + WAAPI 双套并存抢 height。任意时刻
 *   el.getAnimations() 至多一条；每次切换先 cancel 清干净再启动。
 * - 延迟卸载手动控制：Root closing 期间 forceMount，收起 WAAPI
 *   onfinish 后 finishClose 卸载（见上方 Root）；消费方自带
 *   forceMount（如 ThinkingBlock）时收起落定靠 CSS 静态
 *   [data-state="closed"]{height:0;opacity:0} 保持收起态，
 *   不再靠 keyframes forwards。
 * - 速度连续：时长按剩余距离比例（proportionalExpandDurationMs），
 *   中途反向从当前实测高度续播。曲线/时长角色与 Expandable 对齐：
 *   开 DURATION.dropdown、关 DURATION.base、EASE_SPRING_CSS。
 * - 首次挂载即 open 不播进场（默认展开/流式自动展开的初始态）；
 *   之后每次 open 翻转才动画，layout effect 在绘制前启动无闪帧。
 *   子内容异步挂载（ThinkingBlock 展开后下一帧渲染正文）时等
 *   首个非零高度再起动画，不瞬时全高闪现。
 * - 流式长高：展开落定后 height:auto 直接跟随，不测高不动画；
 *   仅展开动画进行中装 ResizeObserver，帧合并（createFrameCoalescer）
 *   后用 effect.setKeyframes 改目标高度、保留进度平滑跟随，
 *   不反复重开固定时长动画。折叠态内容已卸载（或 forceMount
 *   静态收起），不装观察器、不测高；展开时按 scrollHeight
 *   一次播完。离屏（整块在视口外）切换直接落终态，不动画。
 * - reduced-motion 真停（批次 A 口径保留）：不启动 WAAPI、
 *   不装观察器、不读 scrollHeight，状态瞬时到达。
 * - 展开锚定（标题钉住/贴底解除）由消费方 pinScroll 负责，
 *   本原语不改锚定逻辑。
 */
function CollapsibleContent({
  className,
  forceMount,
  ref: propRef,
  ...props
}: React.ComponentProps<typeof CollapsiblePrimitive.CollapsibleContent>) {
  const motion = React.useContext(CollapsibleMotionContext)
  const open = motion?.open ?? false
  const closing = motion?.closing ?? false
  const finishClose = motion?.finishClose

  const nodeRef = React.useRef<HTMLDivElement | null>(null)
  const animationRef = React.useRef<Animation | null>(null)
  const targetHeightRef = React.useRef(0)
  const fromHeightRef = React.useRef(0)
  const fromOpacityRef = React.useRef(0)
  const stopResizeRef = React.useRef<(() => void) | null>(null)
  const prevOpenRef = React.useRef<boolean | null>(null)
  const openRef = React.useRef(open)
  openRef.current = open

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

  const stopResizeTracking = React.useCallback(() => {
    stopResizeRef.current?.()
    stopResizeRef.current = null
  }, [])

  // 卸载清理：动画与观察器不留尾巴。
  React.useEffect(
    () => () => {
      stopResizeTracking()
      animationRef.current?.cancel()
      animationRef.current = null
    },
    [stopResizeTracking]
  )

  React.useLayoutEffect(() => {
    const prevOpen = prevOpenRef.current
    prevOpenRef.current = open
    // 首次挂载（含挂载即 open）不播；无翻转不播。
    if (prevOpen === null || prevOpen === open) return

    const el = nodeRef.current
    const opening = open
    stopResizeTracking()

    if (!el) {
      if (!opening) finishClose?.()
      return
    }

    // reduced 真停：不测高、不装观察器；顺手清掉可能在跑的动画
    // （reduced 中途打开时），状态由 data-state 静态规则瞬时到达。
    if (prefersReducedMotion()) {
      animationRef.current?.cancel()
      animationRef.current = null
      if (!opening) finishClose?.()
      return
    }

    // 打断续播：先量当前实测高度/透明度，再 cancel 清干净
    // （含消费方挂在同元素上的动画），保证至多一条高度动画。
    const running = animationRef.current
    const rect = el.getBoundingClientRect()
    const fromHeight = running
      ? rect.height
      : opening
        ? 0
        : el.scrollHeight
    const computedOpacity = Number.parseFloat(
      getComputedStyle(el).opacity
    )
    const fromOpacity = running
      ? Number.isNaN(computedOpacity)
        ? opening
          ? 0
          : 1
        : computedOpacity
      : opening
        ? 0
        : 1
    el.getAnimations?.().forEach((animation) => animation.cancel())
    animationRef.current = null

    const settleImmediately = () => {
      if (!opening) finishClose?.()
    }

    // 离屏不动画：整块在视口外时直接落终态（滚入时即终态呈现），
    // 批量展开屏外行不付逐帧布局成本。
    const viewportHeight =
      typeof window !== "undefined" ? window.innerHeight : 0
    if (
      viewportHeight > 0 &&
      (rect.bottom < 0 || rect.top > viewportHeight)
    ) {
      settleImmediately()
      return
    }

    const startAnimation = (targetHeight: number) => {
      targetHeightRef.current = targetHeight
      fromHeightRef.current = fromHeight
      fromOpacityRef.current = fromOpacity
      const duration = proportionalExpandDurationMs({
        baseMs: (opening ? DURATION.dropdown : DURATION.base) * 1000,
        fromHeight,
        targetHeight,
        fullHeight: Math.max(el.scrollHeight, fromHeight, targetHeight),
      })
      if (duration <= 0 || typeof el.animate !== "function") {
        settleImmediately()
        return
      }

      const animation = el.animate(
        [
          { height: `${fromHeight}px`, opacity: fromOpacity },
          { height: `${targetHeight}px`, opacity: opening ? 1 : 0 },
        ],
        { duration, easing: EASE_SPRING_CSS, fill: "none" }
      )
      animationRef.current = animation
      animation.onfinish = () => {
        if (animationRef.current !== animation) return
        animationRef.current = null
        stopResizeTracking()
        // 取消已播完的动画：展开回 height:auto 跟随流式长高；
        // 收起靠静态 closed 规则保持 0 高，随后解除延迟卸载。
        animation.cancel()
        if (!opening) finishClose?.()
      }

      if (!opening || typeof ResizeObserver === "undefined") return

      // 流式跟随：仅展开动画进行中观察子元素尺寸，帧合并后改
      // 目标高度。setKeyframes 保留当前进度/时长，不重开动画；
      // 不支持时按剩余距离比例时长续播（速度连续）。
      const retarget = () => {
        const current = animationRef.current
        if (!current || !openRef.current) return
        const node = nodeRef.current
        if (!node) return
        const nodeRect = node.getBoundingClientRect()
        const vh = typeof window !== "undefined" ? window.innerHeight : 0
        if (vh > 0 && (nodeRect.bottom < 0 || nodeRect.top > vh)) {
          // 展开中滚出视口：直接落终态，不再逐帧测高动画。
          animationRef.current = null
          stopResizeTracking()
          current.cancel()
          return
        }
        const nextTarget = node.scrollHeight
        if (Math.abs(nextTarget - targetHeightRef.current) <= 1) return
        targetHeightRef.current = nextTarget
        const effect = current.effect as KeyframeEffect | null
        if (effect && typeof effect.setKeyframes === "function") {
          effect.setKeyframes([
            {
              height: `${fromHeightRef.current}px`,
              opacity: fromOpacityRef.current,
            },
            { height: `${nextTarget}px`, opacity: 1 },
          ])
          return
        }
        const currentHeight = nodeRect.height
        const nextDuration = proportionalExpandDurationMs({
          baseMs: DURATION.dropdown * 1000,
          fromHeight: currentHeight,
          targetHeight: nextTarget,
          fullHeight: Math.max(nextTarget, currentHeight),
        })
        current.cancel()
        if (nextDuration <= 0 || typeof node.animate !== "function") {
          animationRef.current = null
          stopResizeTracking()
          return
        }
        fromHeightRef.current = currentHeight
        const next = node.animate(
          [
            { height: `${currentHeight}px`, opacity: 1 },
            { height: `${nextTarget}px`, opacity: 1 },
          ],
          { duration: nextDuration, easing: EASE_SPRING_CSS, fill: "none" }
        )
        animationRef.current = next
        next.onfinish = () => {
          if (animationRef.current !== next) return
          animationRef.current = null
          stopResizeTracking()
          next.cancel()
        }
      }

      const coalescer = createFrameCoalescer<void>(() => retarget())
      const resizeObserver = new ResizeObserver(() =>
        coalescer.schedule(undefined)
      )
      const observeChildren = () => {
        for (const child of Array.from(el.children)) {
          resizeObserver.observe(child)
        }
      }
      observeChildren()
      const childObserver =
        typeof MutationObserver !== "undefined"
          ? new MutationObserver(() => {
              observeChildren()
              coalescer.schedule(undefined)
            })
          : null
      childObserver?.observe(el, { childList: true })
      stopResizeRef.current = () => {
        coalescer.cancel()
        childObserver?.disconnect()
        resizeObserver.disconnect()
      }
    }

    const initialTarget = opening ? el.scrollHeight : 0
    if (
      opening &&
      initialTarget <= 0 &&
      typeof ResizeObserver !== "undefined"
    ) {
      // 子内容异步挂载（如 ThinkingBlock 展开后下一帧才渲染正文）：
      // 先等首个非零高度再起动画，否则目标 0 高直接落定、正文
      // 挂载时瞬时全高闪现。超时未到则放弃动画、终态呈现。
      let done = false
      const resizeObserver = new ResizeObserver(() => tryStart())
      const childObserver =
        typeof MutationObserver !== "undefined"
          ? new MutationObserver(() => tryStart())
          : null
      const timer = window.setTimeout(() => {
        done = true
        cleanup()
        stopResizeRef.current = null
      }, DURATION.dropdown * 1000 + 200)
      const cleanup = () => {
        window.clearTimeout(timer)
        childObserver?.disconnect()
        resizeObserver.disconnect()
      }
      const tryStart = () => {
        if (done || !openRef.current) return
        const height = el.scrollHeight
        if (height <= 0) return
        done = true
        cleanup()
        stopResizeRef.current = null
        startAnimation(height)
      }
      resizeObserver.observe(el)
      childObserver?.observe(el, { childList: true })
      stopResizeRef.current = () => {
        done = true
        cleanup()
      }
      return
    }
    startAnimation(initialTarget)
  }, [open, finishClose, stopResizeTracking])

  return (
    <CollapsiblePrimitive.CollapsibleContent
      ref={setRef}
      data-slot="collapsible-content"
      className={cn("cute-collapsible-content", className)}
      forceMount={forceMount || closing ? true : undefined}
      {...props}
    />
  )
}

export { Collapsible, CollapsibleTrigger, CollapsibleContent }
