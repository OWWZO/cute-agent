import { memo, useCallback, useEffect, useState } from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { RefreshCw } from "lucide-react";
import { SpinningIcon } from "@/components/ui/spinner";

import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";
import SessionComposer from "./SessionComposer";
import { cn } from "@/lib/utils";
import {
  createScrollSnapshot,
  resolveRestoreScrollTop,
} from "@/components/ActionView/workspaceTabScrollRestore";
import {
  readWorkspaceTabScroll,
  writeWorkspaceTabScroll,
} from "@/components/ActionView/workspaceTabScrollCache";
import { useConversationProjection } from "@/conversation/data/useConversationProjection";
import { SessionPane } from "@/conversation/SessionPane";
import type {
  ToolCardOpenOptions,
  ToolCardModel,
} from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";

type Props = {
  sessionId: string;
  sessionTitle?: string;
  sessionStatus?: string;
  scrollRestoreKey?: string;
  scrollScope?: string;
  onSubmitted?: () => void;
  onOpenToolCard?: (
    model: ToolCardModel,
    options?: ToolCardOpenOptions
  ) => boolean | void;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    model: ToolCardModel
  ) => void;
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
  onOpenToolCard,
  onOpenAgent,
  onOpenToolDiff,
  onOpenWorkspaceFiles,
}: Props) {
  const projection = useConversationProjection(sessionId, Boolean(sessionId));
  const [initialScrollSnapshot] = useState(() =>
    readWorkspaceTabScroll(scrollScope, scrollRestoreKey)
  );
  const turnCount = projection.turns.length;

  const reloadProjection = projection.reload;
  const handleSubmitted = useCallback(() => {
    reloadProjection();
    onSubmitted?.();
  }, [onSubmitted, reloadProjection]);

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
      createScrollSnapshot(node, turnCount, {}, { includeProcessState: false })
    );
  }, [scrollRestoreKey, scrollScope, turnCount]);

  useEffect(() => () => rememberScroll(), [rememberScroll]);

  useEffect(() => {
    if (!scrollRestoreKey || !initialScrollSnapshot || !turnCount) {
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
  }, [initialScrollSnapshot, turnCount, scrollRestoreKey]);

  const statusLabel = sessionStatus
    ? String(sessionStatus).toLowerCase()
    : projection.streaming
      ? "running"
      : projection.state?.status
        ? String(projection.state.status).toLowerCase()
        : "";

  return (
    <div className="cute-detail-panel">
      <div className={cn("cute-detail-panel-head", "pt-3")}>
        <div className="min-w-0 flex-1">
          <div className="text-ui-sm text-text-muted">会话轨迹</div>
          <div className="truncate text-ui-base font-normal text-text">
            {sessionTitle || "主会话"}
          </div>
          <div className="mt-1 flex min-w-0 flex-wrap items-center gap-2 text-ui-sm text-text-muted">
            {statusLabel ? (
              <span className="rounded border border-line px-1.5 py-0.5 text-ui-xs">
                {statusLabel}
              </span>
            ) : null}
            <SimpleTooltip label={`会话 ${sessionId}`}>
              <span className="rounded border border-line px-1.5 py-0.5 text-ui-xs">
                session
              </span>
            </SimpleTooltip>
          </div>
        </div>
        <SimpleTooltip label="刷新会话轨迹">
        <button
          type="button"
          className="flex size-7 items-center justify-center rounded-full text-text-muted transition-colors hover:bg-surface-sunken hover:text-text"
          aria-label="刷新会话轨迹"
          onClick={() => projection.reload()}
        >
          <SpinningIcon spinning={projection.connection === "connecting"}>
            <RefreshCw className="size-4" />
          </SpinningIcon>
        </button>
        </SimpleTooltip>
      </div>

      <div
        ref={(node) => {
          if (node && scrollRestoreKey) {
            node.dataset.sessionPreviewScroll = scrollRestoreKey;
          }
        }}
        onScroll={rememberScroll}
        className="cute-detail-panel-body px-3 py-2"
      >
        <SessionPane
          sessionId={sessionId}
          projection={projection}
          onOpenToolCard={onOpenToolCard}
          onOpenAgent={onOpenAgent}
          onOpenToolDiff={onOpenToolDiff}
          onOpenWorkspaceFiles={onOpenWorkspaceFiles}
          defaultToolGroupsOpen
        />
      </div>

      <div className="cute-detail-panel-composer">
        <SessionComposer
          sessionId={sessionId}
          sessionModel={null}
          source="session-preview"
          onSubmitted={handleSubmitted}
        />
      </div>
    </div>
  );
});
