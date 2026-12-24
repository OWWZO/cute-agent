import { useEffect, useState } from "react";

import { DURATION, prefersReducedMotion } from "@/lib/motion";

/**
 * 条件渲染的退出交代：present 变 false 后先保留挂载 exitMs 播退出
 * 过渡（leaving=true，调用方据此加淡出/收缩类并禁交互），到时才
 * 真卸载。present 中途回来则取消卸载、直接回到在场态，退出动画
 * 可打断。reduced-motion 时退出时长收敛到 reduced 档。
 */
export function useDelayedUnmount(
  present: boolean,
  exitMs: number = DURATION.dropdown * 1000
): { mounted: boolean; leaving: boolean } {
  const [linger, setLinger] = useState(present);

  useEffect(() => {
    if (present) {
      setLinger(true);
      return;
    }
    if (!linger) {
      return;
    }
    const wait = prefersReducedMotion()
      ? DURATION.reduced * 1000
      : exitMs;
    const timer = window.setTimeout(() => setLinger(false), wait);
    return () => window.clearTimeout(timer);
  }, [present, linger, exitMs]);

  return { mounted: present || linger, leaving: !present && linger };
}
