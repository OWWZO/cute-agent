import {
  memo,
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from "react";
import { X } from "lucide-react";
import { Alert } from "@/components/ui/alert";
import {
  type AgentToolCardModel,
  type ToolCardOpenOptions,
  type ToolCardModel,
} from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";
import {
  formatAgentElapsed,
  resolveAgentPhaseLabel,
  resolveAgentPhaseTone,
} from "./agentProgressGroups";
import { cn } from "@/lib/utils";
import { StatusDot } from "./tools/StatusDot";
import type { OpenToolPreviewHandler } from "./tools/toolPreviewSource";
import SessionComposer from "./SessionComposer";
import {
  type WorkspaceTabScrollSnapshot,
  readWorkspaceTabScroll,
  writeWorkspaceTabScroll,
} from "@/components/ActionView/workspaceTabScrollCache";
import {
  createScrollSnapshot,
  resolveRestoreScrollTop,
} from "@/components/ActionView/workspaceTabScrollRestore";
import {
  type ConversationProjectionView,
  useConversationProjection,
} from "@/conversation/data/useConversationProjection";
import { resyncSessionConnection } from "@/conversation/data/sessionConnection";
import { SessionPane } from "@/conversation/SessionPane";
import { useTurnReplayContext } from "@/conversation/replay/TurnReplayContext";

/**
 * 子会话真实详情面板开关（前端侧，与后端 autobots.agent.subagent-isolated-session 成对）。
 * <p>
 * 默认开启并只消费真实子会话 canonical timeline；显式设为 0 时仅作为短期回滚。
 * 不再回退到第二套合成投影。
 */
export const SUBAGENT_CHILD_SESSION_ENABLED =
  (import.meta.env?.VITE_SUBAGENT_CHILD_SESSION as string | undefined) !== "0";

const SCROLL_ANCHOR_IDLE_MS = 100;
const SCROLL_CORRECTION_WINDOW_MS = 400;
const useIsomorphicLayoutEffect =
  typeof window === "undefined" ? useEffect : useLayoutEffect;

type AgentDetailPanelProps = {
  /** 已由行适配器解析好的 Agent 卡模型。 */
  model: AgentToolCardModel;
  /** 预览身份；只提供 toolCallId / childSessionId，不携带任务字段袋。 */
  previewRef: ToolPreviewRef;
  previewChildSessionId?: string;
  previewChildRequestId?: string;
  previewProjection?: ConversationProjectionView;
  readOnly?: boolean;
  /** 当前面板所属宿主会话；用于判断本面板是否处在回放树内。 */
  hostSessionId?: string;
  /** 打开这张卡的那一轮 run/requestId；回放时用它确认命中的是同一轮。 */
  sourceRequestId?: string;
  /** 当前面板是否真正打开；关闭/后台实例不得订阅子会话轨迹。 */
  panelOpen?: boolean;
  onClose?: () => void;
  /**
   * 作为右侧工作区 tab 内容渲染（而非独占面板）。
   *
   * tab 条本身已经有标题与关闭按钮，所以嵌入态不再画自己的关闭按钮，
   * 避免同一个面板出现两个 X。
   */
  embedded?: boolean;
  /** 从子会话里继续点开一张工具卡。 */
  onOpenTaskCard?: (
    model: ToolCardModel,
    options?: ToolCardOpenOptions
  ) => boolean | void;
  changeFile?: CHAT.OpenFileHandler;
  sessionArtifactFiles?: CHAT.TFile[];
  onOpenToolDiff?: OpenToolPreviewHandler;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    model: ToolCardModel
  ) => void;
  onOpenWorkspaceFiles?: () => void;
  /** ActionView 工作区的阅读现场身份；不传时保持独立面板原行为。 */
  scrollRestoreKey?: string;
  scrollScope?: string;
};

