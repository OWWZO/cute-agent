import { memo, useCallback, useEffect, useState } from "react";
import { RefreshCw } from "lucide-react";

import { useSessionTimelineView } from "@/hooks/useSessionTimelineView";
import Dialogue from "@/components/Dialogue";
import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";
import SessionComposer, { type SessionSubmission } from "./SessionComposer";
import { cn } from "@/lib/utils";
import {
  createScrollSnapshot,
  resolveRestoreScrollTop,
} from "@/components/ActionView/workspaceTabScrollRestore";
import {
  readWorkspaceTabScroll,
  writeWorkspaceTabScroll,
} from "@/components/ActionView/workspaceTabScrollCache";

type Props = {
  sessionId: string;
  sessionTitle?: string;
  sessionStatus?: string;
  scrollRestoreKey?: string;
  scrollScope?: string;
  onSubmitted?: () => void;
  onOpenAgent?: (task: CHAT.Task, chat: CHAT.ChatItem) => void;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onOpenWorkspaceFiles?: () => void;
};

export const SessionTimelinePreview = memo(function SessionTimelinePreview({
  sessionId,
  sessionTitle,
  sessionStatus,
  scrollRestoreKey,
  scrollScope,
  onSubmitted,
  onOpenAgent,
  onOpenToolDiff,
  onOpenWorkspaceFiles,
}: Props) {
  const timeline = useSessionTimelineView(sessionId, Boolean(sessionId));
  const reloadTimeline = timeline.reload;
  const observeRun = timeline.observeRun;
  const [initialScrollSnapshot] = useState(() =>
    readWorkspaceTabScroll(scrollScope, scrollRestoreKey)
  );
  const setPendingRun = timeline.setPendingRun;

  const turns = timeline.turns;

  const handleSubmitted = useCallback((submitted: SessionSubmission) => {
    if (submitted.kind === "guidance") {
      setPendingRun(null);
      reloadTimeline(submitted.activeRequestId);
      if (submitted.activeRequestId) {
        observeRun(submitted.activeRequestId);
      }
      onSubmitted?.();
      return;
    }
    setPendingRun(submitted);
    reloadTimeline(submitted.requestId);
    onSubmitted?.();
  }, [observeRun, onSubmitted, reloadTimeline]);

  const rememberScroll = useCallback(() => {
    if (!scrollRestoreKey) {
      return;
    }
    const node = document.querySelector<HTMLElement>(
      `[data-session-preview-scroll="${scrollRestoreKey}"]`
    );
    if (!node) {
      return;
    }
    writeWorkspaceTabScroll(
      scrollScope,
      scrollRestoreKey,
      createScrollSnapshot(node, turns.length, {}, { includeProcessState: false })
    );
  }, [scrollRestoreKey, scrollScope, turns.length]);

  useEffect(() => () => rememberScroll(), [rememberScroll]);

  useEffect(() => {
    if (!scrollRestoreKey || !initialScrollSnapshot || !turns.length) {
      return;
    }
    const node = document.querySelector<HTMLElement>(
      `[data-session-preview-scroll="${scrollRestoreKey}"]`
    );
    if (!node) {
      return;
    }
    node.scrollTop = initialScrollSnapshot.atBottom
      ? node.scrollHeight
      : resolveRestoreScrollTop(node, initialScrollSnapshot);
  }, [initialScrollSnapshot, turns.length, scrollRestoreKey]);

  const statusLabel = sessionStatus
    ? String(sessionStatus).toLowerCase()
    : timeline.history?.status
      ? String(timeline.history.status).toLowerCase()
      : "";

  return (
    <div className="kimi-detail-panel">
      <div className={cn("kimi-detail-panel-head", "pt-3")}>
        <div className="min-w-0 flex-1">
          <div className="text-ui-sm text-[var(--color-text-faint)]">会话轨迹</div>
          <div className="truncate text-ui-base font-medium text-[var(--color-text)]">
            {sessionTitle || timeline.history?.title || "主会话"}
          </div>
          <div className="mt-1 flex min-w-0 flex-wrap items-center gap-2 text-ui-sm text-[var(--color-text-muted)]">
            {statusLabel ? (
              <span className="rounded border border-[var(--color-line)] px-1.5 py-0.5 text-ui-xs">
                {statusLabel}
              </span>
            ) : null}
            <span
              className="rounded border border-[var(--color-line)] px-1.5 py-0.5 text-ui-xs"
              title={`会话 ${sessionId}`}
            >
              session
            </span>
          </div>
        </div>
        <button
          type="button"
          className="flex size-7 items-center justify-center rounded-full text-[var(--color-text-muted)] transition-colors hover:bg-[var(--color-surface-sunken)] hover:text-[var(--color-text)]"
          aria-label="刷新会话轨迹"
          title="刷新会话轨迹"
          onClick={() => timeline.reload()}
        >
          <RefreshCw className={cn("size-4", timeline.loading && "animate-spin")} />
        </button>
      </div>

      <div
        ref={(node) => {
          if (node && scrollRestoreKey) {
            node.dataset.sessionPreviewScroll = scrollRestoreKey;
          }
        }}
        onScroll={rememberScroll}
        className="kimi-detail-panel-body px-3 py-2"
      >
        {timeline.error ? (
          <div className="kimi-detail-panel-empty">会话轨迹读取失败：{timeline.error}</div>
        ) : null}

        {!timeline.ready ? (
          <div className="kimi-detail-panel-empty">正在加载会话轨迹…</div>
        ) : null}

        {timeline.history?.hasMore && timeline.history?.nextCursor ? (
          <button
            type="button"
            className="self-center rounded-full px-3 py-1.5 text-ui-xs text-[var(--color-text-subtle)] transition-colors hover:bg-[var(--color-surface-sunken)] hover:text-[var(--color-text)]"
            onClick={() => void timeline.loadMore?.()}
            disabled={timeline.loadingMore}
          >
            {timeline.loadingMore ? "加载中..." : "加载更早记录"}
          </button>
        ) : null}

        {turns.map((turn) => (
          <Dialogue
            key={turn.key}
            chat={turn.chat}
            isClusterMode={false}
            onOpenAgent={onOpenAgent}
            onOpenToolDiff={onOpenToolDiff}
            onOpenWorkspaceFiles={onOpenWorkspaceFiles}
            onRequestReplay={timeline.loadRun}
            replayLoading={timeline.loading || timeline.loadingMore}
          />
        ))}

        {timeline.ready && !turns.length && !timeline.error ? (
          <div className="kimi-detail-panel-empty">这个会话还没有可展示的工作轨迹</div>
        ) : null}
      </div>

      <div className="kimi-detail-panel-composer">
        <SessionComposer
          sessionId={sessionId}
          sessionModel={timeline.history?.model ?? null}
          source="session-preview"
          onSubmitted={handleSubmitted}
        />
      </div>
    </div>
  );
});
