import { useEffect, useMemo, useRef, useState } from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { Bot, GitBranch, Minus, Plus } from "lucide-react";

import { Button } from "@/components/ui/button";
import {
  subscribeAgentMessageSent,
  type AgentMessageSentDetail,
} from "@/events/sessionEvents";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { DURATION, EASE_OUT_CSS } from "@/lib/motion";
import { cn } from "@/lib/utils";
import type { ConversationSessionItem } from "@/services/agentConversation";
import {
  isActiveSessionStatus,
  runDisplayStatus,
  sessionStatusTone,
} from "@/utils/sessionStatus";

import {
  AGENT_TREE_NODE_HEIGHT,
  AGENT_TREE_NODE_WIDTH,
  type AgentTreeLayout,
  type AgentTreeLayoutEdge,
  type AgentTreeLayoutNode,
} from "./agentTreeLayout";
import {
  agentTreeEdgePath,
  agentTreeSemanticLevel,
  completedChildCounts,
  diffAgentTreeLayout,
  resolveMessageTargetId,
  type AgentTreeSemanticLevel,
} from "./agentTreeMotion";

const MIN_ZOOM = 0.3;
const MAX_ZOOM = 1.6;
const CANVAS_PADDING = 16;
/** 光点/脉冲沿贝塞尔走完的时长（秒）；只表现发送与回传方向，不暗示送达确认。 */
const PULSE_SECONDS = 0.9;
const ENTER_STAGGER_MS = 60;
/** 消息事件先于树刷新到达时，目标节点补齐前的等待上限。 */
const PENDING_MESSAGE_MS = 6000;

/**
 * 双 rAF 后回调（等初始帧落定再切终态触发 transition）。
 * 两层 id 都保存：只存外层时，内层已排队后关树/重布局无法取消，
 * 陈旧回调会提前 settle 新一轮入场（5.2）。返回的取消函数两层都撤。
 */
export function scheduleDoubleFrame(
  callback: () => void,
  requestFrame: (cb: () => void) => number = (cb) => requestAnimationFrame(cb),
  cancelFrame: (id: number) => void = (id) => cancelAnimationFrame(id)
): () => void {
  let cancelled = false;
  let innerId: number | undefined;
  const outerId = requestFrame(() => {
    if (cancelled) return;
    innerId = requestFrame(() => {
      if (!cancelled) callback();
    });
  });
  return () => {
    cancelled = true;
    cancelFrame(outerId);
    if (innerId !== undefined) cancelFrame(innerId);
  };
}
function clamp(value: number, min: number, max: number) {
  return Math.min(max, Math.max(min, value));
}

export type AgentTreePulse = {
  key: string;
  fromId: string;
  toId: string;
  kind: "message" | "completion";
};

type AgentTreeNodeProps = {
  item: AgentTreeLayoutNode;
  selected: boolean;
  current: boolean;
  dimmed: boolean;
  level: AgentTreeSemanticLevel;
  /** 已完成直接子节点数（真实状态计数），>0 才显示徽标。 */
  completedChildren: number;
  /** 刚有子节点完成回传，徽标短暂强调。 */
  completionFlash: boolean;
  /** 分裂进入：从父节点中心出发的初始偏移与错峰延迟。 */
  enterFrom?: { dx: number; dy: number; delayMs: number };
  /** 增量布局 FLIP：既有节点从旧坐标滑到新坐标，不跳位。 */
  flipFrom?: { dx: number; dy: number };
  reducedMotion: boolean;
  onSelect: (session: ConversationSessionItem) => void;
};