export const AgentDetailPanel = memo(function AgentDetailPanel({
  model,
  previewRef,
  previewChildSessionId,
  previewProjection,
  readOnly = false,
  hostSessionId,
  sourceRequestId,
  panelOpen = true,
  onClose,
  embedded = false,
  onOpenTaskCard,
  onOpenToolDiff,
  onOpenAgent,
  onOpenWorkspaceFiles,
  changeFile,
  sessionArtifactFiles,
  scrollRestoreKey,
  scrollScope,
}: AgentDetailPanelProps) {
  const bodyRef = useRef<HTMLDivElement | null>(null);
  const [initialScrollSnapshot] = useState(() =>
    readWorkspaceTabScroll(scrollScope, scrollRestoreKey)
  );
  const restoredRef = useRef(!initialScrollSnapshot);
  const scrollRafRef = useRef(0);
  const anchorTimerRef = useRef<number | undefined>(undefined);
  const restoreObserverRef = useRef<ResizeObserver | null>(null);
  const restoreObserverTimerRef = useRef<number | undefined>(undefined);
  const lastRestoreScrollTopRef = useRef<number | null>(null);
  const sub = model.presentation.view;
  const { rejectedDispatch, phase, nestedCount } = model.presentation.meta;
  const duration = formatAgentElapsed(sub);
  const phaseLabel = resolveAgentPhaseLabel(phase ?? undefined, sub.status);
  const phaseTone = resolveAgentPhaseTone(phase ?? undefined, sub.status);

  // 子会话真实详情：只有开关开启且父卡确实带 childSessionId 时才订阅。
  // 不能把订阅钉在派发时的 childRequestId 上：孙 Agent 可能在该子会话的后续轮次派发，
  // 钉死会让实时 subagent_start 帧进不来。childRequestId 仍用于身份快照与终态判定。
  const childSessionId = SUBAGENT_CHILD_SESSION_ENABLED
    ? previewChildSessionId || previewRef.childSessionId || sub.childSessionId
    : "";
  const replayContext = useTurnReplayContext();
  const replayHostSessionId = replayContext?.active ? hostSessionId ?? "" : "";
  const replayHostTurnId = replayHostSessionId
    ? replayContext?.turnIds[replayHostSessionId] ?? ""
    : "";
  const replayHostRunIds = replayHostSessionId
    ? replayContext?.turnRunIds[replayHostSessionId] ?? []
    : [];
  // Legacy tabs stored the child's own requestId as sourceRequestId;
  // accept it when it matches the child session's replay turn/run ids,
  // otherwise the panel falls back to the live (already finished) child.
  const replayChildTurnId =
    replayContext?.active && childSessionId
      ? replayContext.turnIds[childSessionId] ?? ""
      : "";
  const replayChildRunIds =
    replayContext?.active && childSessionId
      ? replayContext.turnRunIds[childSessionId] ?? []
      : [];
  const replayHostTurnMatches =
    !sourceRequestId ||
    replayHostTurnId === sourceRequestId ||
    replayHostRunIds.includes(sourceRequestId) ||
    replayChildTurnId === sourceRequestId ||
    replayChildRunIds.includes(sourceRequestId);
  const replayHostActive = Boolean(
    (replayHostTurnId || replayChildTurnId) &&
      replayHostTurnMatches &&
      (replayContext?.projections[replayHostSessionId] ||
        replayContext?.projections[childSessionId] ||
        replayContext?.missingSessionIds.has(childSessionId))
  );
  const replayChildProjection =
    replayHostActive && childSessionId
      ? replayContext?.projections[childSessionId]
      : undefined;
  const replayChildMissing =
    replayHostActive && Boolean(childSessionId) && !replayChildProjection;
  const liveTraceEnabled =
    panelOpen && Boolean(childSessionId) && !replayHostActive && !previewProjection;
  const liveProjection = useConversationProjection(
    childSessionId,
    liveTraceEnabled
  );
  const projection = replayChildProjection ?? previewProjection ?? liveProjection;
  // Opening this panel during replay after the dispatch point: rewind the
  // shared clock to the dispatch moment once per replay instance so the
  // child trajectory streams instead of landing on its final state.
  const replaySeekKeyRef = useRef("");
  useEffect(() => {
    if (!panelOpen || !replayHostActive || !childSessionId) {
      return;
    }
    const key = `${replayContext?.instanceId ?? ""}:${childSessionId}`;
    if (replaySeekKeyRef.current === key) {
      return;
    }
    replaySeekKeyRef.current = key;
    replayContext?.seekToChildStart?.(childSessionId);
  }, [panelOpen, replayHostActive, childSessionId, replayContext]);
  // 身份只有两种真实状态：还在建立（运行中）或账本里确实没有独立会话。
  // “主会话行里找不到卡”不再参与判定，嵌套 tab 因此不会误报。
  const childSessionIdentityPending =
    !childSessionId && sub.status === "running" && !rejectedDispatch;
  const childSessionIdentityMissing =
    !childSessionId && sub.status !== "running" && !rejectedDispatch;
  const childSessionNotCreated = rejectedDispatch;
  const visibleCount = projection.turns.length;
  const handleSubmitted = useCallback(
    () => {
      resyncSessionConnection(childSessionId);
    },
    [childSessionId]
  );

  const handleOpenToolDiff = useCallback(
    (
      card: ToolCardModel,
      fileIndex?: number,
      intent?: "file" | "detail"
    ) => {
      onOpenToolDiff?.(card, fileIndex, intent);
    },
    [onOpenToolDiff]
  );
  const handleOpenAgent = useCallback(
    (
      ref: ToolPreviewRef,
      model: ToolCardModel
    ) => {
      onOpenAgent?.(ref, model);
    },
    [onOpenAgent]
  );
  const handleChangeFile = useCallback(
    (file: CHAT.TFile) => {
      changeFile?.(file);
    },
    [changeFile]
  );

  const rememberScroll = useCallback((includeAnchor = true) => {
    const el = bodyRef.current;
    if (!el || !scrollRestoreKey || !restoredRef.current) {
      return;
    }
    writeWorkspaceTabScroll(
      scrollScope,
      scrollRestoreKey,
      createScrollSnapshot(el, visibleCount, {}, {
        includeAnchor,
        includeProcessState: includeAnchor,
      })
    );
  }, [scrollRestoreKey, scrollScope, visibleCount]);
  const rememberScrollRef = useRef(rememberScroll);
  rememberScrollRef.current = rememberScroll;
  const stopRestoreCorrection = useCallback(() => {
    restoreObserverRef.current?.disconnect();
    restoreObserverRef.current = null;
    if (restoreObserverTimerRef.current !== undefined) {
      window.clearTimeout(restoreObserverTimerRef.current);
      restoreObserverTimerRef.current = undefined;
    }
  }, []);

  const applyRestoreScroll = useCallback(
    (el: HTMLDivElement, snapshot: WorkspaceTabScrollSnapshot) => {
      el.scrollTop = snapshot.atBottom
        ? el.scrollHeight
        : resolveRestoreScrollTop(el, snapshot);
      lastRestoreScrollTopRef.current = el.scrollTop;
    },
    []
  );

  const startRestoreCorrection = useCallback(
    (el: HTMLDivElement, snapshot: WorkspaceTabScrollSnapshot) => {
      stopRestoreCorrection();
      if (typeof ResizeObserver === "undefined") {
        return;
      }
      const observer = new ResizeObserver(() => {
        applyRestoreScroll(el, snapshot);
      });
      const observed = Array.from(el.children);
      if (observed.length) {
        observed.forEach((child) => observer.observe(child));
      } else {
        observer.observe(el);
      }
      restoreObserverRef.current = observer;
      restoreObserverTimerRef.current = window.setTimeout(
        stopRestoreCorrection,
        SCROLL_CORRECTION_WINDOW_MS
      );
    },
    [applyRestoreScroll, stopRestoreCorrection]
  );

  const handleScroll = useCallback(() => {
    if (!scrollRestoreKey || !restoredRef.current) {
      return;
    }
    const el = bodyRef.current;
    if (
      el &&
      restoreObserverRef.current &&
      lastRestoreScrollTopRef.current !== null &&
      Math.abs(el.scrollTop - lastRestoreScrollTopRef.current) > 1
    ) {
      stopRestoreCorrection();
    }
    if (!scrollRafRef.current) {
      scrollRafRef.current = requestAnimationFrame(() => {
        scrollRafRef.current = 0;
        rememberScrollRef.current(false);
      });
    }
    // 已经有一帧待处理时仍要重置空闲计时器，滚动结束后才能补算锚点。
    if (anchorTimerRef.current !== undefined) {
      window.clearTimeout(anchorTimerRef.current);
    }
    anchorTimerRef.current = window.setTimeout(() => {
      anchorTimerRef.current = undefined;
      rememberScrollRef.current();
    }, SCROLL_ANCHOR_IDLE_MS);
  }, [scrollRestoreKey, stopRestoreCorrection]);

  useEffect(() => {
    return () => {
      if (scrollRafRef.current) {
        cancelAnimationFrame(scrollRafRef.current);
        scrollRafRef.current = 0;
      }
      if (anchorTimerRef.current !== undefined) {
        window.clearTimeout(anchorTimerRef.current);
        anchorTimerRef.current = undefined;
      }
      stopRestoreCorrection();
      rememberScroll();
    };
  }, [rememberScroll, stopRestoreCorrection]);

  useIsomorphicLayoutEffect(() => {
    if (
      !scrollRestoreKey ||
      restoredRef.current ||
      !initialScrollSnapshot ||
      projection.turns.length === 0
    ) {
      return;
    }
    const el = bodyRef.current;
    if (!el || el.scrollHeight <= el.clientHeight) {
      if (initialScrollSnapshot?.atBottom) {
        restoredRef.current = true;
      }
      return;
    }
    // 内容已经挂载后再恢复，并且用 layout effect 在下一帧绘制前完成定位。
    applyRestoreScroll(el, initialScrollSnapshot);
    restoredRef.current = true;
    startRestoreCorrection(el, initialScrollSnapshot);
  }, [
    scrollRestoreKey,
    projection.turns.length,
    initialScrollSnapshot,
    applyRestoreScroll,
    startRestoreCorrection,
  ]);

  useEffect(() => {
    const el = bodyRef.current;
    if (!el) return;
    const frame = requestAnimationFrame(() => {
      const atBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 32;
      const saved = readWorkspaceTabScroll(scrollScope, scrollRestoreKey);
      if (atBottom && (!saved || saved.atBottom)) {
        el.scrollTop = el.scrollHeight;
      }
    });
    return () => cancelAnimationFrame(frame);
  }, [
    nestedCount,
    sub.content,
    sub.status,
    sub.liveText,
    projection.rows.length,
    projection.turns.length,
    scrollRestoreKey,
    scrollScope,
  ]);

  return (
    <div className="cute-detail-panel">
      <div className={cn("cute-detail-panel-head", embedded && "pt-3")}>
        <div className="min-w-0 flex-1">
          <div className="text-ui-sm text-text-muted">子智能体</div>
          <div className="truncate text-ui-base font-normal text-text">
            {sub.description || sub.subagentType || "Agent"}
          </div>
          <div className="mt-1 flex min-w-0 flex-wrap items-center gap-2 text-ui-sm text-text-muted">
            <span
              className={cn(
                "cute-agent-phase-badge",
                phaseTone === "running" && "is-running",
                phaseTone === "ok" && "is-ok",
                phaseTone === "error" && "is-error"
              )}
            >
              {phaseTone === "running" ? <StatusDot status="running" /> : null}
              {phaseLabel}
            </span>
            {sub.subagentType ? <span>{sub.subagentType}</span> : null}
            {nestedCount > 0 ? <span>{nestedCount} 次工具调用</span> : null}
            {duration ? <span>{duration}</span> : null}
            {sub.runInBackground ? (
              <span className="rounded border border-line px-1.5 py-0.5 text-ui-xs uppercase tracking-wide">
                后台运行
              </span>
            ) : null}
            {childSessionId ? (
              <span
                className="rounded border border-line px-1.5 py-0.5 text-ui-xs uppercase tracking-wide"
                title={`子会话 ${childSessionId}`}
              >
                独立会话
              </span>
            ) : null}
          </div>
          {(duration || nestedCount > 0 || sub.subagentType) ? (
            <dl className="mt-2 grid grid-cols-3 gap-2 text-ui-sm">
              {sub.subagentType ? (<div className="rounded-lg bg-surface-sunken px-2 py-2"><dt className="text-text-muted">类型</dt><dd className="truncate text-text">{sub.subagentType}</dd></div>) : null}
              {duration ? (<div className="rounded-lg bg-surface-sunken px-2 py-2"><dt className="text-text-muted">执行时长</dt><dd className="text-text tabular-nums">{duration}</dd></div>) : null}
              {nestedCount > 0 ? (<div className="rounded-lg bg-surface-sunken px-2 py-2"><dt className="text-text-muted">工具调用</dt><dd className="text-text tabular-nums">{nestedCount} 次</dd></div>) : null}
            </dl>
          ) : null}
        </div>
        {embedded ? null : (
          <button
            type="button"
            className="flex h-7 w-7 items-center justify-center rounded-full text-text-muted transition-colors hover:bg-surface-sunken hover:text-text"
            aria-label="关闭"
            onClick={onClose}
          >
            <X className="h-4 w-4" />
          </button>
        )}
      </div>
      <div
        ref={bodyRef}
        onScroll={handleScroll}
        className="cute-detail-panel-body px-3 py-2"
      >
        {sub.errorMsg ? (
          <Alert variant="destructive" className="mb-2 rounded-lg border border-danger-soft bg-danger-soft px-3 py-2 text-ui-caption text-danger">
            {sub.errorMsg}
          </Alert>
        ) : null}

        {projection.error && projection.hasRows && sub.status !== "running" ? (
          <Alert variant="warning" className="mb-2 rounded-lg border border-warning-bd bg-warning-soft px-3 py-2 text-ui-caption text-warning">
            子会话读取失败：{projection.error}
          </Alert>
        ) : null}

        {childSessionId && !replayChildMissing ? (
          <SessionPane
            sessionId={childSessionId}
            projection={projection}
            emptyHint={
              replayHostActive
                ? "正在回放子 Agent 轨迹…"
                : sub.status === "running"
                ? "正在读取子会话轨迹…"
                : "该子 Agent 没有可用的独立会话轨迹"
            }
            sessionArtifactFiles={sessionArtifactFiles}
            onChangeFile={handleChangeFile}
            onOpenToolCard={onOpenTaskCard}
            onOpenAgent={handleOpenAgent}
            onOpenToolDiff={handleOpenToolDiff}
            onOpenWorkspaceFiles={onOpenWorkspaceFiles}
            defaultToolGroupsOpen
          />
        ) : null}

        {replayChildMissing ? (
          <div className="cute-detail-panel-empty">
            子会话回放数据不可用
          </div>
        ) : null}

        {SUBAGENT_CHILD_SESSION_ENABLED && childSessionIdentityPending ? (
          <div className="cute-detail-panel-empty">正在建立子会话…</div>
        ) : null}

        {SUBAGENT_CHILD_SESSION_ENABLED && childSessionIdentityMissing ? (
          <div className="cute-detail-panel-empty">历史轨迹不可用</div>
        ) : null}

        {SUBAGENT_CHILD_SESSION_ENABLED && childSessionNotCreated ? (
          <div className="cute-detail-panel-empty">本次派发未创建子会话</div>
        ) : null}

        {!SUBAGENT_CHILD_SESSION_ENABLED ? (
          <div className="cute-detail-panel-empty">子 Agent 详情已关闭</div>
        ) : null}
      </div>

      {/* 输入框必须在滚动区之外：放进 .cute-detail-panel-body 会随内容一起滚走，
          且自动滚到底时会被推到消息上方，看起来像叠在一起。 */}
      {childSessionId && !replayHostActive && !readOnly ? (
        <div className="cute-detail-panel-composer">
          <SessionComposer
            sessionId={childSessionId}
            sessionModel={null}
            source="agent-preview"
            onSubmitted={handleSubmitted}
          />
        </div>
      ) : null}
    </div>
  );
});
