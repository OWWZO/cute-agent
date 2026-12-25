import {
  memo,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type MouseEventHandler,
  type ReactNode,
} from "react";
import { BrainIcon, ChevronRightIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import {
  Collapsible,
  CollapsibleContent,
  CollapsibleTrigger,
} from "@/components/ui/collapsible";
import { usePinScrollOnToggle } from "@/hooks/usePinScrollOnToggle";
import {
  DURATION,
  EASE_SPRING_CSS,
  prefersReducedMotion,
  proportionalExpandDurationMs,
} from "@/lib/motion";

/** 思考限高（与 thinking-detail.css .cute-thinking-live max-height 同值）。 */
const THINKING_COLLAPSED_HEIGHT_PX = 160;

type ThinkingBlockProps = {
  text: string;
  streaming?: boolean;
  foldable?: boolean;
  label?: string;
  /** 已格式化好的时长文本（如 `0.1s`），原样展示。`durationMs` 优先于它。 */
  durationLabel?: string;
  /** 毫秒数：组件内拼成「持续了 X 秒」，与 ZCode 的 `chat.reasoning.durationSeconds` 同义。 */
  durationMs?: number;
  /** 标题行右侧额外控件（如版本切换），点击不触发折叠 */
  headerExtra?: ReactNode;
  /** 当前片段进入明确终态后是否自动收起；由调用方用条目事实判断，不看整轮是否结束。 */
  autoCollapseOnStreamEnd?: boolean;
  className?: string;
};

/**
 * 思考内容收起后不能立刻卸载 children：Radix 的高度动画需要 closed 阶段
 * 仍能读到真实内容高度（对齐 ZCode `REASONING_CONTENT_COLLAPSE_UNMOUNT_DELAY_MS`）。
 */
const COLLAPSE_UNMOUNT_DELAY_MS = 300;
/** 流式状态边界可能抖动；结束态稳定一小段时间后再收起，避免整块内容反复开合。 */
const STREAM_END_SETTLE_MS = 220;

function hasTextSelection(): boolean {
  if (typeof window === "undefined") {
    return false;
  }
  return Boolean(window.getSelection()?.toString());
}

/**
 * 用户回到底部附近即可恢复跟随，真正的“离开底部”由向上滚动意图决定。
 * 这个阈值只用于恢复，不能拿去判断“用户是否还想继续跟随”。
 */
export const THINKING_FOLLOW_RESUME_OFFSET_PX = 70;
/** 程序化 scrollTop 赋值与浏览器派发 scroll 事件之间的位置误差。 */
const PROGRAMMATIC_SCROLL_TOLERANCE_PX = 1;

export function isThinkingAtBottom(
  element: {
    scrollHeight: number;
    scrollTop: number;
    clientHeight: number;
  },
  resumeOffsetPx: number = THINKING_FOLLOW_RESUME_OFFSET_PX
): boolean {
  return (
    element.scrollHeight - element.scrollTop - element.clientHeight <=
    resumeOffsetPx
  );
}

type ThinkingScrollInput = {
  scrollTop: number;
  scrollHeight: number;
  clientHeight: number;
  /** 上一次 scroll 事件看到的位置；用来判断这次是向上还是向下。 */
  lastScrollTop: number;
  /** 用户是否已经主动向上滚过。 */
  escaped: boolean;
  /** 组件自己吸底时写入的目标位置；命中它说明这次 scroll 不是用户操作。 */
  pendingProgrammaticTop: number | null;
};

type ThinkingScrollState = {
  following: boolean;
  escaped: boolean;
  lastScrollTop: number;
  pendingProgrammaticTop: number | null;
};

/**
 * 思考块的跟随状态只由两件事决定：
 * 1. 用户主动向上滚过（escaped）→ 立即停止跟随，直到重新回到底部；
 * 2. 组件自己吸底产生的 scroll 事件 → 必须忽略，否则内容在事件派发前继续变高，
 *    就会被误判成“用户已经离开底部”，跟随从此永久失效。
 */
export function resolveThinkingScrollState(
  input: ThinkingScrollInput
): ThinkingScrollState {
  const {
    scrollTop,
    scrollHeight,
    clientHeight,
    lastScrollTop,
    escaped,
    pendingProgrammaticTop,
  } = input;

  if (
    pendingProgrammaticTop !== null &&
    Math.abs(scrollTop - pendingProgrammaticTop) <=
      PROGRAMMATIC_SCROLL_TOLERANCE_PX
  ) {
    return {
      following: !escaped,
      escaped,
      lastScrollTop: scrollTop,
      pendingProgrammaticTop: null,
    };
  }

  const wentUp = scrollTop < lastScrollTop;
  const wentDown = scrollTop > lastScrollTop;
  let nextEscaped = escaped;
  if (wentUp) {
    nextEscaped = true;
  } else if (wentDown) {
    nextEscaped = false;
  }
  const following =
    !nextEscaped &&
    isThinkingAtBottom({ scrollHeight, scrollTop, clientHeight });

  return {
    following,
    escaped: nextEscaped,
    lastScrollTop: scrollTop,
    pendingProgrammaticTop: null,
  };
}

/**
 * 流式思考块只需要「跟随最新内容」这一种自动滚动。
 * 正文高度变化时统一用 rAF 合并，避免每个 token 都同步改 scrollTop 造成画面抖动。
 */
function scheduleThinkingScrollToBottom(
  element: HTMLElement,
  frameRef: { current: number | null },
  stateRef: { current: ThinkingScrollState }
): void {
  if (frameRef.current !== null) {
    return;
  }
  frameRef.current = requestAnimationFrame(() => {
    frameRef.current = null;
    const state = stateRef.current;
    if (!state.following) {
      return;
    }
    const target = element.scrollHeight - element.clientHeight;
    if (target === element.scrollTop) {
      return;
    }
    // 先登记目标位置再赋值：由此产生的 scroll 事件必须被识别为组件自己滚动。
    // 同时把 lastScrollTop 提前到目标位置，用户若在同帧内向上滚，方向判断仍然正确。
    stateRef.current = {
      ...state,
      pendingProgrammaticTop: target,
      lastScrollTop: target,
    };
    element.scrollTop = target;
  });
}

/** 收起 + 流式时，标题右侧滚动显示思考的最后一行（图3 的核心观感）。 */
export function resolveStreamingSummary(text: string): string | undefined {
  // 只展示已经换行结束的完整行。若拿正在增长的末行做摘要，右侧文本会每个
  // token 都重新排版，折叠态看起来像闪烁/重叠。
  // 从尾部反向逐行扫描：只切最后几行，不再把整段思考 split 成上千行
  // 字符串（流式每帧调用，思考越长浪费越大）。语义与全量 split 一致：
  // 只认已经换行结束的完整行，跳过尾部空行。
  let end = text.lastIndexOf("\n");
  if (end <= 0) {
    return undefined;
  }
  while (end > 0) {
    const start = text.lastIndexOf("\n", end - 1) + 1;
    const line = text.slice(start, end).trim();
    if (line) {
      return line;
    }
    end = start - 1;
  }
  return undefined;
}

/**
 * 时长文案：数字在调用处统一换算成整秒；这里只处理已格式化文本和结束态兜底。
 */
function resolveDurationText(
  durationLabel: string | undefined,
  streaming: boolean
): string | undefined {
  if (durationLabel) {
    return durationLabel;
  }
  if (!streaming) {
    return "持续了几秒";
  }
  return undefined;
}

export const ThinkingBlock = memo(function ThinkingBlock({
  text,
  streaming = false,
  foldable = true,
  label = "思考",
  durationLabel,
  durationMs,
  headerExtra,
  autoCollapseOnStreamEnd = true,
  className,
}: ThinkingBlockProps) {
  const bodyRef = useRef<HTMLPreElement | null>(null);
  const [headRef, pinScroll] = usePinScrollOnToggle<HTMLButtonElement>();
  const scrollFrameRef = useRef<number | null>(null);
  const streamEndTimerRef = useRef<number | null>(null);
  const scrollStateRef = useRef<ThinkingScrollState>({
    following: true,
    escaped: false,
    lastScrollTop: 0,
    pendingProgrammaticTop: null,
  });
  const wasStreamingRef = useRef(streaming);
  /** 用户手动点过折叠后，流式过程中不再被强制拉开 */
  const userToggledRef = useRef(false);
  const isFoldable = foldable && Boolean(text.trim());
  const [open, setOpen] = useState(
    () => Boolean(streaming) || !autoCollapseOnStreamEnd
  );
  const [shouldRenderContent, setShouldRenderContent] = useState(() =>
    Boolean(streaming) || !autoCollapseOnStreamEnd
  );
  // P1 限高：展开默认 160px 渐隐，内容真溢出才给「展开全部」。
  const [expandedAll, setExpandedAll] = useState(false);
  const expandAllAnimationRef = useRef<Animation | null>(null);
  const [overflowing, setOverflowing] = useState(false);
  useEffect(() => {
    const el = bodyRef.current;
    if (!el || !open) return;
    setOverflowing(el.scrollHeight > 160 + 1);
  }, [text, open, expandedAll]);

  useEffect(() => {
    const wasStreaming = wasStreamingRef.current;
    wasStreamingRef.current = streaming;
    if (streaming) {
      if (streamEndTimerRef.current !== null) {
        window.clearTimeout(streamEndTimerRef.current);
        streamEndTimerRef.current = null;
      }
      if (!wasStreaming) {
        scrollStateRef.current = {
          ...scrollStateRef.current,
          following: true,
          escaped: false,
          pendingProgrammaticTop: null,
        };
        if (!userToggledRef.current) {
          setOpen(true);
        }
      }
      return;
    }
    if (!autoCollapseOnStreamEnd || userToggledRef.current) {
      if (streamEndTimerRef.current !== null) {
        window.clearTimeout(streamEndTimerRef.current);
        streamEndTimerRef.current = null;
      }
      if (!autoCollapseOnStreamEnd && !userToggledRef.current) {
        setOpen(true);
      }
      return;
    }
    if (streamEndTimerRef.current !== null) {
      window.clearTimeout(streamEndTimerRef.current);
    }
    streamEndTimerRef.current = window.setTimeout(() => {
      streamEndTimerRef.current = null;
      // 自动收起不解除贴底；标题已在视口上方时补偿下方阅读位置，
      // 避免用户上滑看正文时内容被收起的思考块往上拽。
      pinScroll({ mode: "below" });
      setOpen(false);
    }, STREAM_END_SETTLE_MS);
  }, [autoCollapseOnStreamEnd, pinScroll, streaming, text]);

  useEffect(() => {
    return () => {
      if (streamEndTimerRef.current !== null) {
        window.clearTimeout(streamEndTimerRef.current);
        streamEndTimerRef.current = null;
      }
    };
  }, []);

  // 收起后延迟卸载：让收起动画先跑完，再拆掉重 DOM。
  useEffect(() => {
    if (open) {
      setShouldRenderContent(true);
      return;
    }
    if (!shouldRenderContent) {
      return;
    }
    const timer = window.setTimeout(
      () => setShouldRenderContent(false),
      COLLAPSE_UNMOUNT_DELAY_MS
    );
    return () => window.clearTimeout(timer);
  }, [open, shouldRenderContent]);

  useEffect(() => {
    const el = bodyRef.current;
    if (!el || !open) return;
    scheduleThinkingScrollToBottom(
      el,
      scrollFrameRef,
      scrollStateRef
    );
    return () => {
      if (scrollFrameRef.current !== null) {
        cancelAnimationFrame(scrollFrameRef.current);
        scrollFrameRef.current = null;
      }
    };
  }, [text, open]);

  const handleBodyScroll = useCallback(() => {
    const el = bodyRef.current;
    if (!el) return;
    scrollStateRef.current = resolveThinkingScrollState({
      scrollTop: el.scrollTop,
      scrollHeight: el.scrollHeight,
      clientHeight: el.clientHeight,
      ...scrollStateRef.current,
    });
  }, []);

  /**
   * 滚轮向上时先把跟随关掉，避免下一帧的吸底把用户刚滚出来的位置又拽回去。
   * scroll 事件是异步派发的，只靠 onScroll 会晚一帧。
   */
  const handleBodyWheel = useCallback((deltaY: number) => {
    const el = bodyRef.current;
    if (deltaY >= 0 || !el || el.scrollHeight <= el.clientHeight) {
      return;
    }
    scrollStateRef.current = {
      ...scrollStateRef.current,
      following: false,
      escaped: true,
    };
  }, []);

  /** Radix 负责 toggle；这里只拦「用户正在选中文本」这一种情况，避免打断复制。 */
  const handleOpenChange = useCallback((next: boolean) => {
    if (hasTextSelection()) {
      return;
    }
    if (streamEndTimerRef.current !== null) {
      window.clearTimeout(streamEndTimerRef.current);
      streamEndTimerRef.current = null;
    }
    userToggledRef.current = true;
    pinScroll({ expanding: next });
    setOpen(next);
  }, [pinScroll]);

  /**
   * 只做冒泡拦截，**不要** `preventDefault`：
   * Radix 的 Slot 会把我们的 onClick 与它自己的 toggle handler 组合，
   * 部分版本的 `composeEventHandlers` 会检查 `defaultPrevented` 并跳过 toggle。
   * 折叠本身交给 Radix（`onOpenChange`），这里不重复 toggle。
   */
  /**
   * 展开全部 / 收起思考：WAAPI 从当前高度过渡到 scrollHeight / 160px
   * 限高（动效批3），不再 max-height 瞬切顶版面；pinScroll 把标题
   * 钉在原位，贴底时展开内容不会把标题顶出视口。收起时先用内联
   * max-height:none 顶住 CSS 限高，动画播完再清掉落回 160px。
   * reduced-motion 直接瞬时切换。
   */
  const toggleExpandedAll = useCallback(() => {
    const el = bodyRef.current;
    const next = !expandedAll;
    pinScroll({ expanding: next });
    if (!el || prefersReducedMotion() || typeof el.animate !== "function") {
      setExpandedAll(next);
      return;
    }
    const fromHeight = el.getBoundingClientRect().height;
    const targetHeight = next
      ? el.scrollHeight
      : THINKING_COLLAPSED_HEIGHT_PX;
    expandAllAnimationRef.current?.cancel();
    expandAllAnimationRef.current = null;
    const duration = proportionalExpandDurationMs({
      baseMs: (next ? DURATION.dropdown : DURATION.base) * 1000,
      fromHeight,
      targetHeight,
      fullHeight: Math.max(el.scrollHeight, fromHeight),
    });
    if (duration <= 0) {
      setExpandedAll(next);
      return;
    }
    if (!next) {
      el.style.maxHeight = "none";
    }
    const animation = el.animate(
      [{ height: `${fromHeight}px` }, { height: `${targetHeight}px` }],
      { duration, easing: EASE_SPRING_CSS }
    );
    expandAllAnimationRef.current = animation;
    animation.onfinish = () => {
      if (expandAllAnimationRef.current !== animation) return;
      expandAllAnimationRef.current = null;
      el.style.maxHeight = "";
    };
    setExpandedAll(next);
  }, [expandedAll, pinScroll]);

  useEffect(
    () => () => {
      expandAllAnimationRef.current?.cancel();
    },
    []
  );

  const handleTriggerClick: MouseEventHandler = (event) => {
    event.stopPropagation();
  };

  const durationText = useMemo(() => {
    const seconds =
      typeof durationMs === "number" &&
      Number.isFinite(durationMs) &&
      durationMs >= 0
        ? Math.max(1, Math.ceil(durationMs / 1000))
        : undefined;
    return seconds === undefined
      ? resolveDurationText(durationLabel, streaming)
      : `持续了 ${seconds} 秒`;
  }, [durationMs, durationLabel, streaming]);
  const streamingSummary = useMemo(
    () => (!open && streaming ? resolveStreamingSummary(text) : undefined),
    [open, streaming, text]
  );

  if (!text.trim()) {
    return null;
  }

  if (!isFoldable) {
    return (
      <div className={cn("cute-thinking", className)}>
        <div className="cute-thinking-trigger" aria-hidden>
          <BrainIcon className="cute-thinking-brain size-4 shrink-0" />
          <span
            className={cn(
              "cute-thinking-label",
              streaming && "thinking-shimmer"
            )}
          >
            {label}
          </span>
          {durationText ? (
            <>
              <span className="cute-thinking-dot" aria-hidden>
                ·
              </span>
              <span className="cute-thinking-duration">{durationText}</span>
            </>
          ) : null}
        </div>
        <div className="cute-thinking-indent">
          <pre ref={bodyRef} className="cute-thinking-live">
            {text}
          </pre>
        </div>
      </div>
    );
  }

  return (
    <div
      className={cn("cute-thinking", className)}
      data-open={open ? "true" : "false"}
      data-streaming={streaming ? "true" : "false"}
    >
      <Collapsible open={open} onOpenChange={handleOpenChange}>
        <CollapsibleTrigger asChild>
          <button
            ref={headRef}
            type="button"
            className="cute-thinking-trigger group/thinking"
            onClick={handleTriggerClick}
            aria-expanded={open}
            aria-label={open ? "折叠思考" : "展开思考"}
          >
            <BrainIcon className="cute-thinking-brain size-4 shrink-0" />
            <span
              className={cn(
                "cute-thinking-label",
                streaming && open && "thinking-shimmer"
              )}
            >
              {label}
            </span>
            {durationText ? (
              <>
                <span className="cute-thinking-dot" aria-hidden>
                  ·
                </span>
                <span className="cute-thinking-duration">{durationText}</span>
              </>
            ) : null}
            {streamingSummary ? (
              <span
                className="cute-thinking-summary"
                data-testid="thinking-streaming-summary"
              >
                <span>{streamingSummary}</span>
              </span>
            ) : null}
            {headerExtra ? (
              <span
                className="cute-thinking-extra"
                onClick={(event) => event.stopPropagation()}
                onKeyDown={(event) => event.stopPropagation()}
              >
                {headerExtra}
              </span>
            ) : null}
            <ChevronRightIcon
              className={cn(
                "cute-thinking-chevron cute-tool-row-chevron size-4 shrink-0",
                open ? "rotate-90" : "rotate-0"
              )}
              aria-hidden
            />
          </button>
        </CollapsibleTrigger>

        <CollapsibleContent forceMount={shouldRenderContent ? true : undefined}>
          {shouldRenderContent ? (
            <div className="cute-thinking-indent pt-1">
              <pre
                ref={bodyRef}
                className={cn(
                  "cute-thinking-live",
                  expandedAll && "is-expanded",
                  overflowing && !expandedAll && !streaming && "is-faded"
                )}
                onScroll={handleBodyScroll}
                onWheel={(event) => handleBodyWheel(event.deltaY)}
              >
                {text}
              </pre>
              {overflowing || expandedAll ? (
                <button
                  type="button"
                  className="cute-thinking-expand-all"
                  aria-expanded={expandedAll}
                  onClick={toggleExpandedAll}
                >
                  {expandedAll ? "收起思考" : "展开全部"}
                </button>
              ) : null}
            </div>
          ) : null}
        </CollapsibleContent>
      </Collapsible>
    </div>
  );
});
