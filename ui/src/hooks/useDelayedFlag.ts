import { useEffect, useRef, useState } from "react";

/**
 * 加载指示的防闪节拍（DESIGN §22.4/017）：active 持续 delayMs 后才
 * 显示，一经显示至少停留 minVisibleMs。快请求（<300ms）全程不闪
 * spinner/骨架；慢请求出现后不因刚露头就结束而闪一下消失。
 * 全站共用这一份，按钮/骨架/进度条不要各写计时器。
 * 注意：这只管指示的显隐，禁用重复点击/aria-busy 应由调用方按
 * active 立即生效，不要等本 hook 返回 true。
 */
export function useDelayedFlag(
  active: boolean,
  delayMs = 300,
  minVisibleMs = 500
): boolean {
  const [visible, setVisible] = useState(false);
  const shownAtRef = useRef<number | null>(null);

  useEffect(() => {
    if (active) {
      if (visible) return;
      const timer = window.setTimeout(() => {
        shownAtRef.current = Date.now();
        setVisible(true);
      }, delayMs);
      return () => window.clearTimeout(timer);
    }
    if (!visible) return;
    const shownAt = shownAtRef.current ?? Date.now();
    const remaining = minVisibleMs - (Date.now() - shownAt);
    if (remaining <= 0) {
      shownAtRef.current = null;
      setVisible(false);
      return;
    }
    const timer = window.setTimeout(() => {
      shownAtRef.current = null;
      setVisible(false);
    }, remaining);
    return () => window.clearTimeout(timer);
  }, [active, visible, delayMs, minVisibleMs]);

  return visible;
}
