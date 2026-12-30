"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import { cn } from "@/lib/utils";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";

export type KeyboardTypewriterProps = {
  /** Single sentence (fallback when `texts` not provided). */
  text?: string;
  /**
   * Sentence sequence to type/erase.
   * When provided, component will type the current sentence, hold, then erase it, then move to next.
   */
  texts?: string[];
  /** typing ms per char */
  speed?: number;
  /** erasing ms per char */
  eraseSpeed?: number;
  /** hold time after typing finished (ms) */
  holdMs?: number;
  /** pause time after erasing finished before next typing (ms) */
  pauseMs?: number;
  /** loop the sentence sequence */
  loop?: boolean;
  className?: string;
  /**
   * Caret color class (Tailwind). Should be compatible with the surrounding text theme.
   * Example: "bg-chat-text/60"
   */
  caretClassName?: string;
  caretWidthClassName?: string;
  caretHeightClassName?: string;
  /**
   * CSS animation class while typing (Tailwind animate-pulse exists by default).
   * Example: "animate-pulse"
   */
  typingCaretAnimationClassName?: string;
  /**
   * CSS animation class when done (we will define `animate-blink` in global.css).
   * Example: "animate-blink"
   */
  doneCaretAnimationClassName?: string;
};

/**
 * Keyboard-like typewriter effect, ported from `front2` hero typing/caret style:
 * - invisible full text reserves layout
 * - absolute overlay reveals characters one-by-one
 * - caret: pulse while typing, blink when completed
 */
export function KeyboardTypewriter({
  speed = 80,
  eraseSpeed = 45,
  holdMs = 900,
  pauseMs = 550,
  loop = true,
  text,
  texts,
  className,
  caretClassName = "bg-chat-text/60",
  caretWidthClassName = "w-[3px]",
  caretHeightClassName = "h-[0.9em]",
  typingCaretAnimationClassName = "animate-pulse",
  doneCaretAnimationClassName = "animate-blink",
}: KeyboardTypewriterProps) {
  const reduceMotion = usePrefersReducedMotion();
  const [displayed, setDisplayed] = useState("");
  const [isTypingDone, setIsTypingDone] = useState(false);

  // 统一单句和多句输入，后续状态机只处理非空句子序列。
  const items = useMemo(() => {
    if (texts && texts.length > 0) {
      return texts.filter(Boolean);
    }
    if (text !== undefined) {
      return text ? [text] : [];
    }
    return [];
  }, [texts, text]);

  const reserveText = useMemo(() => {
    if (!items.length) return "";
    return items.reduce((max, s) => (s.length > max.length ? s : max), items[0] || "");
  }, [items]);

  const itemIndexRef = useRef(0);
  const charIndexRef = useRef(0);
  const phaseRef = useRef<"typing" | "holding" | "erasing" | "pause">("typing");
  const timeoutRef = useRef<number | undefined>(undefined);

  useEffect(() => {
    if (!items.length) return;
    // reduce：直接完整首句，不起定时器（4.1）。
    if (reduceMotion) {
      setDisplayed(items[0] || "");
      setIsTypingDone(true);
      return;
    }

    itemIndexRef.current = 0;
    charIndexRef.current = 0;
    phaseRef.current = "typing";
    setDisplayed("");
    setIsTypingDone(false);

    const clearTimer = () => {
      if (timeoutRef.current !== undefined) {
        window.clearTimeout(timeoutRef.current);
        timeoutRef.current = undefined;
      }
    };

    // 隐藏时不排 timer：暂停且保留进度，回来按当前阶段延迟续播（4.1）。
    const scheduleStep = (delay: number) => {
      clearTimer();
      if (document.hidden) return;
      timeoutRef.current = window.setTimeout(step, delay);
    };
    const resumeDelay = () =>
      phaseRef.current === "holding"
        ? holdMs
        : phaseRef.current === "erasing"
          ? eraseSpeed
          : phaseRef.current === "pause"
            ? pauseMs
            : speed;
    const onVisibilityChange = () => {
      if (document.hidden) {
        clearTimer();
      } else if (timeoutRef.current === undefined) {
        scheduleStep(resumeDelay());
      }
    };
    const step = () => {
      const curText = items[itemIndexRef.current] || "";

      // typing -> holding -> erasing -> pause 是完整的一轮；每个阶段只安排一个 timer。
      if (phaseRef.current === "typing") {
        setIsTypingDone(false);
        if (charIndexRef.current < curText.length) {
          charIndexRef.current += 1;
          setDisplayed(curText.slice(0, charIndexRef.current));
          scheduleStep(speed);
          return;
        }

        phaseRef.current = "holding";
        setIsTypingDone(true);
        scheduleStep(holdMs);
        return;
      }

      if (phaseRef.current === "holding") {
        phaseRef.current = "erasing";
        setIsTypingDone(false);
        scheduleStep(eraseSpeed);
        return;
      }

      if (phaseRef.current === "erasing") {
        if (charIndexRef.current > 0) {
          charIndexRef.current -= 1;
          setDisplayed(curText.slice(0, charIndexRef.current));
          scheduleStep(eraseSpeed);
          return;
        }

        phaseRef.current = "pause";
        setIsTypingDone(false);

        const isLast = itemIndexRef.current >= items.length - 1;
        // 非循环模式在最后一句擦除完成后停留，不再创建下一轮 timer。
        if (!loop && isLast) {
          setIsTypingDone(true);
          return;
        }

        itemIndexRef.current = (itemIndexRef.current + 1) % items.length;
        charIndexRef.current = 0;
        setDisplayed("");
        phaseRef.current = "typing";
        scheduleStep(pauseMs);
        return;
      }
    };

    document.addEventListener("visibilitychange", onVisibilityChange);
    scheduleStep(speed);

    return () => {
      document.removeEventListener("visibilitychange", onVisibilityChange);
      clearTimer();
    };
  }, [items, speed, eraseSpeed, holdMs, pauseMs, loop, reduceMotion]);

  // reduce 首帧即完整首句，不等 effect，避免空串闪一下。
  const visibleText = reduceMotion ? items[0] || "" : displayed;

  return (
    <span className={cn("relative inline-block whitespace-nowrap", className)}>
      {/* Screen readers get the full text immediately. */}
      <span className="sr-only">{items[0] || ""}</span>

      {/* Reserve layout to prevent width jumps while typing. */}
      <span
        className="invisible whitespace-nowrap"
        aria-hidden="true"
      >
        {reserveText}
      </span>

      {/* Overlay typing layer */}
      <span className="absolute inset-0">
        <span className="inline-flex items-baseline">
          <span aria-hidden="true">{visibleText}</span>
          <span
            aria-hidden="true"
            className={cn(
              "inline-block ml-1 rounded-xs",
              caretWidthClassName,
              caretHeightClassName,
              caretClassName,
              reduceMotion
                ? undefined
                : isTypingDone
                  ? doneCaretAnimationClassName
                  : typingCaretAnimationClassName
            )}
          />
        </span>
      </span>
    </span>
  );
}