function AgentTreeNode({
  item,
  selected,
  current,
  dimmed,
  level,
  completedChildren,
  completionFlash,
  enterFrom,
  flipFrom,
  reducedMotion,
  onSelect,
}: AgentTreeNodeProps) {
  const session = item.node.session;
  const active = isActiveSessionStatus(session.status);
  const isRoot = item.node.depth === 0;
  const tone = sessionStatusTone(session.status);
  const statusLabel = runDisplayStatus(
    session.status,
    session.latestErrorCode,
    session.latestFailureStage
  );

  const animateIn = !reducedMotion && Boolean(enterFrom || flipFrom);
  const [settled, setSettled] = useState(!animateIn);
  useEffect(() => {
    if (!animateIn) {
      setSettled(true);
      return;
    }
    setSettled(false);
    return scheduleDoubleFrame(() => setSettled(true));
    // 只在进入/移位身份变化时重播；坐标本身变化不重复触发。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [animateIn, enterFrom?.dx, enterFrom?.dy, flipFrom?.dx, flipFrom?.dy]);

  const initialTransform = enterFrom
    ? `translate(${enterFrom.dx}px, ${enterFrom.dy}px) scale(0.55)`
    : flipFrom
      ? `translate(${-flipFrom.dx}px, ${-flipFrom.dy}px)`
      : undefined;

  const commonProps = {
    type: "button" as const,
    "aria-current": current ? ("true" as const) : undefined,
    onClick: () => onSelect(session),
    title: `${session.title || session.sessionId}\n${statusLabel}\n${session.sessionId}`,
    "data-testid": "agent-tree-node",
    "data-session-id": session.sessionId,
    "data-focused": dimmed ? "false" : "true",
    "data-current": current ? "true" : undefined,
    "data-level": level,
    "data-entered": enterFrom ? "true" : undefined,
  };

  const motionStyle = {
    transform: settled ? undefined : initialTransform,
    opacity: settled ? undefined : enterFrom ? 0 : undefined,
    transition: animateIn
      ? `transform ${DURATION.panel}s ${EASE_OUT_CSS} ${enterFrom?.delayMs ?? 0}ms, opacity ${DURATION.base}s ease-out ${enterFrom?.delayMs ?? 0}ms`
      : undefined,
  };

  if (level === "dot") {
    // 圆点拓扑：只留状态色与拓扑位置，标题/状态在 title 与无障碍名里。
    return (
      <button
        {...commonProps}
        aria-label={`${session.title || session.sessionId}，${statusLabel}`}
        className={cn(
          "absolute flex items-center justify-center rounded-full border shadow-sm",
          "border-chat-border bg-chat-surface",
          active && "border-chat-accent",
          selected &&
            "border-chat-accent shadow-[0_0_0_3px_color-mix(in_srgb,var(--apple-accent)_18%,transparent)]",
          dimmed && "opacity-50 hover:opacity-100 focus-visible:opacity-100"
        )}
        style={{
          left: item.x + AGENT_TREE_NODE_WIDTH / 2 - 14,
          top: item.y + AGENT_TREE_NODE_HEIGHT / 2 - 14,
          width: 28,
          height: 28,
          ...motionStyle,
        }}
      >
        <span className={cn("size-2.5 rounded-full", tone.dot)} />
        {completedChildren > 0 ? (
          <span
            data-testid="agent-tree-completed-count"
            className="absolute -top-1.5 -right-1.5 flex min-w-4 items-center justify-center rounded-full bg-[var(--apple-status-success-text)] px-1 text-ui-xs font-normal text-white"
          >
            {completedChildren}
          </span>
        ) : null}
      </button>
    );
  }

  return (
    <button
      {...commonProps}
      className={cn(
        "absolute flex flex-col justify-center rounded-xl border px-2.5 text-left",
        "transition-[background-color,border-color,box-shadow] duration-[var(--duration-feedback)]",
        "border-chat-border bg-chat-surface shadow-sm",
        "hover:border-chat-text-muted hover:shadow-md",
        isRoot && "bg-white dark:bg-white/[0.08]",
        active &&
          "border-chat-accent shadow-[0_0_0_3px_color-mix(in_srgb,var(--apple-accent)_12%,transparent)]",
        selected && "border-chat-accent ring-2 ring-chat-accent-soft",
        dimmed && "opacity-50 hover:opacity-100 focus-visible:opacity-100"
      )}
      style={{
        left: item.x,
        top: item.y,
        width: AGENT_TREE_NODE_WIDTH,
        height: AGENT_TREE_NODE_HEIGHT,
        ...motionStyle,
      }}
    >
      {current && level === "full" ? (
        <span className="absolute -top-2 right-2 rounded-full border border-chat-accent-soft bg-chat-accent-soft px-1.5 py-0.5 text-ui-xs font-normal text-chat-accent">
          当前
        </span>
      ) : null}
      {completedChildren > 0 ? (
        <SimpleTooltip label={`已完成回传的子 Agent：${completedChildren}`}>
        <span
          data-testid="agent-tree-completed-count"
          className={cn(
            "absolute -top-2 left-2 rounded-full px-1.5 py-0.5 text-ui-xs font-normal tabular-nums text-white transition-transform duration-[var(--duration-feedback)]",
            "bg-[var(--apple-status-success-text)]",
            completionFlash && !reducedMotion && "scale-125"
          )}
        >
          ✓ {completedChildren}
        </span>
        </SimpleTooltip>
      ) : null}

      <span className="flex min-w-0 items-center gap-1.5">
        <span
          className={cn(
            "flex size-5 shrink-0 items-center justify-center rounded-full",
            isRoot
              ? "bg-chat-accent-soft text-chat-accent"
              : "bg-chat-surface-muted text-chat-text-muted"
          )}
        >
          {isRoot ? <GitBranch className="size-3" /> : <Bot className="size-3" />}
        </span>
        <span className="min-w-0 flex-1 truncate text-ui-caption font-normal text-chat-text">
          {session.title || session.sessionId}
        </span>
        {level === "compact" ? (
          <span className={cn("size-1.5 shrink-0 rounded-full", tone.dot)} />
        ) : null}
      </span>

      {level === "full" ? (
        <span className="mt-1 flex min-w-0 items-center gap-1.5 text-ui-sm text-chat-text-soft">
          <span className={cn("inline-flex shrink-0 items-center gap-1", tone.text)}>
            <span className={cn("size-1.5 rounded-full", tone.dot)} />
            {statusLabel}
          </span>
          {session.subAgentType ? (
            <span className="truncate opacity-80">{session.subAgentType}</span>
          ) : null}
        </span>
      ) : (
        <span className={cn("mt-0.5 truncate text-ui-sm", tone.text)}>
          {statusLabel}
        </span>
      )}
    </button>
  );
}

function AgentTreeEdgeView({
  edge,
  focused,
  entering,
  enterDelayMs,
  reducedMotion,
}: {
  edge: AgentTreeLayoutEdge;
  focused: boolean;
  entering: boolean;
  enterDelayMs: number;
  reducedMotion: boolean;
}) {
  const drawIn = entering && !reducedMotion;
  const [drawn, setDrawn] = useState(!drawIn);
  useEffect(() => {
    if (!drawIn) {
      setDrawn(true);
      return;
    }
    setDrawn(false);
    return scheduleDoubleFrame(() => setDrawn(true));
  }, [drawIn, edge.id]);

  return (
    <path
      d={agentTreeEdgePath(edge)}
      fill="none"
      stroke="var(--apple-separator)"
      strokeWidth="1.5"
      strokeLinecap="round"
      strokeOpacity={focused ? 1 : 0.35}
      pathLength={drawIn ? 1 : undefined}
      strokeDasharray={drawIn ? 1 : undefined}
      style={
        drawIn
          ? {
              strokeDashoffset: drawn ? 0 : 1,
              transition: `stroke-dashoffset ${DURATION.panel}s ${EASE_OUT_CSS} ${enterDelayMs}ms`,
            }
          : undefined
      }
    />
  );
}

/**
 * 沿父子贝塞尔的光点 + 尾迹。message 为发送方向（父→子，只确认已发送），
 * completion 为结果回传方向（子→父，绿色）。SMIL 驱动，不占 JS 帧循环。
 */
function AgentTreePulseView({
  pulse,
  edge,
}: {
  pulse: AgentTreePulse;
  edge: AgentTreeLayoutEdge;
}) {
  const reverse = pulse.kind === "completion";
  const path = agentTreeEdgePath(edge, reverse);
  const color =
    pulse.kind === "completion"
      ? "var(--apple-status-success-text)"
      : "var(--apple-accent)";
  return (
    <g data-testid={`agent-tree-pulse-${pulse.kind}`} data-from={pulse.fromId} data-to={pulse.toId}>
      {/* 尾迹：一段沿路径滑动的短描边 */}
      <path
        d={path}
        fill="none"
        stroke={color}
        strokeWidth="2.5"
        strokeLinecap="round"
        strokeOpacity="0.45"
        pathLength={1}
        strokeDasharray="0.18 0.82"
        strokeDashoffset="0.18"
      >
        <animate
          attributeName="stroke-dashoffset"
          from="0.18"
          to="-0.82"
          dur={`${PULSE_SECONDS}s`}
          fill="freeze"
        />
      </path>
      <circle r="4" fill={color}>
        <animateMotion dur={`${PULSE_SECONDS}s`} fill="freeze" path={path} />
        <animate
          attributeName="opacity"
          values="0;1;1;0"
          keyTimes="0;0.12;0.85;1"
          dur={`${PULSE_SECONDS}s`}
          fill="freeze"
        />
      </circle>
    </g>
  );
}

export type AgentTreeGraphProps = {
  layout: AgentTreeLayout;
  selectedId?: string;
  currentSessionId?: string;
  focusIds?: Set<string>;
  dimUnfocused?: boolean;
  /** 语义缩放档位；缺省全信息（纯图形层单测/静态渲染）。 */
  level?: AgentTreeSemanticLevel;
  /** 本批分裂进入的节点：id → 错峰序号。 */
  enteredStagger?: ReadonlyMap<string, number>;
  /** 既有节点 FLIP 位移差。 */
  moved?: ReadonlyMap<string, { dx: number; dy: number }>;
  pulses?: AgentTreePulse[];
  /** 刚收到完成回传的父节点（徽标强调）。 */
  completionFlashIds?: ReadonlySet<string>;
  reducedMotion?: boolean;
  onSelectSession: (session: ConversationSessionItem) => void;
};

/** 纯图形层：只按坐标画节点和连线，便于单测锁定变暗 / 高亮 / 语义档位。 */
export function AgentTreeGraph({
  layout,
  selectedId,
  currentSessionId,
  focusIds,
  dimUnfocused = false,
  level = "full",
  enteredStagger,
  moved,
  pulses = [],
  completionFlashIds,
  reducedMotion = false,
  onSelectSession,
}: AgentTreeGraphProps) {
  const byId = useMemo(
    () => new Map(layout.nodes.map((item) => [item.id, item])),
    [layout]
  );
  const edgeByPair = useMemo(
    () =>
      new Map(layout.edges.map((edge) => [`${edge.from}->${edge.to}`, edge])),
    [layout]
  );
  const completedCounts = useMemo(
    () => completedChildCounts(layout),
    [layout]
  );

  return (
    <div
      className="relative"
      style={{ width: layout.width, height: layout.height }}
      data-level={level}
    >
      <svg
        aria-hidden
        className="pointer-events-none absolute inset-0 overflow-visible"
        width={layout.width}
        height={layout.height}
      >
        {layout.edges.map((edge) => {
          const focused =
            !dimUnfocused ||
            !focusIds ||
            (focusIds.has(edge.from) && focusIds.has(edge.to));
          const stagger = enteredStagger?.get(edge.to);
          return (
            <AgentTreeEdgeView
              key={edge.id}
              edge={edge}
              focused={focused}
              entering={stagger !== undefined}
              enterDelayMs={(stagger ?? 0) * ENTER_STAGGER_MS}
              reducedMotion={reducedMotion}
            />
          );
        })}
        {pulses.map((pulse) => {
          const edge =
            edgeByPair.get(`${pulse.fromId}->${pulse.toId}`) ??
            edgeByPair.get(`${pulse.toId}->${pulse.fromId}`);
          if (!edge) return null;
          return <AgentTreePulseView key={pulse.key} pulse={pulse} edge={edge} />;
        })}
      </svg>

      {layout.nodes.map((item) => {
        const focused =
          !dimUnfocused || !focusIds || focusIds.has(item.id);
        const stagger = enteredStagger?.get(item.id);
        const parent = item.parentId ? byId.get(item.parentId) : undefined;
        const enterFrom =
          stagger !== undefined && parent
            ? {
                dx:
                  parent.x +
                  AGENT_TREE_NODE_WIDTH / 2 -
                  (item.x + AGENT_TREE_NODE_WIDTH / 2),
                dy:
                  parent.y +
                  AGENT_TREE_NODE_HEIGHT / 2 -
                  (item.y + AGENT_TREE_NODE_HEIGHT / 2),
                delayMs: stagger * ENTER_STAGGER_MS,
              }
            : undefined;
        return (
          <AgentTreeNode
            key={item.id}
            item={item}
            selected={item.id === selectedId}
            current={item.id === currentSessionId}
            dimmed={!focused}
            level={level}
            completedChildren={completedCounts.get(item.id) ?? 0}
            completionFlash={completionFlashIds?.has(item.id) ?? false}
            enterFrom={enterFrom}
            flipFrom={stagger === undefined ? moved?.get(item.id) : undefined}
            reducedMotion={reducedMotion}
            onSelect={onSelectSession}
          />
        );
      })}
    </div>
  );
}

export type AgentTreeCanvasProps = Omit<
  AgentTreeGraphProps,
  "level" | "enteredStagger" | "moved" | "pulses" | "completionFlashIds" | "reducedMotion"
> & {
  /** 自动适应宽度时的最小缩放；低于它就让画布横向滚动。 */
  minFitZoom?: number;
  className?: string;
};

export function AgentTreeCanvas({
  minFitZoom = 0.8,
  className,
  ...graphProps
}: AgentTreeCanvasProps) {
  const { layout, currentSessionId } = graphProps;
  const reducedMotion = usePrefersReducedMotion();
  const [autoFit, setAutoFit] = useState(true);
  const [manualZoom, setManualZoom] = useState(1);
  const [viewportWidth, setViewportWidth] = useState(0);
  const viewportRef = useRef<HTMLDivElement>(null);

  const [enteredStagger, setEnteredStagger] = useState<ReadonlyMap<string, number>>(
    () => new Map()
  );
  const [moved, setMoved] = useState<ReadonlyMap<string, { dx: number; dy: number }>>(
    () => new Map()
  );
  const [pulses, setPulses] = useState<AgentTreePulse[]>([]);
  const [completionFlashIds, setCompletionFlashIds] = useState<ReadonlySet<string>>(
    () => new Set()
  );
  const previousLayoutRef = useRef<AgentTreeLayout | null>(null);
  const layoutRef = useRef(layout);
  layoutRef.current = layout;
  const pendingMessagesRef = useRef<
    Array<{ detail: AgentMessageSentDetail; expiresAt: number }>
  >([]);
  const seenMessageRowsRef = useRef<Set<string>>(new Set());
  const timersRef = useRef<Set<number>>(new Set());

  const schedule = (fn: () => void, ms: number) => {
    const timer = window.setTimeout(() => {
      timersRef.current.delete(timer);
      fn();
    }, ms);
    timersRef.current.add(timer);
  };

  useEffect(() => {
    const timers = timersRef.current;
    return () => {
      timers.forEach((timer) => window.clearTimeout(timer));
      timers.clear();
    };
  }, []);

  const pushPulse = (pulse: AgentTreePulse) => {
    setPulses((current) => [...current.slice(-11), pulse]);
    schedule(() => {
      setPulses((current) => current.filter((item) => item.key !== pulse.key));
    }, PULSE_SECONDS * 1000 + 120);
  };

  // 布局增量 diff：新节点分裂进入、完成回传脉冲、既有节点 FLIP 滑行。
  // 首帧 previous 为空，diff 为空——打开面板不假装整棵树刚分裂。
  useEffect(() => {
    const previous = previousLayoutRef.current;
    previousLayoutRef.current = layout;
    if (reducedMotion) return;
    const diff = diffAgentTreeLayout(previous, layout);
    if (diff.entered.length > 0) {
      const stagger = new Map(
        diff.entered.map((item) => [item.id, item.staggerIndex])
      );
      setEnteredStagger(stagger);
      const clearAfter =
        DURATION.panel * 1000 + 8 * ENTER_STAGGER_MS + 160;
      schedule(() => setEnteredStagger(new Map()), clearAfter);
    }
    if (diff.moved.size > 0) {
      setMoved(diff.moved);
      schedule(() => setMoved(new Map()), DURATION.panel * 1000 + 160);
    }
    if (diff.completed.length > 0) {
      const flash = new Set(diff.completed.map((item) => item.parentId));
      // 脉冲在计数徽标更新的同时沿子→父路径回传；徽标数字本身来自真实状态。
      schedule(() => {
        diff.completed.forEach((item) =>
          pushPulse({
            key: `completion:${item.id}:${Date.now()}`,
            fromId: item.id,
            toId: item.parentId,
            kind: "completion",
          })
        );
        setCompletionFlashIds(flash);
        schedule(() => setCompletionFlashIds(new Set()), 900);
      }, 60);
    }
    // 目标节点刚补齐时，兑现等待中的真实发送事件。
    if (pendingMessagesRef.current.length > 0) {
      const now = Date.now();
      const nodeIds = new Set(layout.nodes.map((item) => item.id));
      const stillPending: typeof pendingMessagesRef.current = [];
      for (const pending of pendingMessagesRef.current) {
        if (pending.expiresAt < now) continue;
        const targetId = resolveMessageTargetId(
          pending.detail.toAgentId,
          nodeIds
        );
        if (
          targetId &&
          nodeIds.has(pending.detail.fromSessionId) &&
          layout.edges.some(
            (edge) =>
              edge.from === pending.detail.fromSessionId && edge.to === targetId
          )
        ) {
          pushPulse({
            key: `message:${pending.detail.rowId}`,
            fromId: pending.detail.fromSessionId,
            toId: targetId,
            kind: "message",
          });
        } else {
          stillPending.push(pending);
        }
      }
      pendingMessagesRef.current = stillPending;
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [layout, reducedMotion]);

  // send_message 真实发送事件 → 沿父子贝塞尔的光点。目标不在树里时先等
  // 树刷新补齐（上限 PENDING_MESSAGE_MS），超时丢弃，不错指、不补造。
  useEffect(() => {
    if (reducedMotion) return;
    return subscribeAgentMessageSent((detail) => {
      if (seenMessageRowsRef.current.has(detail.rowId)) return;
      seenMessageRowsRef.current.add(detail.rowId);
      const current = layoutRef.current;
      const nodeIds = new Set(current.nodes.map((item) => item.id));
      const targetId = resolveMessageTargetId(detail.toAgentId, nodeIds);
      if (
        targetId &&
        nodeIds.has(detail.fromSessionId) &&
        current.edges.some(
          (edge) => edge.from === detail.fromSessionId && edge.to === targetId
        )
      ) {
        pushPulse({
          key: `message:${detail.rowId}`,
          fromId: detail.fromSessionId,
          toId: targetId,
          kind: "message",
        });
      } else {
        pendingMessagesRef.current = [
          ...pendingMessagesRef.current.slice(-7),
          { detail, expiresAt: Date.now() + PENDING_MESSAGE_MS },
        ];
      }
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [reducedMotion]);

  useEffect(() => {
    const element = viewportRef.current;
    if (!element) return;
    const update = () => setViewportWidth(element.clientWidth);
    update();
    const observer = new ResizeObserver(update);
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  const fitZoom =
    viewportWidth > 0
      ? clamp(
          (viewportWidth - CANVAS_PADDING * 2) / layout.width,
          minFitZoom,
          1
        )
      : 1;
  const zoom = autoFit ? fitZoom : manualZoom;
  const level = agentTreeSemanticLevel(zoom);

  // 只在首次挂载/切换当前会话时锚定根节点；增量布局与缩放不抢滚动位置，
  // 否则新节点一进来画面就跳。
  const anchoredForRef = useRef<string | undefined>(undefined);
  useEffect(() => {
    const element = viewportRef.current;
    if (!element || viewportWidth === 0) return;
    const anchorKey = currentSessionId ?? "__root__";
    if (anchoredForRef.current === anchorKey) return;
    anchoredForRef.current = anchorKey;
    const frame = requestAnimationFrame(() => {
      const anchor = layoutRef.current.nodes.find(
        (item) => item.parentId === undefined
      );
      const anchorCenterX = (anchor?.x ?? 0) + AGENT_TREE_NODE_WIDTH / 2;
      const anchorTop = anchor?.y ?? 0;
      element.scrollLeft = Math.max(
        0,
        anchorCenterX * zoom + CANVAS_PADDING - element.clientWidth / 2
      );
      element.scrollTop = Math.max(0, anchorTop * zoom - 24);
    });
    return () => cancelAnimationFrame(frame);
  }, [currentSessionId, viewportWidth, zoom]);

  const changeZoom = (delta: number) => {
    setAutoFit(false);
    setManualZoom(clamp((autoFit ? fitZoom : manualZoom) + delta, MIN_ZOOM, MAX_ZOOM));
  };

  return (
    <div className={cn("relative flex h-full min-h-0 flex-col", className)}>
      <div
        ref={viewportRef}
        className="min-h-0 flex-1 overflow-auto scrollbar-thin bg-chat-surface-soft p-4"
      >
        <div
          className="mx-auto"
          style={{
            width: layout.width * zoom,
            height: layout.height * zoom,
          }}
        >
          <div
            style={{
              width: layout.width,
              height: layout.height,
              transform: `scale(${zoom})`,
              transformOrigin: "top left",
              transition: reducedMotion
                ? undefined
                : `transform ${DURATION.base}s ${EASE_OUT_CSS}`,
            }}
          >
            <AgentTreeGraph
              {...graphProps}
              level={level}
              enteredStagger={enteredStagger}
              moved={moved}
              pulses={pulses}
              completionFlashIds={completionFlashIds}
              reducedMotion={reducedMotion}
            />
          </div>
        </div>
      </div>

      <div className="absolute right-3 bottom-3 flex items-center gap-0.5 rounded-full border border-black/[0.06] bg-white/80 p-0.5 shadow-sm backdrop-blur-xl dark:border-white/10 dark:bg-white/[0.08]">
        <Button
          variant="ghost"
          size="icon-xs"
          aria-label="缩小"
          className="rounded-full"
          onClick={() => changeZoom(-0.1)}
          disabled={zoom <= MIN_ZOOM}
        >
          <Minus />
        </Button>
        <SimpleTooltip label="适应宽度">
          <button
            type="button"
            aria-label="适应宽度"
            onClick={() => setAutoFit(true)}
            className="min-w-11 rounded-full px-1 text-ui-sm tabular-nums text-chat-text-soft transition-colors hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
          >
            {Math.round(zoom * 100)}%
          </button>
        </SimpleTooltip>
        <Button
          variant="ghost"
          size="icon-xs"
          aria-label="放大"
          className="rounded-full"
          onClick={() => changeZoom(0.1)}
          disabled={zoom >= MAX_ZOOM}
        >
          <Plus />
        </Button>
      </div>
    </div>
  );
}
