"use client";

import { useEffect, useMemo, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { DURATION, EASE_OUT } from "@/lib/motion";
import { cn } from "@/lib/utils";

export type KeyboardTypewriterProps = {
  text?: string;
  texts?: string[];
  /** 兼容旧调用方的节拍参数；新版按整句驻留时长轮换，不再逐字回删。 */
  speed?: number;
  eraseSpeed?: number;
  holdMs?: number;
  pauseMs?: number;
  loop?: boolean;
  className?: string;
  /** 旧版闪烁光标参数：新版整句交叉淡入不再画光标，保留类型仅为兼容调用方。 */
  caretClassName?: string;
  caretWidthClassName?: string;
  caretHeightClassName?: string;
  typingCaretAnimationClassName?: string;
  doneCaretAnimationClassName?: string;
};

/**
 * 欢迎页主标题：按 Apple 风格做「整词交叉淡入 + 微上移」，不再逐字回删重打。
 * 逐字打字在 10 秒驻留后突然倒退删除，用户正读标题时文字会塌陷闪动；
 * 这里每次整句平滑替换，reduced-motion 下静态展示首句。
 */
export function KeyboardTypewriter({
  holdMs = 8000,
  loop = true,
  text,
  texts,
  className,
}: KeyboardTypewriterProps) {
  const reduce = usePrefersReducedMotion();
  const items = useMemo(
    () => (texts && texts.length > 0 ? texts.filter(Boolean) : text ? [text] : []),
    [texts, text]
  );

  const [index, setIndex] = useState(0);

  useEffect(() => {
    setIndex(0);
    if (reduce || items.length <= 1) return;
    const interval = Math.max(2000, holdMs);
    const timer = window.setInterval(() => {
      setIndex((prev) => {
        const next = prev + 1;
        if (next >= items.length) return loop ? 0 : prev;
        return next;
      });
    }, interval);
    return () => window.clearInterval(timer);
  }, [reduce, items, holdMs, loop]);

  if (!items.length) return null;
  if (reduce) {
    return <span className={cn("inline-block", className)}>{items[0]}</span>;
  }

  return (
    <span
      className={cn("relative inline-grid max-w-full justify-items-center align-baseline", className)}
    >
      <span className="sr-only">{items[0]}</span>
      {items.map((item) => (
        <span
          key={item}
          className="invisible col-start-1 row-start-1 text-center whitespace-normal md:whitespace-nowrap"
          aria-hidden="true"
        >
          {item}
        </span>
      ))}
      <AnimatePresence mode="wait" initial={false}>
        <motion.span
          key={`${index}-${items[index]}`}
          className="col-start-1 row-start-1 text-center whitespace-normal md:whitespace-nowrap"
          aria-hidden="true"
          initial={{ opacity: 0, y: 6 }}
          animate={{ opacity: 1, y: 0 }}
          exit={{ opacity: 0, y: -6 }}
          transition={{ duration: DURATION.base, ease: EASE_OUT }}
        >
          {items[index]}
        </motion.span>
      </AnimatePresence>
    </span>
  );
}
