import { memo } from "react";
import { ChevronUp, LoaderCircle } from "lucide-react";

import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";

import { ConversationTimeline } from "./render/ConversationTimeline";
import type { ConversationProjectionView } from "./data/useConversationProjection";
import type { ToolCardModel } from "./render/toolCardModel";
import type { ToolPreviewRef } from "./render/toolPreviewRef";

type SessionPaneProps = {
  sessionId: string;
  projection: ConversationProjectionView;
  emptyHint?: string;
  sessionArtifactFiles?: CHAT.TFile[];
  onChangeFile?: CHAT.OpenFileHandler;
  onOpenTask?: (task: CHAT.Task, chat: CHAT.SessionTurnSummary) => void;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    chat: CHAT.SessionTurnSummary,
    model: ToolCardModel
  ) => void;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onChangePlan?: () => void;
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
  onOpenTask,
  onOpenAgent,
  onOpenToolDiff,
  onChangePlan,
  onUndo,
  onOpenWorkspaceFiles,
  undoTurnId,
  onReview,
  defaultToolGroupsOpen,
}: SessionPaneProps) {
  if (!sessionId) {
    return <div className="kimi-detail-panel-empty">历史轨迹不可用</div>;
  }

  if (!projection.hasRows) {
    if (!projection.ready || projection.connection === "connecting") {
      return <div className="kimi-detail-panel-empty">正在加载会话轨迹…</div>;
    }
    if (projection.connection === "reconnecting") {
      return <div className="kimi-detail-panel-empty">正在重新连接会话轨迹…</div>;
    }
    if (projection.error) {
      return (
        <div className="kimi-detail-panel-empty">
          会话轨迹读取失败：{projection.error}
        </div>
      );
    }
    return <div className="kimi-detail-panel-empty">{emptyHint}</div>;
  }

  return (
    <div className="flex flex-col">
      {projection.hasOlder ? (
        <div className="flex justify-center py-1">
          <button
            type="button"
            onClick={projection.loadOlder}
            disabled={projection.loadingOlder}
            className="inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-ui-sm text-foreground-subtlest transition-colors hover:bg-hover hover:text-foreground disabled:cursor-wait disabled:opacity-60"
            data-testid="load-older-projection"
          >
            {projection.loadingOlder ? (
              <LoaderCircle className="h-3.5 w-3.5 animate-spin" />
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
        sessionArtifactFiles={sessionArtifactFiles}
        onChangeFile={onChangeFile}
        onOpenTask={onOpenTask}
        onOpenAgent={onOpenAgent}
        onOpenToolDiff={onOpenToolDiff}
        onChangePlan={onChangePlan}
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
