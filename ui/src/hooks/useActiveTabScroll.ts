import { useEffect, type RefObject } from "react";
import { DURATION } from "@/lib/motion";

/**
 * tab 条「激活 tab 滚入视野」的共用逻辑（工作区 tab / Xlsx sheet tab）。
 *
 * 只做「刚好露出 + 8px 余量」，不居中，避免每次点击都大幅跳动。
 * 正常走 smooth 滚动；reduced 时瞬时落位。smooth 落定后再校正一次：
 * 指示器弹簧 / tab 等宽收缩会让落点漂移，scrollend（或超时兜底）
 * 时若激活 tab 仍在视野外，瞬时补到位。用户在滚动中途滚轮/触摸/
 * 按下即取消校正，控制权立刻还给用户，不跟手抢。
 */
export const ACTIVE_TAB_SCROLL_MARGIN_PX = 8;

export function activeTabScrollLeft(input: {
  stripLeft: number;
  stripRight: number;
  tabLeft: number;
  tabRight: number;
  scrollLeft: number;
  margin?: number;
}): number | null {
  const margin = input.margin ?? ACTIVE_TAB_SCROLL_MARGIN_PX;
  if (input.tabLeft < input.stripLeft) {
    return Math.max(
      0,
      input.scrollLeft - (input.stripLeft - input.tabLeft + margin)
    );
  }
  if (input.tabRight > input.stripRight) {
    return input.scrollLeft + (input.tabRight - input.stripRight + margin);
  }
  return null;
}

function computeTarget(strip: HTMLElement, selector: string): number | null {
  const active = strip.querySelector<HTMLElement>(selector);
  if (!active) {
    return null;
  }
  const stripRect = strip.getBoundingClientRect();
  const tabRect = active.getBoundingClientRect();
  return activeTabScrollLeft({
    stripLeft: stripRect.left,
    stripRight: stripRect.right,
    tabLeft: tabRect.left,
    tabRight: tabRect.right,
    scrollLeft: strip.scrollLeft,
  });
}

export function useActiveTabScrollIntoView(
  stripRef: RefObject<HTMLElement | null>,
  activeKey: string | number,
  reduce: boolean,
  selector: string
): void {
  useEffect(() => {
    const strip = stripRef.current;
    if (!strip) {
      return;
    }
    const target = computeTarget(strip, selector);
    if (target === null) {
      return;
    }
    if (reduce || typeof strip.scrollTo !== "function") {
      strip.scrollLeft = target;
      // 瞬时落位后立即校正一次（布局可能同帧变化）。
      const corrected = computeTarget(strip, selector);
      if (corrected !== null) {
        strip.scrollLeft = corrected;
      }
      return;
    }
    strip.scrollTo({ left: target, behavior: "smooth" });
    let settled = false;
    const settle = () => {
      if (settled) {
        return;
      }
      settled = true;
      cleanup();
      const corrected = computeTarget(strip, selector);
      if (corrected !== null) {
        strip.scrollLeft = corrected;
      }
    };
    const cancel = () => {
      settled = true;
      cleanup();
    };
    const timer = window.setTimeout(
      settle,
      Math.round(DURATION.panel * 1000) + 80
    );
    const cleanup = () => {
      window.clearTimeout(timer);
      strip.removeEventListener("scrollend", settle);
      strip.removeEventListener("wheel", cancel);
      strip.removeEventListener("touchstart", cancel);
      strip.removeEventListener("pointerdown", cancel);
    };
    strip.addEventListener("scrollend", settle);
    strip.addEventListener("wheel", cancel, { passive: true });
    strip.addEventListener("touchstart", cancel, { passive: true });
    strip.addEventListener("pointerdown", cancel);
    return cleanup;
  }, [stripRef, activeKey, reduce, selector]);
}
