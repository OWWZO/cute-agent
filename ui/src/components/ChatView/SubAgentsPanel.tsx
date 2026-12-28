import { memo, useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  BotIcon,
  GitBranchIcon,
  LayoutGridIcon,
  ListIcon,
  Minimize2Icon,
  PanelRightIcon,
  SquareIcon,
} from "lucide-react";
import { toast } from "sonner";
import { Spinner } from "@/components/ui/spinner";
import { cn } from "@/lib/utils";
import {
  Popover,
  PopoverContent,
  PopoverTrigger,
} from "@/components/ui/popover";
import { SimpleTooltip } from "@/components/ui/tooltip";
import {
  collectSubAgentRoster,
  mergeSubAgentProjection,
  type SubAgentProjection,
  type SubAgentRosterItem,
} from "@/utils/chat/subAgentRoster";
import {
  formatSubAgentTokens,
  resolveClusterTotals,
  resolveSubAgentStateLabel,
  resolveSubAgentsCountLabel,
  resolveSubAgentTimingLabel,
  subAgentSummaryFirstLine,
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
  onStop,
  stopping,
}: {
  item: SubAgentRosterItem;
  now: number;
  onOpen: (item: SubAgentRosterItem) => void;
  /** 单独停止这个子 Agent；不传则不显示停止按钮（不造假入口）。 */
  onStop?: (item: SubAgentRosterItem) => void;
  stopping?: boolean;
}) {
  const running = item.state === "run";
  const failed = item.state === "fail";
  const stopped = item.state === "stopped";
  const elapsedLabel = resolveSubAgentTimingLabel(item, now);
  const stateLabel = item.attention
    ? "待处理"
    : resolveSubAgentStateLabel(item.state);
  const summaryLine = subAgentSummaryFirstLine(item.summary);
  const tokenLabel = formatSubAgentTokens(item.totalTokens);
  const detailLine = [stateLabel, summaryLine, elapsedLabel]
    .filter(Boolean)
    .join(" · ");

  return (
    <div
      className="group flex w-full items-start gap-1 rounded-[10px] pr-1 transition-colors hover:bg-hover"
      data-testid="sub-agent-row"
      data-state={item.state}
    >
      <button
        type="button"
        className="flex min-w-0 flex-1 items-start gap-2 px-2.5 py-2 text-left"
        onClick={() => onOpen(item)}
      >
        <span
          className={cn(
            "mt-0.5 flex size-4 shrink-0 items-center justify-center rounded-full transition-[background-color,box-shadow] duration-[var(--duration-base)] ease-out motion-reduce:transition-none",
            running && !item.attention && "bg-status-running-bg",
            item.attention && "bg-warning-soft",
            item.state === "done" && "bg-status-success-bg",
            failed && "bg-status-failed-bg",
            stopped && "bg-status-neutral-bg"
          )}
          aria-hidden="true"
        >
          <span
            className={cn(
              "size-1.5 rounded-full transition-[background-color,box-shadow] duration-[var(--duration-base)] ease-out motion-reduce:transition-none",
              running && !item.attention && "bg-status-running-text shadow-[0_0_0_3px_var(--apple-accent-soft)]",
              item.state === "done" && "shadow-[0_0_0_3px_var(--apple-success-soft)]",
              item.attention && "bg-warning animate-pulse",
              item.state === "done" && "bg-status-success-text",
              failed && "bg-status-failed-text",
              stopped && "bg-status-neutral-text"
            )}
          />
        </span>
        <span className="flex min-w-0 flex-1 flex-col gap-0.5">
          <span
            className={cn(
              "line-clamp-2 text-ui-base leading-5 transition-colors duration-[var(--duration-base)] ease-out motion-reduce:transition-none",
              item.state === "done"
                ? "text-status-success-text"
                : failed
                  ? "text-status-failed-text"
                  : stopped
                    ? "text-foreground-subtle"
                    : "text-foreground"
            )}
          >
            {item.name}
          </span>
          <span className="line-clamp-1 text-ui-sm leading-4 tabular-nums text-foreground-subtle">
            {detailLine}
          </span>
        </span>
        {tokenLabel ? (
          <span className="mt-0.5 shrink-0 text-ui-sm tabular-nums text-foreground-subtle">
            {tokenLabel}
          </span>
        ) : null}
      </button>
      {running && onStop ? (
        <SimpleTooltip label="停止这个子 Agent" side="left">
          <button
            type="button"
            aria-label={`停止子 Agent：${item.name}`}
            disabled={stopping}
            onClick={() => onStop(item)}
            className="mt-1.5 flex size-7 shrink-0 items-center justify-center rounded-md text-foreground-subtle opacity-0 transition-[opacity,color] hover:text-foreground focus-visible:opacity-100 group-hover:opacity-100 disabled:opacity-50 [@media(hover:none)]:opacity-100"
          >
            <span key={stopping ? "stopping" : "stop"} className="cute-icon-swap">
              {stopping ? (
                <Spinner className="size-3.5" />
              ) : (
                <SquareIcon className="size-3.5" />
              )}
            </span>
          </button>
        </SimpleTooltip>
      ) : null}
    </div>
  );
}

