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
    if (projection.connection === "reconnecting") {
      return <div className="cute-detail-panel-empty">正在重新连接会话轨迹…</div>;
    }
    if (projection.error) {
      return (
        <div className="cute-detail-panel-empty">
          会话轨迹读取失败：{projection.error}
        </div>
      );
    }
    return <div className="cute-detail-panel-empty">{emptyHint}</div>;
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
        connectionInterrupted={
          projection.connection === "error" ||
          projection.connection === "reconnecting"
        }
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
