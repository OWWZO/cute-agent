import { useMemo } from "react";
import { AnimatePresence, motion } from "motion/react";
import { cn } from "@/lib/utils";
import { FLIP_TRANSITION } from "@/lib/motion";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";

/**
 * 逐字符 3D 翻页数字（移植自 ZCode `components/ui/flip-metric-value.tsx`）。
 *
 * 用于工具卡尾部的 `+N −M` 计数：数字变化时单槽绕 X 轴翻转，不整块跳动。
 * 非数字字符（小数点、单位）走静态 inline，避免混排时视觉中线不一致。
 */

function isDigitCharacter(character: string) {
  return /^[0-9]$/.test(character);
}

function getCharacterWidthClass(character: string) {
  if (isDigitCharacter(character)) {
    return "w-[0.66em]";
  }
  if (character === ":" || character === ".") {
    return "w-[0.34em]";
  }
  return "w-[0.7em]";
}

/**
 * 槽位键按距右端位置算（动效批6 右对齐槽位）：9→10 时个位槽身份
 * 不变、新十位槽从左侧进入，而不是全体左对齐重排翻页。
 */
export function flipSlotKey(index: number, length: number): number {
  return index - length;
}

function MetricCharacter({
  character,
  slotKey,
  reducedMotion,
  animateInitial,
}: {
  character: string;
  slotKey: number;
  reducedMotion: boolean;
  animateInitial: boolean;
}) {
  const widthClass = getCharacterWidthClass(character);

  // 所有字符统一固定高度并居中，翻页只发生在槽内。
  if (!isDigitCharacter(character) || reducedMotion) {
    return (
      <span
        aria-hidden="true"
        className={cn(
          "inline-flex h-[1.15em] shrink-0 items-center justify-center leading-none",
          widthClass
        )}
      >
        {character}
      </span>
    );
  }

  return (
    <span
      aria-hidden="true"
      className={cn(
        "relative inline-flex h-[1.15em] shrink-0 items-center justify-center overflow-hidden leading-none [perspective:8em]",
        widthClass
      )}
    >
      <AnimatePresence initial={animateInitial}>
        <motion.span
          key={`${slotKey}-${character}`}
          className="absolute inset-0 flex items-center justify-center leading-none"
          initial={{
            rotateX: -90,
            y: "-0.45em",
            opacity: 0
          }}
          animate={{
            rotateX: 0,
            y: 0,
            opacity: 1
          }}
          exit={{
            rotateX: 90,
            y: "0.45em",
            opacity: 0
          }}
          transition={FLIP_TRANSITION}
        >
          {character}
        </motion.span>
      </AnimatePresence>
    </span>
  );
}

export function FlipMetricValue({
  value,
  className,
  animateInitial = false,
}: {
  value: string;
  className?: string;
  animateInitial?: boolean;
}) {
  const reducedMotion = usePrefersReducedMotion();
  const characters = useMemo(() => Array.from(value), [value]);

  return (
    <span
      aria-label={value}
      className={cn(
        "inline-flex max-w-full items-center justify-end overflow-hidden whitespace-nowrap align-middle leading-none",
        className
      )}
      role="text"
      title={value}
    >
      {characters.map((character, index) => (
        <MetricCharacter
          key={flipSlotKey(index, characters.length)}
          character={character}
          slotKey={flipSlotKey(index, characters.length)}
          reducedMotion={reducedMotion}
          animateInitial={animateInitial}
        />
      ))}
    </span>
  );
}