/**
 * 集群卡片：一眼看清每个子 Agent 的状态/摘要/耗时/用量，
 * 数据全部来自名册真实字段，耗时随 now 跳动（真实 startedAt 推导）。
 */
function AgentClusterCard({
  item,
  now,
  onOpen,
  onStop,
  stopping,
}: {
  item: SubAgentRosterItem;
  now: number;
  onOpen: (item: SubAgentRosterItem) => void;
  onStop?: (item: SubAgentRosterItem) => void;
  stopping?: boolean;
}) {
  const stateLabel = item.attention
    ? "待处理"
    : resolveSubAgentStateLabel(item.state);
  const summaryLine = subAgentSummaryFirstLine(item.summary);
  const tokenLabel = formatSubAgentTokens(item.totalTokens);
  const elapsedLabel = resolveSubAgentTimingLabel(item, now);
  return (
    <div
      className={cn(
        "flex min-w-0 flex-col gap-1 rounded-[11px] border border-line bg-surface px-2.5 py-2",
        item.attention && "border-warning/50 bg-warning-soft",
        item.state === "fail" && "border-danger/40"
      )}
      data-testid="sub-agent-cluster-card"
      data-state={item.state}
    >
      <div className="flex items-center gap-1.5">
        <span
          aria-hidden="true"
          className={cn(
            "size-1.5 shrink-0 rounded-full transition-[background-color,box-shadow] duration-[var(--duration-base)] ease-out motion-reduce:transition-none",
            item.state === "run" && !item.attention && "bg-status-running-text animate-pulse shadow-[0_0_0_3px_var(--apple-accent-soft)]",
            item.attention && "bg-warning animate-pulse shadow-[0_0_0_3px_var(--apple-warning-soft)]",
            item.state === "done" && "bg-status-success-text shadow-[0_0_0_3px_var(--apple-success-soft)]",
            item.state === "fail" && "bg-status-failed-text",
            item.state === "stopped" && "bg-status-neutral-text"
          )}
        />
        <button
          type="button"
          className="min-w-0 flex-1 truncate text-left text-ui-base text-foreground"
          onClick={() => onOpen(item)}
        >
          {item.name}
        </button>
        {item.state === "run" && onStop ? (
          <button
            type="button"
            aria-label={`停止子 Agent：${item.name}`}
            disabled={stopping}
            onClick={() => onStop(item)}
            className="flex size-6 shrink-0 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground disabled:opacity-50"
          >
            <span key={stopping ? "stopping" : "stop"} className="cute-icon-swap">
              {stopping ? <Spinner className="size-3.5" /> : <SquareIcon className="size-3.5" />}
            </span>
          </button>
        ) : null}
      </div>
      {summaryLine ? (
        <p className="line-clamp-2 text-ui-sm leading-4 text-foreground-subtle">
          {summaryLine}
        </p>
      ) : null}
      <p className="text-ui-sm tabular-nums text-foreground-subtle">
        {[stateLabel, elapsedLabel, tokenLabel].filter(Boolean).join(" · ")}
      </p>
    </div>
  );
}

/**
 * 面板体（标题 + 名册列表）。单独导出是因为 Popover 内容走 Portal，
 * SSR / 单测里渲染不到；面板体本身是纯渲染，可直接断言名册展示。
 */
