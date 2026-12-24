import { useRef, useState, type CSSProperties } from "react";
import { AnimatePresence, motion } from "motion/react";
import {
  DIGIT_EXIT_TRANSITION,
  DIGIT_ROLL_TRANSITION,
  DIGIT_STAGGER_SECONDS,
  useMotionConfig,
} from "@/lib/motion";

import "./ContextMeter.css";
import {
  Tooltip,
  TooltipContent,
  TooltipTrigger,
} from "@/components/ui/tooltip";
import {
  Popover,
  PopoverContent,
  PopoverTrigger,
} from "@/components/ui/popover";
import {
  formatPercent,
  formatTokenCount,
  resolveContextMeterModel,
  type ContextMeterView,
} from "./contextMeterModel";

type Props = {
  usage?: ContextMeterView | null;
  contextWindow?: number | null;
  /**
   * 角标数字是否允许翻滚：只在账本运行态期间为 true（与顶栏/停止按钮
   * 同一派生，问题 2）。终答落账同帧翻假，角标数字静默落定，不再
   * 在运行态撤下后还翻 0.8 秒。点开的大面板不受此限（批次 C 再收角标）。
   */
  animateDigits?: boolean;
};

function Roll({
  text,
  up,
  animate = true,
}: {
  text: string;
  up: boolean;
  animate?: boolean;
}) {
  const { reduce } = useMotionConfig();
  // reduced 或运行态已收口：数字直接静态呈现，不滚动、不模糊、不交错。
  if (reduce || !animate) {
    return (
      <span className="ctx-roll" aria-hidden="true">
        {text}
      </span>
    );
  }
  const chars = text.split("");
  return (
    <span className="ctx-roll" aria-hidden="true">
      {chars.map((char, index) => {
        const place = chars.length - 1 - index;
        if (!/[0-9]/.test(char)) {
          return (
            <span key={`symbol-${place}`} className="ctx-sym">
              {char}
            </span>
          );
        }
        return (
          <span key={`place-${place}`} className="ctx-wheel">
            <AnimatePresence initial={false} mode="popLayout">
              <motion.span
                key={char}
                className="ctx-digit"
                initial={{ y: up ? "0.18em" : "-0.18em", opacity: 0, filter: "blur(2px)" }}
                animate={{ y: "0em", opacity: 1, filter: "blur(0px)" }}
                exit={{ opacity: 0, filter: "blur(2px)", transition: DIGIT_EXIT_TRANSITION }}
                transition={{
                  ...DIGIT_ROLL_TRANSITION,
                  delay: index * DIGIT_STAGGER_SECONDS,
                }}
              >
                {char}
              </motion.span>
            </AnimatePresence>
          </span>
        );
      })}
    </span>
  );
}

const CORNER_RADIUS = { outer: 6, inner: 2 } as const;

function segmentCorners(first: boolean, last: boolean): CSSProperties {
  return {
    borderTopLeftRadius: first ? CORNER_RADIUS.outer : CORNER_RADIUS.inner,
    borderBottomLeftRadius: first ? CORNER_RADIUS.outer : CORNER_RADIUS.inner,
    borderTopRightRadius: last ? CORNER_RADIUS.outer : CORNER_RADIUS.inner,
    borderBottomRightRadius: last ? CORNER_RADIUS.outer : CORNER_RADIUS.inner,
  };
}

