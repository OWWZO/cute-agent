import { useEffect, useRef, useState } from "react";
import { Bot, GitBranch, Minus, Plus } from "lucide-react";

import { Button } from "@/components/ui/button";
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
  type AgentTreeLayoutNode,
} from "./agentTreeLayout";

const MIN_ZOOM = 0.3;
const MAX_ZOOM = 1.6;
const CANVAS_PADDING = 16;

function clamp(value: number, min: number, max: number) {
  return Math.min(max, Math.max(min, value));
}

type AgentTreeNodeProps = {
  item: AgentTreeLayoutNode;
  selected: boolean;
  current: boolean;
  dimmed: boolean;
  onSelect: (session: ConversationSessionItem) => void;
};

function AgentTreeNode({
  item,
  selected,
  current,
  dimmed,
  onSelect,
}: AgentTreeNodeProps) {
  const session = item.node.session;
  const active = isActiveSessionStatus(session.status);
  const isRoot = item.node.depth === 0;
  const tone = sessionStatusTone(session.status);

  return (
    <button
      type="button"
      aria-current={current ? "true" : undefined}
      onClick={() => onSelect(session)}
      title={`${session.title || session.sessionId}\n${session.sessionId}`}
      data-testid="agent-tree-node"
      data-session-id={session.sessionId}
      data-focused={dimmed ? "false" : "true"}
      data-current={current ? "true" : undefined}
      className={cn(
        "absolute flex flex-col justify-center rounded-2xl border px-2.5 text-left",
        "transition-[background-color,border-color,box-shadow,opacity] duration-150",
        "border-[var(--chat-border)] bg-[var(--chat-surface)] shadow-sm",
        "hover:border-[var(--chat-text-muted)] hover:shadow-md",
        isRoot && "bg-white dark:bg-white/[0.08]",
        active &&
          "border-[var(--chat-accent)] shadow-[0_0_0_3px_color-mix(in_srgb,var(--chat-accent)_12%,transparent)]",
        selected &&
          "border-[var(--chat-accent)] ring-2 ring-[var(--chat-accent-soft)]",
        dimmed && "opacity-50 hover:opacity-100 focus-visible:opacity-100"
      )}
      style={{
        left: item.x,
        top: item.y,
        width: AGENT_TREE_NODE_WIDTH,
        height: AGENT_TREE_NODE_HEIGHT,
      }}
    >
      {current ? (
        <span className="absolute -top-2 right-2 rounded-full border border-[var(--chat-accent-soft)] bg-[var(--chat-accent-soft)] px-1.5 py-0.5 text-ui-xs font-medium text-[var(--chat-accent)]">
          当前
        </span>
      ) : null}

      <span className="flex min-w-0 items-center gap-1.5">
        <span
          className={cn(
            "flex size-5 shrink-0 items-center justify-center rounded-full",
            isRoot
              ? "bg-[var(--chat-accent-soft)] text-[var(--chat-accent)]"
              : "bg-[var(--chat-surface-muted)] text-[var(--chat-text-muted)]"
          )}
        >
          {isRoot ? <GitBranch className="size-3" /> : <Bot className="size-3" />}
        </span>
        <span className="min-w-0 flex-1 truncate text-ui-caption font-medium text-[var(--chat-text)]">
          {session.title || session.sessionId}
        </span>
      </span>

      <span className="mt-1 flex min-w-0 items-center gap-1.5 text-ui-xs text-[var(--chat-text-muted)]">
        <span className={cn("inline-flex shrink-0 items-center gap-1", tone.text)}>
          <span className={cn("size-1.5 rounded-full", tone.dot)} />
          {runDisplayStatus(
            session.status,
            session.latestErrorCode,
            session.latestFailureStage
          )}
        </span>
        {session.subAgentType ? (
          <span className="truncate opacity-80">{session.subAgentType}</span>
        ) : null}
      </span>
    </button>
  );
}

