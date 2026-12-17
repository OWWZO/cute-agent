import { memo, useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  BotIcon,
  GitBranchIcon,
  Minimize2Icon,
  PanelRightIcon,
} from "lucide-react";
import { cn } from "@/lib/utils";
import {
  collectSubAgentRoster,
  mergeSubAgentProjection,
  type SubAgentProjection,
  type SubAgentRosterItem,
} from "@/utils/chat/subAgentRoster";
import {
  resolveSubAgentTimingLabel,
  useNowTicker,
  type AgentsPanelVariant,
} from "./subAgentsModel";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import {
  toolPreviewRefFromModel,
  type ToolPreviewRef,
} from "@/conversation/render/toolPreviewRef";
import { rosterItemToAgentCardModel } from "./rosterAgentModel";

/** 视口 ≥1280px 才允许 auto 展开（与 ZCode `@min-[1280px]/conversation` 同阈值） */
function useIsWideViewport(): boolean {
  const [isWide, setIsWide] = useState(() =>
    typeof window === "undefined"
      ? true
      : window.matchMedia("(min-width: 1280px)").matches
  );
  useEffect(() => {
    const mql = window.matchMedia("(min-width: 1280px)");
    const onChange = (event: MediaQueryListEvent) => setIsWide(event.matches);
    mql.addEventListener("change", onChange);
    return () => mql.removeEventListener("change", onChange);
  }, []);
  return isWide;
}

function AgentRow({
  item,
  now,
  onOpen,
}: {
  item: SubAgentRosterItem;
  now: number;
  onOpen: (item: SubAgentRosterItem) => void;
}) {
  const running = item.state === "run";
  const failed = item.state === "fail";
  const stopped = item.state === "stopped";
  const elapsedLabel = resolveSubAgentTimingLabel(item, now);

  return (
    <button
      type="button"
      className="flex w-full items-start gap-2 rounded-lg px-2.5 py-2 text-left transition-colors hover:bg-hover"
      onClick={() => onOpen(item)}
      data-testid="sub-agent-row"
      data-state={item.state}
    >
      <span
        className={cn(
          "mt-0.5 flex size-4 shrink-0 items-center justify-center rounded-full",
          running && "bg-[var(--status-running-bg)]",
          item.state === "done" && "bg-[var(--status-success-bg)]",
          failed && "bg-[var(--status-failed-bg)]",
          stopped && "bg-[var(--status-neutral-bg)]"
        )}
        aria-hidden="true"
      >
        <span
          className={cn(
            "size-1.5 rounded-full",
            running && "bg-[var(--status-running-text)]",
            item.state === "done" && "bg-[var(--status-success-text)]",
            failed && "bg-[var(--status-failed-text)]",
            stopped && "bg-[var(--status-neutral-text)]"
          )}
        />
      </span>
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span
          className={cn(
            "line-clamp-2 text-ui-base leading-5",
            item.state === "done"
              ? "text-[var(--status-success-text)]"
              : failed
                ? "text-[var(--status-failed-text)]"
                : stopped
                  ? "text-foreground-subtle"
                  : "text-foreground"
          )}
        >
          {item.name}
        </span>
        <span className="text-ui-xs leading-4 tabular-nums text-foreground-subtle">
          {elapsedLabel}
        </span>
      </span>
    </button>
  );
}

/**
 * 聊天头部的智能体入口。
 *
 * 胶囊保留运行状态；展开面板后所有子智能体按名册顺序并列展示，
 * 不再把已结束条目藏进页脚。完成态只改颜色，运行中沿用既有计时展示。
 * 新增的会话树按钮直接打开右侧工作区目录，不依赖是否有已结束子 Agent。
 */
