import { useEffect, useRef, useState } from "react";

/** 完成绿停一拍的停留时长：够眼睛确认「刚完成」，不常驻抢注意力。 */
export const DONE_HOLD_MS = 900;

/**
 * 状态点完成交代：active（运行/待处理）由 true 变 false 的瞬间
 * 返回 true 并保持 DONE_HOLD_MS，调用方据此把点染绿停一拍再
 * 淡回常态；初次挂载就是完成态不触发（列表首屏不闪绿）。
 */
export function useDoneHold(active: boolean): boolean {
  const wasActiveRef = useRef(active);
  const [holding, setHolding] = useState(false);

  useEffect(() => {
    const wasActive = wasActiveRef.current;
    wasActiveRef.current = active;
    if (active) {
      setHolding(false);
      return;
    }
    if (!wasActive) {
      return;
    }
    setHolding(true);
    const timer = window.setTimeout(() => setHolding(false), DONE_HOLD_MS);
    return () => window.clearTimeout(timer);
  }, [active]);

  return holding && !active;
}
