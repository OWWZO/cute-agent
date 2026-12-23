import { memo } from "react";
import { Spinner } from "@/components/ui/spinner";
import { ChevronUp } from "lucide-react";

import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";

import { ConversationTimeline } from "./render/ConversationTimeline";
import type { ConversationProjectionView } from "./data/useConversationProjection";
import type {
  ToolCardOpenOptions,
  ToolCardModel,
} from "./render/toolCardModel";
import type { ToolPreviewRef } from "./render/toolPreviewRef";

type SessionPaneProps = {
  sessionId: string;
  projection: ConversationProjectionView;
  emptyHint?: string;
  sessionArtifactFiles?: CHAT.TFile[];
  onChangeFile?: CHAT.OpenFileHandler;
  onOpenToolCard?: (
    model: ToolCardModel,
    options?: ToolCardOpenOptions
  ) => boolean | void;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    model: ToolCardModel
  ) => void;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onUndo?: () => void;
  onOpenWorkspaceFiles?: () => void;
  undoTurnId?: string;
  onReview?: (sessionId: string, requestIds: string[]) => void;
  defaultToolGroupsOpen?: boolean;
};

/**
 * 所有会话入口共用的渲染壳。
 *
 * 入口只决定 `sessionId`，不决定“怎么组装行”。加载态、空态和错误态
 * 也在这里收口，避免每个入口各写一套文案和判定。
 */
export const SessionPane = memo(function SessionPane({
  sessionId,
  projection,
  emptyHint = "这个会话还没有可展示的工作轨迹",
  sessionArtifactFiles,
  onChangeFile,
  onOpenToolCard,
  onOpenAgent,
  onOpenToolDiff,
  onUndo,
  onOpenWorkspaceFiles,
  undoTurnId,
  onReview,
  defaultToolGroupsOpen,
}: SessionPaneProps) {
  if (!sessionId) {
    return <div className="cute-detail-panel-empty">历史轨迹不可用</div>;
  }

  if (!projection.hasRows) {
    if (!projection.ready || projection.connection === "connecting") {
      return <div className="cute-detail-panel-empty">正在加载会话轨迹…</div>;
    }
    if (projection.connection === "reconnecting" || projection.error) {
      return (
        <div className="cute-detail-panel-empty">
          <p>
            {projection.connection === "reconnecting"
              ? "正在重新连接会话轨迹…"
              : `会话轨迹读取失败：${projection.error}`}
          </p>
          <button
            type="button"
            onClick={projection.reload}
            className="mt-2 rounded-full border border-border px-3 py-1 text-ui-sm text-foreground transition-colors hover:bg-hover"
          >
            立即重试
          </button>
        </div>
      );
    }
    return <div className="cute-detail-panel-empty">{emptyHint}</div>;
  }

  const connectionInterrupted =
    projection.connection === "reconnecting" ||
    projection.connection === "error";

  return (
    <div className="flex flex-col">
      {connectionInterrupted ? (
        <div
          className="mb-2 flex flex-wrap items-center gap-2 rounded-lg border border-destructive/30 bg-destructive/5 px-3 py-2"
          data-testid="session-pane-disconnected"
          role="status"
        >
          <span className="min-w-0 flex-1 text-ui-sm text-foreground">
            连接中断，显示的是上次内容，恢复后以服务端快照为准
          </span>
          <button
            type="button"
            onClick={projection.reload}
            className="shrink-0 rounded-full border border-border px-3 py-1 text-ui-sm text-foreground transition-colors hover:bg-hover"
          >
            立即重试
          </button>
        </div>
      ) : null}
      {projection.hasOlder ? (
        <div className="flex justify-center py-1">
          <button
            type="button"
            onClick={projection.loadOlder}
            disabled={projection.loadingOlder}
            className="inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-ui-sm text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground disabled:cursor-wait disabled:opacity-60"
            data-testid="load-older-projection"
          >
            {projection.loadingOlder ? (
              <Spinner className="h-3.5 w-3.5" />
            ) : (
              <ChevronUp className="h-3.5 w-3.5" />
            )}
            <span>
              {projection.loadingOlder ? "加载中..." : "加载更早记录"}
            </span>
          </button>
        </div>
      ) : null}
      <ConversationTimeline
        sessionId={sessionId}
        turns={projection.turns}
        streaming={projection.streaming}
        connectionInterrupted={connectionInterrupted}
        sessionArtifactFiles={sessionArtifactFiles}
        onChangeFile={onChangeFile}
        onOpenToolCard={onOpenToolCard}
        onOpenAgent={onOpenAgent}
        onOpenToolDiff={onOpenToolDiff}
        onUndo={onUndo}
        onOpenWorkspaceFiles={onOpenWorkspaceFiles}
        onLoadTrajectory={projection.loadTurnRows}
        undoTurnId={undoTurnId}
        onReview={onReview}
        defaultToolGroupsOpen={defaultToolGroupsOpen}
      />
    </div>
  );
});