export default function ContextMeter({
  usage,
  contextWindow,
  animateDigits = true,
}: Props) {
  const [compact, setCompact] = useState(false);
  const [hot, setHot] = useState<string | null>(null);

  const { max, used, kinds, barKinds, roomTokens } = resolveContextMeterModel(
    usage,
    contextWindow,
    compact
  );

  const hotKind = hot ? barKinds.find((kind) => kind.id === hot) ?? null : null;
  const target = hotKind ? hotKind.tokens : used;
  const previousTarget = useRef(target);
  const up = target >= previousTarget.current;
  if (target !== previousTarget.current) {
    previousTarget.current = target;
  }

  const triggerSegments = barKinds.filter((kind) => kind.tokens > 0);
  const usedRatio = max > 0 ? Math.min(1, Math.max(0, used / max)) : 0;
  const ringCircumference = 2 * Math.PI * 7;

  return (
    <div className="ctx-shell">
      <Popover>
        <Tooltip>
          <TooltipTrigger asChild>
            <PopoverTrigger asChild>
              <button
                type="button"
                className="ctx-trigger"
                aria-label={`上下文 ${formatTokenCount(used)}，共 ${formatTokenCount(max)}，已用 ${formatPercent(max > 0 ? used / max : 0)}`}
              >
                {/* 环形进度（P0）：触发器只留环 + 百分比，分段明细在弹层里。 */}
                <svg
                  className="ctx-ring"
                  width="18"
                  height="18"
                  viewBox="0 0 18 18"
                  aria-hidden="true"
                  data-segments={triggerSegments.length}
                >
                  <circle
                    cx="9"
                    cy="9"
                    r="7"
                    fill="none"
                    stroke="var(--apple-fill)"
                    strokeWidth="2.5"
                  />
                  <circle
                    cx="9"
                    cy="9"
                    r="7"
                    fill="none"
                    stroke="var(--apple-accent)"
                    strokeWidth="2.5"
                    strokeLinecap="round"
                    strokeDasharray={ringCircumference}
                    strokeDashoffset={ringCircumference * (1 - usedRatio)}
                    transform="rotate(-90 9 9)"
                    style={{
                      transition: animateDigits
                        ? "stroke-dashoffset var(--duration-base) var(--ease-out)"
                        : "none",
                    }}
                  />
                </svg>
                <span className="text-ui-sm tabular-nums text-foreground-subtle">
                  {/* 百分比与弹层 Token 数同走 300ms 数字滚动（P2），
                      方向按 used 增减；reduced 时 Roll 内部静态直达。 */}
                  <Roll
                    text={formatPercent(max > 0 ? used / max : 0)}
                    up={up}
                    animate={animateDigits}
                  />
                </span>
              </button>
            </PopoverTrigger>
          </TooltipTrigger>
          <TooltipContent side="top" sideOffset={8}>
            上下文 {formatTokenCount(used)} / {formatTokenCount(max)}
          </TooltipContent>
        </Tooltip>
        <PopoverContent
          align="end"
          side="top"
          sideOffset={16}
          collisionPadding={24}
          className="ctx-popover w-auto overflow-visible border-0 bg-chat-surface p-0 shadow-none ring-0"
        >
          <div
            className="ctx"
            data-hot={hot || undefined}
            onPointerLeave={() => setHot(null)}
          >
        <div className="ctx-head">
          <span className="ctx-title">上下文</span>
          <button
            type="button"
            className="ctx-act"
            data-quiet={compact || undefined}
            onClick={() => {
              setCompact((value) => !value);
            }}
          >
            {compact ? "还原" : "压缩"}
          </button>
        </div>
        <div className="ctx-figure" aria-live="polite">
          <span className="ctx-num">
            <span className="ctx-sr">{formatTokenCount(target)}</span>
            <Roll text={formatTokenCount(target)} up={up} />
          </span>
          <span className="ctx-of">
            {hotKind ? hotKind.name : `共 ${formatTokenCount(max)}`}
          </span>
        </div>
        <div
          className="ctx-bar"
          aria-hidden="true"
          onPointerLeave={() => setHot(null)}
        >
          {barKinds.map((kind, index) => (
            <i
              key={kind.id}
              className="ctx-seg"
              data-kind={kind.id}
              data-dim={hot !== null && hot !== kind.id || undefined}
              style={{
                flexGrow: Math.max(kind.tokens, 0.01),
                ...segmentCorners(index === 0, false),
              } as CSSProperties}
              onPointerEnter={() => setHot(kind.id)}
            />
          ))}
          <i
            className="ctx-seg ctx-seg-room"
            style={{
              flexGrow: Math.max(roomTokens, 0.01),
              ...segmentCorners(false, true),
            }}
            data-dim={hot !== null || undefined}
          />
        </div>
        <div className="ctx-chips" onPointerLeave={() => setHot(null)}>
          {kinds.map((kind) => (
            <button
              key={kind.id}
              type="button"
              className="ctx-chip"
              title={`${kind.name} ${formatTokenCount(kind.tokens)}`}
              data-on={hot === kind.id || undefined}
              onPointerEnter={() => setHot(kind.id)}
              onFocus={() => setHot(kind.id)}
              onBlur={() => setHot(null)}
            >
              <i className="ctx-swatch" data-kind={kind.id} />
              {kind.name}
              <span className="ctx-chip-value">
                {formatPercent(kind.percent)}
              </span>
            </button>
          ))}
        </div>
      </div>
      </PopoverContent>
      </Popover>
    </div>
  );
}

export type { ContextMeterView };