export type AgentTreeGraphProps = {
  layout: AgentTreeLayout;
  selectedId?: string;
  currentSessionId?: string;
  focusIds?: Set<string>;
  dimUnfocused?: boolean;
  onSelectSession: (session: ConversationSessionItem) => void;
};

/** 纯图形层：只按坐标画节点和连线，便于单测锁定变暗 / 高亮结果。 */
export function AgentTreeGraph({
  layout,
  selectedId,
  currentSessionId,
  focusIds,
  dimUnfocused = false,
  onSelectSession,
}: AgentTreeGraphProps) {
  return (
    <div
      className="relative"
      style={{ width: layout.width, height: layout.height }}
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
          const bendY = (edge.y1 + edge.y2) / 2;
          return (
            <path
              key={edge.id}
              d={`M ${edge.x1} ${edge.y1} C ${edge.x1} ${bendY}, ${edge.x2} ${bendY}, ${edge.x2} ${edge.y2}`}
              fill="none"
              stroke="var(--chat-border)"
              strokeWidth="1.5"
              strokeLinecap="round"
              strokeOpacity={focused ? 1 : 0.35}
            />
          );
        })}
      </svg>

      {layout.nodes.map((item) => {
        const focused =
          !dimUnfocused || !focusIds || focusIds.has(item.id);
        return (
          <AgentTreeNode
            key={item.id}
            item={item}
            selected={item.id === selectedId}
            current={item.id === currentSessionId}
            dimmed={!focused}
            onSelect={onSelectSession}
          />
        );
      })}
    </div>
  );
}

export type AgentTreeCanvasProps = AgentTreeGraphProps & {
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
  const [autoFit, setAutoFit] = useState(true);
  const [manualZoom, setManualZoom] = useState(1);
  const [viewportWidth, setViewportWidth] = useState(0);
  const viewportRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const element = viewportRef.current;
    if (!element) return;
    const update = () => setViewportWidth(element.clientWidth);
    update();
    const observer = new ResizeObserver(update);
    observer.observe(element);
    return () => observer.disconnect();
  }, [layout]);

  const fitZoom =
    viewportWidth > 0
      ? clamp(
          (viewportWidth - CANVAS_PADDING * 2) / layout.width,
          minFitZoom,
          1
        )
      : 1;
  const zoom = autoFit ? fitZoom : manualZoom;

  useEffect(() => {
    const element = viewportRef.current;
    if (!element) return;
    const frame = requestAnimationFrame(() => {
      const anchor = currentSessionId
        ? layout.nodes.find((item) => item.id === currentSessionId)
        : layout.nodes.find((item) => item.parentId === undefined);
      const anchorCenterX =
        (anchor?.x ?? 0) + AGENT_TREE_NODE_WIDTH / 2;
      const anchorTop = anchor?.y ?? 0;
      element.scrollLeft = Math.max(
        0,
        anchorCenterX * zoom + CANVAS_PADDING - element.clientWidth / 2
      );
      element.scrollTop = Math.max(0, anchorTop * zoom - 24);
    });
    return () => cancelAnimationFrame(frame);
  }, [currentSessionId, layout, viewportWidth, zoom]);

  const changeZoom = (delta: number) => {
    setAutoFit(false);
    setManualZoom(clamp((autoFit ? fitZoom : manualZoom) + delta, MIN_ZOOM, MAX_ZOOM));
  };

  return (
    <div className={cn("relative flex h-full min-h-0 flex-col", className)}>
      <div
        ref={viewportRef}
        className="min-h-0 flex-1 overflow-auto scrollbar-thin bg-[var(--chat-surface-soft)] p-4"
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
            }}
          >
            <AgentTreeGraph {...graphProps} />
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
        <button
          type="button"
          title="适应宽度"
          onClick={() => setAutoFit(true)}
          className="min-w-11 rounded-full px-1 text-ui-xs tabular-nums text-[var(--chat-text-soft)] transition-colors hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
        >
          {Math.round(zoom * 100)}%
        </button>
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
