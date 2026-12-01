import { useRef, useState, type CSSProperties } from "react";
import { AnimatePresence, motion } from "motion/react";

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

type ContextKind = {
  id: string;
  name: string;
  tokens: number;
};

type ContextMeterView = {
  max: number;
  promptTokens?: number;
  sys?: number;
  tools?: number;
  history?: number;
};

type Props = {
  usage?: ContextMeterView | null;
  contextWindow?: number | null;
};

const CHAT_COMPACT_RATIO = 0.28;
const DIGIT_DURATION_SECONDS = 0.5;
const DIGIT_STAGGER_SECONDS = 0.07;
const DIGIT_EASE = [0.34, 1.45, 0.64, 1] as const;
const DIGIT_EXIT_TRANSITION = { duration: 0.16 } as const;

const clampTokens = (value: number | null | undefined) =>
  typeof value === "number" && Number.isFinite(value) && value > 0 ? value : 0;

const formatTokens = (tokens: number) => `${(tokens / 1000).toFixed(1)}K`;

function Roll({ text, up }: { text: string; up: boolean }) {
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
                  duration: DIGIT_DURATION_SECONDS,
                  ease: DIGIT_EASE,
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

export default function ContextMeter({ usage, contextWindow }: Props) {
  const [compact, setCompact] = useState(false);
  const [hot, setHot] = useState<string | null>(null);

  const max = Math.max(1, clampTokens(usage?.max) || clampTokens(contextWindow) || 100_000);
  const measured = Math.min(max, clampTokens(usage?.promptTokens));
  const historyTokens = clampTokens(usage?.history);
  const toolsTokens = clampTokens(usage?.tools);
  const sysTokens = clampTokens(usage?.sys);
  const compactReduction = historyTokens - Math.round(historyTokens * CHAT_COMPACT_RATIO);
  const estimatedSum = historyTokens + toolsTokens + sysTokens;
  const unattributed = Math.max(0, measured - estimatedSum);
  const used = Math.max(0, (measured || estimatedSum) - (compact ? compactReduction : 0));
  const chatTokens = historyTokens - (compact ? compactReduction : 0);
  const kinds: ContextKind[] = [
    { id: "chat", name: "对话", tokens: chatTokens },
    { id: "tools", name: "工具", tokens: toolsTokens },
    { id: "sys", name: "系统", tokens: sysTokens },
    ...(unattributed > 0 ? [{ id: "other", name: "未分类", tokens: unattributed }] : []),
  ];

  const hotIndex = hot ? kinds.findIndex((kind) => kind.id === hot) : -1;
  const target = hotIndex >= 0 ? kinds[hotIndex].tokens : used;
  const previousTarget = useRef(target);
  const up = target >= previousTarget.current;
  if (target !== previousTarget.current) {
    previousTarget.current = target;
  }

  const visibleTokens = kinds.reduce((sum, kind) => sum + kind.tokens, 0);
  const roomTokens = Math.max(0, max - visibleTokens);
  const hotKind = hotIndex >= 0 ? kinds[hotIndex] : null;
  const triggerWidth = 56;
  const triggerSegments = kinds.filter((kind) => kind.tokens > 0);

  return (
    <div className="ctx-shell">
      <Popover>
        <Tooltip>
          <TooltipTrigger asChild>
            <PopoverTrigger asChild>
              <button
                type="button"
                className="ctx-trigger"
                aria-label={`上下文 ${formatTokens(used)}，共 ${formatTokens(max)}`}
              >
                <span className="ctx-trigger-track">
                  {triggerSegments.map((kind, index) => (
                    <span
                      key={kind.id}
                      className="ctx-trigger-seg"
                      data-kind={kind.id}
                      data-first={index === 0 || undefined}
                      data-last={index === triggerSegments.length - 1 || undefined}
                      style={{
                        width: `${(kind.tokens / max) * triggerWidth}px`,
                      }}
                    />
                  ))}
                </span>
              </button>
            </PopoverTrigger>
          </TooltipTrigger>
          <TooltipContent side="top" sideOffset={8}>
            上下文 {formatTokens(used)} / {formatTokens(max)}
          </TooltipContent>
        </Tooltip>
        <PopoverContent
          align="end"
          side="top"
          sideOffset={16}
          collisionPadding={24}
          className="ctx-popover w-auto overflow-visible border-0 bg-[var(--chat-surface)] p-0 shadow-none ring-0"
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
            <span className="ctx-sr">{formatTokens(target)}</span>
            <Roll text={formatTokens(target)} up={up} />
          </span>
          <span className="ctx-of">
            {hotKind ? hotKind.name : `共 ${formatTokens(max)}`}
          </span>
        </div>
        <div
          className="ctx-bar"
          aria-hidden="true"
          onPointerLeave={() => setHot(null)}
        >
          {kinds.map((kind, index) => (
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
              data-on={hot === kind.id || undefined}
              onPointerEnter={() => setHot(kind.id)}
              onFocus={() => setHot(kind.id)}
              onBlur={() => setHot(null)}
            >
              <i className="ctx-swatch" data-kind={kind.id} />
              {kind.name}
              <span className="ctx-chip-value">{formatTokens(kind.tokens)}</span>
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