export function SubAgentsPanelBody({
  items,
  countLabel,
  now,
  degraded,
  onRetryRoster,
  onOpenItem,
  onStopItem,
  stoppingIds,
  onOpenDirectory,
  onClose,
  initialViewMode,
}: {
  items: SubAgentRosterItem[];
  countLabel: string;
  now: number;
  degraded?: boolean;
  onRetryRoster?: () => void;
  onOpenItem: (item: SubAgentRosterItem) => void;
  onStopItem?: (item: SubAgentRosterItem) => void;
  stoppingIds?: ReadonlySet<string>;
  onOpenDirectory?: () => void;
  onClose: () => void;
  /** 初始视图（单测/上层指定）；缺省列表，集群视图由标题栏切换。 */
  initialViewMode?: "list" | "cluster";
}) {
  const [viewMode, setViewMode] = useState<"list" | "cluster">(
    initialViewMode ?? "list"
  );
  const totals = resolveClusterTotals(items);
  const totalTokenLabel = formatSubAgentTokens(totals.totalTokens);
  return (
    <>
      <div className="flex items-center gap-1.5 px-3.5 pb-1 pt-2.5">
        <span className="min-w-0 flex-1 truncate text-ui-base font-semibold text-foreground-subtle">
          智能体
        </span>
        <span
          key={countLabel}
          className="cute-count-pop shrink-0 text-ui-base font-semibold text-foreground-subtle tabular-nums"
        >
          {countLabel}
        </span>
        <SimpleTooltip
          label={viewMode === "cluster" ? "切换为列表视图" : "切换为集群视图"}
          side="bottom"
        >
          <button
            type="button"
            className="flex size-7 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
            aria-label={viewMode === "cluster" ? "切换为列表视图" : "切换为集群视图"}
            aria-pressed={viewMode === "cluster"}
            onClick={() =>
              setViewMode((mode) => (mode === "cluster" ? "list" : "cluster"))
            }
          >
            <span key={viewMode} className="cute-icon-swap">
              {viewMode === "cluster" ? (
                <ListIcon className="size-4" />
              ) : (
                <LayoutGridIcon className="size-4" />
              )}
            </span>
          </button>
        </SimpleTooltip>
        <SimpleTooltip label="在右侧打开会话树" side="bottom">
          <button
            type="button"
            className="flex size-7 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
            aria-label="在右侧打开会话树"
            onClick={onOpenDirectory}
          >
            <PanelRightIcon className="size-4" />
          </button>
        </SimpleTooltip>
        <SimpleTooltip label="收起智能体面板" side="bottom">
          <button
            type="button"
            className="flex size-7 items-center justify-center rounded-md text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
            aria-label="收起智能体面板"
            onClick={onClose}
          >
            <Minimize2Icon className="size-4" />
          </button>
        </SimpleTooltip>
      </div>

      <div className="flex max-h-[min(50vh,360px)] flex-col gap-0.5 overflow-y-auto px-1.5 pb-2">
        {degraded ? (
          <div
            className="mx-1.5 flex items-center justify-between gap-2 rounded-[10px] bg-status-failed-bg px-2 py-1.5 text-ui-sm text-status-failed-text"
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
        {viewMode === "cluster" ? (
          <div data-testid="sub-agents-cluster" className="flex flex-col gap-2 px-1.5 pb-1">
            <div className="flex items-center gap-2 text-ui-sm text-foreground-subtle">
              <span className="flex size-5 items-center justify-center rounded-full bg-chat-surface-muted">
                <BotIcon className="size-3.5" aria-hidden="true" />
              </span>
              <span className="tabular-nums">
                主 Agent 派发 {items.length} 个
                {totalTokenLabel ? ` · 合计 ${totalTokenLabel}` : ""}
              </span>
            </div>
            <div className="grid grid-cols-2 gap-1.5">
              {items.map((item) => (
                <AgentClusterCard
                  key={item.id}
                  item={item}
                  now={now}
                  onOpen={onOpenItem}
                  onStop={onStopItem}
                  stopping={stoppingIds?.has(item.id)}
                />
              ))}
            </div>
          </div>
        ) : (
          items.map((item) => (
            <AgentRow
              key={item.id}
              item={item}
              now={now}
              onOpen={onOpenItem}
              onStop={onStopItem}
              stopping={stoppingIds?.has(item.id)}
            />
          ))
        )}
      </div>
    </>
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
  const countLabel = resolveSubAgentsCountLabel(items);
  const [stoppingIds, setStoppingIds] = useState<ReadonlySet<string>>(
    () => new Set()
  );

  /**
   * 单停：走后端 stop-child（AGENT scope，只取消这一个子 run）。
   * 没有 childSessionId/childRequestId 的条目定位不到子 run，不显示按钮。
   */
  const handleStop = useCallback(
    async (item: SubAgentRosterItem) => {
      if (!hostSessionId || (!item.childSessionId && !item.childRequestId)) {
        return;
      }
      setStoppingIds((previous) => new Set(previous).add(item.id));
      try {
        const { agentRunApi } = await import("@/services/agentRun");
        const data = await agentRunApi.stopChild({
          sessionId: hostSessionId,
          childSessionId: item.childSessionId,
          childRequestId: item.childRequestId,
          agentId: item.backgroundTaskId,
          // 点击时看到的子 run 编号：同会话已换新一轮时服务端回 stale。
          expectedChildRequestId: item.childRequestId,
        });
        if (data?.status === "stale" || data?.status === "noop") {
          toast.info(
            typeof data?.message === "string"
              ? data.message
              : "该子 Agent 已结束"
          );
        } else if (data?.stopped === true) {
          toast.success("已请求停止该子 Agent");
        } else {
          toast.warning(
            typeof data?.message === "string"
              ? data.message
              : "停止失败，该子 Agent 可能已结束"
          );
        }
      } catch (error) {
        toast.error(error instanceof Error ? error.message : "停止失败");
      } finally {
        setStoppingIds((previous) => {
          const next = new Set(previous);
          next.delete(item.id);
          return next;
        });
      }
    },
    [hostSessionId]
  );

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

  const closePanel = useCallback(() => {
    onVariantChange("mini");
  }, [onVariantChange]);

  const hasRoster = items.length > 0;
  if (!hasRoster && !onOpenDirectory) {
    return null;
  }

  return (
    <div className="relative flex items-center gap-1">
      {hasRoster ? (
        <Popover
          open={expanded}
          onOpenChange={(open) => onVariantChange(open ? "panel" : "mini")}
        >
          <PopoverTrigger asChild>
            <button
              type="button"
              className={cn(
                "flex h-8 items-center gap-1.5 rounded-full px-2.5 text-ui-base font-normal transition-colors hover:bg-hover",
                runningCount > 0 ||
                items.some((item) => item.attention || item.state === "fail")
                  ? "text-foreground"
                  : "text-foreground-subtle"
              )}
              aria-label={`智能体 · ${countLabel}`}
              data-testid="sub-agents-pill"
            >
              <BotIcon className="size-4 shrink-0" />
              <span key={countLabel} className="cute-count-pop tabular-nums">{countLabel}</span>
            </button>
          </PopoverTrigger>
          <PopoverContent
            side="bottom"
            align="end"
            sideOffset={8}
            collisionPadding={12}
            aria-label="智能体"
            data-testid="sub-agents-panel"
            className="w-80 max-w-[80vw] gap-0 overflow-hidden p-0"
            onOpenAutoFocus={(event) => {
              // auto 宽屏自动展开不抢焦点；用户点开（panel）才把焦点
              // 交给面板容器，Tab 进条目、Esc 关闭后 Radix 归还胶囊。
              event.preventDefault();
              if (variant === "panel") {
                (event.currentTarget as HTMLElement).focus({
                  preventScroll: true,
                });
              }
            }}
          >
            <SubAgentsPanelBody
              items={resolvedItems}
              countLabel={countLabel}
              now={now}
              degraded={subagents?.degraded}
              onRetryRoster={onRetryRoster}
              onOpenItem={handleOpen}
              onStopItem={
                hostSessionId ? (item) => void handleStop(item) : undefined
              }
              stoppingIds={stoppingIds}
              onOpenDirectory={onOpenDirectory}
              onClose={closePanel}
            />
          </PopoverContent>
        </Popover>
      ) : null}

      {onOpenDirectory ? (
        <SimpleTooltip label="展开会话树" side="bottom">
          <button
            type="button"
            className="flex h-8 w-8 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
            aria-label="展开会话树"
            data-testid="sub-agents-tree-button"
            onClick={onOpenDirectory}
          >
            <GitBranchIcon className="size-4" />
          </button>
        </SimpleTooltip>
      ) : null}
    </div>
  );
});

export default SubAgentsPanel;
