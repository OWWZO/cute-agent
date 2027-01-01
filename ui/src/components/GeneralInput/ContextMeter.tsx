import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type CSSProperties,
} from "react";
import { AnimatePresence, motion } from "motion/react";
import { toast } from "sonner";
import {
  DIGIT_EXIT_TRANSITION,
  DIGIT_ROLL_TRANSITION,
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
import { Spinner } from "@/components/ui/spinner";
import { conversationHistoryApi } from "@/services/agentConversation";
import {
  formatPercent,
  formatTokenCount,
  resolveContextMeterModel,
  type ContextMeterView,
} from "./contextMeterModel";

type Props = {
  usage?: ContextMeterView | null;
  contextWindow?: number | null;
  /** 当前会话；缺省时压缩按钮禁用（无会话可压缩）。 */
  sessionId?: string | null;
  /** 任务进行中：压缩按钮禁用，后端也会以 409 拒绝。 */
  busy?: boolean;
};

/** 压缩失败提示：409 是工作中，其余优先后端文案，超时单独说清。 */
function compactErrorMessage(error: unknown): string {
  const failure = error as {
    code?: string;
    message?: string;
    response?: {
      status?: number;
      data?: { info?: string; msg?: string; message?: string };
    };
  };
  if (failure?.response?.status === 409) {
    return "任务进行中，暂不可压缩上下文";
  }
  if (failure?.code === "ECONNABORTED") {
    return "压缩超时，请稍后重试";
  }
  const data = failure?.response?.data;
  return (
    data?.info || data?.msg || data?.message || "压缩失败，请稍后重试"
  );
}

/**
 * 分段 morph（820ms 登记特例）只在面板打开与占比显著变化时播：
 * 任一段占比变化达到该阈值（百分点）才算显著，流式 token 的小步
 * 增长直接落定，不随每次更新重播形变（问题 4）。
 */
export const CONTEXT_MORPH_SIGNIFICANT_DELTA = 0.03;
const CONTEXT_MORPH_MS = 820;

export function hasSignificantShareChange(
  previous: readonly number[],
  next: readonly number[]
): boolean {
  const length = Math.max(previous.length, next.length);
  for (let index = 0; index < length; index += 1) {
    if (
      Math.abs((next[index] ?? 0) - (previous[index] ?? 0)) >=
      CONTEXT_MORPH_SIGNIFICANT_DELTA
    ) {
      return true;
    }
  }
  return false;
}

/**
 * 大面板数字滚动（低频、主动查看才播）：只动 transform/opacity，
 * 无 blur（走 paint）、无过冲、无逐位交错延迟（问题 4）。
 * 角标不用 Roll——tabular-nums 瞬换，不在余光里翻。
 */
function Roll({ text, up }: { text: string; up: boolean }) {
  const { reduce } = useMotionConfig();
  if (reduce) {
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
                initial={{ y: up ? "0.18em" : "-0.18em", opacity: 0 }}
                animate={{ y: "0em", opacity: 1 }}
                exit={{ opacity: 0, transition: DIGIT_EXIT_TRANSITION }}
                transition={DIGIT_ROLL_TRANSITION}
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
  sessionId,
  busy = false,
}: Props) {
  // 正在压缩的会话 id：切会话后旧请求完成不串扰新会话的按钮与占用。
  const [compactingSessionId, setCompactingSessionId] = useState<
    string | null
  >(null);
  const compacting = sessionId != null && compactingSessionId === sessionId;
  // 响应带回的新占用先兜底显示；投影增量一到（usage 引用变化）即以投影为准。
  const [compactedUsage, setCompactedUsage] = useState<{
    sessionId: string;
    baseUsage: ContextMeterView | null | undefined;
    usage: ContextMeterView;
  } | null>(null);
  const effectiveUsage =
    compactedUsage &&
    compactedUsage.sessionId === sessionId &&
    compactedUsage.baseUsage === usage
      ? compactedUsage.usage
      : usage;
  const [hot, setHot] = useState<string | null>(null);
  const [panelOpen, setPanelOpen] = useState(false);
  const { reduce } = useMotionConfig();
  const [morphing, setMorphing] = useState(false);
  // 打开首帧分段等分作 morph 起点，下一帧落到真实占比，
  // 820ms 形变才真的播出来；之后小步更新不再重播。
  const [morphSeed, setMorphSeed] = useState(false);
  const morphTimerRef = useRef<number | null>(null);
  const morphFrameRef = useRef<number | null>(null);
  const cancelMorph = useCallback(() => {
    if (morphTimerRef.current !== null) {
      window.clearTimeout(morphTimerRef.current);
      morphTimerRef.current = null;
    }
    if (morphFrameRef.current !== null) {
      cancelAnimationFrame(morphFrameRef.current);
      morphFrameRef.current = null;
    }
    setMorphing(false);
    setMorphSeed(false);
  }, []);
  const startMorph = useCallback(() => {
    // reduce 直接显示真值：不开 morph 窗口、不设定时器（动效计划 4.4）。
    if (reduce) return;
    setMorphing(true);
    if (morphTimerRef.current !== null) {
      window.clearTimeout(morphTimerRef.current);
    }
    morphTimerRef.current = window.setTimeout(() => {
      morphTimerRef.current = null;
      setMorphing(false);
    }, CONTEXT_MORPH_MS);
  }, [reduce]);
  useEffect(() => cancelMorph, [cancelMorph]);
  // 跨会话不从上一份占比插值：切会话即清 morph/等分起帧与定时器，
  // 占比快照在下方 effect 按 sessionId 重置。
  const morphSessionRef = useRef(sessionId);
  useEffect(() => {
    if (morphSessionRef.current !== sessionId) {
      morphSessionRef.current = sessionId;
      cancelMorph();
    }
  }, [sessionId, cancelMorph]);

  const { max, used, kinds, barKinds, roomTokens } = resolveContextMeterModel(
    effectiveUsage,
    contextWindow
  );

  const handleCompact = useCallback(async () => {
    if (!sessionId || busy || compacting) {
      return;
    }
    setCompactingSessionId(sessionId);
    try {
      const result = await conversationHistoryApi.compactContext(sessionId);
      if (result.compacted) {
        if (result.contextUsage) {
          // 占用跳变由已有分段 morph 承接（显著变化自动播），不另写动画。
          setCompactedUsage({
            sessionId,
            baseUsage: usage,
            usage: result.contextUsage,
          });
        }
        const before = result.beforeTokens;
        const after = result.afterTokens;
        toast.success(
          typeof before === "number" && typeof after === "number"
            ? `上下文已压缩（对话段 ${formatTokenCount(before)} → ${formatTokenCount(after)}）`
            : "上下文已压缩"
        );
      } else {
        toast.info(result.reason || "当前无需压缩");
      }
    } catch (error) {
      toast.error(compactErrorMessage(error));
    } finally {
      setCompactingSessionId((current) =>
        current === sessionId ? null : current
      );
    }
  }, [busy, compacting, sessionId, usage]);

  const hotKind = hot ? barKinds.find((kind) => kind.id === hot) ?? null : null;
  const target = hotKind ? hotKind.tokens : used;
  const previousTarget = useRef(target);
  const up = target >= previousTarget.current;
  if (target !== previousTarget.current) {
    previousTarget.current = target;
  }

  const triggerSegments = barKinds.filter((kind) => kind.tokens > 0);
  const usedRatio = max > 0 ? Math.min(1, Math.max(0, used / max)) : 0;
  // 分段占比快照：面板开着时只有显著变化才重新打开 morph 窗口，
  // 小步 token 增长静默落定（CSS 侧无 data-morph 时 flex-grow 无过渡）。
  const segmentShares = barKinds.map((kind) =>
    max > 0 ? kind.tokens / max : 0
  );
  const previousSharesRef = useRef(segmentShares);
  const sharesSessionRef = useRef(sessionId);
  const sharesKey = segmentShares.join(",");
  useEffect(() => {
    const previous = previousSharesRef.current;
    previousSharesRef.current = segmentShares;
    if (sharesSessionRef.current !== sessionId) {
      // 跨会话首帧只重置快照，不拿上一会话占比当插值起点。
      sharesSessionRef.current = sessionId;
      return;
    }
    if (panelOpen && hasSignificantShareChange(previous, segmentShares)) {
      startMorph();
    }
    // segmentShares 每次渲染都是新数组，用 sharesKey 做值比较触发。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sharesKey, panelOpen, startMorph, sessionId]);
  const ringCircumference = 2 * Math.PI * 7;

  return (
    <div className="ctx-shell">
      <Popover
        open={panelOpen}
        onOpenChange={(next) => {
          setPanelOpen(next);
          if (next && !reduce) {
            // 快速关开先取消旧 rAF，旧帧不得清掉新一轮等分起帧。
            if (morphFrameRef.current !== null) {
              cancelAnimationFrame(morphFrameRef.current);
            }
            setMorphSeed(true);
            startMorph();
            morphFrameRef.current = requestAnimationFrame(() => {
              morphFrameRef.current = null;
              setMorphSeed(false);
            });
          } else if (!next) {
            cancelMorph();
          }
        }}
      >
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
                    style={
                      reduce
                        ? undefined
                        : {
                            transition:
                              "stroke-dashoffset var(--duration-base) var(--ease-out)",
                          }
                    }
                  />
                </svg>
                {/* 角标（问题 4）：tabular-nums 瞬换数值，不逐字翻滚、
                    不 blur、不过冲、不交错——运行中余光不被抢。
                    翻滚质感只留点开后的大面板。 */}
                <span className="text-ui-sm tabular-nums text-foreground-subtle">
                  {formatPercent(max > 0 ? used / max : 0)}
                </span>
              </button>
            </PopoverTrigger>
          </TooltipTrigger>
          <TooltipContent side="top">
            上下文 {formatTokenCount(used)} / {formatTokenCount(max)}
          </TooltipContent>
        </Tooltip>
        <PopoverContent
          align="end"
          side="top"
          // 例外保留：触发器嵌在 composer 内，16px 才能越过 composer
          // 上沿、24px 碰撞边距避开输入栏（原语默认 8/16，§22.3/026）。
          sideOffset={16}
          collisionPadding={24}
          className="ctx-popover w-auto overflow-visible border-0 bg-chat-surface p-0 shadow-none"
        >
          <div
            className="ctx"
            data-hot={hot || undefined}
            data-morph={morphing || undefined}
            onPointerLeave={() => setHot(null)}
          >
        <div className="ctx-head">
          <span className="ctx-title">上下文</span>
          <button
            type="button"
            className="ctx-act"
            disabled={!sessionId || busy || compacting}
            aria-busy={compacting || undefined}
            title={busy ? "任务进行中，结束后可压缩" : undefined}
            onClick={() => void handleCompact()}
          >
            {compacting ? <Spinner className="size-3.5" /> : null}
            {compacting ? "压缩中…" : "压缩"}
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
                flexGrow: morphSeed ? 1 : Math.max(kind.tokens, 0.01),
                ...segmentCorners(index === 0, false),
              } as CSSProperties}
              onPointerEnter={() => setHot(kind.id)}
            />
          ))}
          <i
            className="ctx-seg ctx-seg-room"
            style={{
              flexGrow: morphSeed ? 1 : Math.max(roomTokens, 0.01),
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