const SubAgentsPanel = memo(function SubAgentsPanel({
  turns,
  hostSessionId,
  subagents,
  variant,
  onVariantChange,
  onOpenAgent,
  onOpenDirectory,
  onRetryRoster,
}: {
  /** canonical 轮次：子 Agent 名册的唯一事实来源。 */
  turns?: TurnRenderUnit[];
  /** 名册条目所属宿主会话。 */
  hostSessionId: string;
  subagents?: SubAgentProjection | null;
  variant: AgentsPanelVariant;
  onVariantChange: (variant: AgentsPanelVariant) => void;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    model: ToolCardModel
  ) => void;
  onOpenDirectory?: () => void;
  onRetryRoster?: () => void;
}) {
  const isWide = useIsWideViewport();
  const items = useMemo(
    () =>
      mergeSubAgentProjection(
        collectSubAgentRoster(turns, hostSessionId),
        subagents,
        hostSessionId
      ),
    [hostSessionId, subagents, turns]
  );
  const runningCount = items.filter((item) => item.state === "run").length;
  const now = useNowTicker(runningCount > 0);
  const fallbackStartedAtRef = useRef(new Map<string, number>());
  const resolvedItems = useMemo(
    () =>
      items.map((item) => {
        if (item.startedAtMs != null || item.state !== "run") {
          return item;
        }
        let startedAtMs = fallbackStartedAtRef.current.get(item.id);
        if (startedAtMs == null) {
          startedAtMs = Date.now();
          fallbackStartedAtRef.current.set(item.id, startedAtMs);
        }
        return { ...item, startedAtMs };
      }),
    [items]
  );

  const expanded = variant === "panel" || (variant === "auto" && isWide);
  const countLabel = runningCount > 0 ? `${runningCount} 运行` : `${items.length} 个智能体`;

  const handleOpen = useCallback(
    (item: SubAgentRosterItem) => {
      if (!onOpenAgent) {
        return;
      }
      const model = rosterItemToAgentCardModel(item);
      onOpenAgent(toolPreviewRefFromModel(model), model);
    },
    [onOpenAgent]
  );

  const rootRef = useRef<HTMLDivElement>(null);
  const closePanel = useCallback(() => {
    onVariantChange("mini");
  }, [onVariantChange]);

  useEffect(() => {
    if (!expanded) {
      return;
    }
    const onPointerDown = (event: PointerEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) {
        closePanel();
      }
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        closePanel();
      }
    };
    document.addEventListener("pointerdown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("pointerdown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [closePanel, expanded]);

  const hasRoster = items.length > 0;
  if (!hasRoster && !onOpenDirectory) {
    return null;
  }

  return (
    <div ref={rootRef} className="relative flex items-center gap-1">
      {hasRoster ? (
        <button
          type="button"
          className={cn(
            "flex h-8 items-center gap-1.5 rounded-full px-2.5 text-ui-base font-medium transition-colors hover:bg-hover",
            runningCount > 0 ? "text-foreground" : "text-foreground-subtle"
          )}
          onClick={() => onVariantChange(expanded ? "mini" : "panel")}
          aria-label={`智能体 · ${countLabel}`}
          aria-expanded={expanded}
          data-testid="sub-agents-pill"
        >
          <BotIcon className="size-4 shrink-0" />
          <span className="tabular-nums">{countLabel}</span>
        </button>
      ) : null}

      {onOpenDirectory ? (
        <button
          type="button"
          className="flex h-8 w-8 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
          title="展开会话树"
          aria-label="展开会话树"
          data-testid="sub-agents-tree-button"
          onClick={onOpenDirectory}
        >
          <GitBranchIcon className="size-4" />
        </button>
      ) : null}

      {hasRoster && expanded ? (
        <div
          className="absolute right-0 top-full z-30 mt-2 w-80 max-w-[80vw] overflow-hidden rounded-2xl border border-border bg-popover shadow-md"
          data-testid="sub-agents-panel"
        >
          <div className="flex items-center gap-1.5 px-3.5 pb-1 pt-2.5">
            <span className="min-w-0 flex-1 truncate text-ui-base font-semibold text-foreground-subtle">
              智能体
            </span>
            <span className="shrink-0 text-ui-base font-semibold text-foreground-subtle tabular-nums">
              {countLabel}
            </span>
            <button
              type="button"
              className="flex size-7 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
              aria-label="在右侧打开会话树"
              title="在右侧打开会话树"
              onClick={onOpenDirectory}
            >
              <PanelRightIcon className="size-4" />
            </button>
            <button
              type="button"
              className="flex size-7 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
              aria-label="收起智能体面板"
              onClick={closePanel}
            >
              <Minimize2Icon className="size-4" />
            </button>
          </div>

          <div className="flex max-h-[min(50vh,360px)] flex-col gap-0.5 overflow-y-auto px-1.5 pb-2">
            {subagents?.degraded ? (
              <div
                className="mx-1.5 flex items-center justify-between gap-2 rounded-lg bg-[var(--status-failed-bg)] px-2 py-1.5 text-ui-xs text-[var(--status-failed-text)]"
                data-testid="sub-agents-roster-degraded"
              >
                <span>名册刷新失败，当前显示上次结果</span>
                {onRetryRoster ? (
                  <button
                    type="button"
                    className="shrink-0 underline"
                    onClick={onRetryRoster}
                  >
                    重试
                  </button>
                ) : null}
              </div>
            ) : null}
            {resolvedItems.map((item) => (
              <AgentRow key={item.id} item={item} now={now} onOpen={handleOpen} />
            ))}
          </div>
        </div>
      ) : null}
    </div>
  );
});

export default SubAgentsPanel;
