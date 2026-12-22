import { memo } from "react";

import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";

import { ConversationTurnView } from "./ConversationTurnView";
import type { TurnRenderUnit } from "./buildTurnRenderUnits";
import type { ToolCardOpenOptions, ToolCardModel } from "./toolCardModel";
import type { ToolPreviewRef } from "./toolPreviewRef";

type ConversationTimelineProps = {
  sessionId: string;
  turns: TurnRenderUnit[];
  streaming?: boolean;
  connectionInterrupted?: boolean;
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
  /** summary 首屏之后，展开某一轮时补完整执行轨迹。 */
  onLoadTrajectory?: (turnId: string) => Promise<unknown> | void;
  /** 只有该轮显示撤销；通常传最后一轮。 */
  undoTurnId?: string;
  onReview?: (sessionId: string, requestIds: string[]) => void;
  defaultToolGroupsOpen?: boolean;
};

/**
 * 会话执行轨迹：只消费服务端行，按轮次边界渲染。
 *
 * 这里没有旧派生链，也不从
 * 另一条流补事实。视觉上仍复用 `Dialogue/` 的叶子组件。
 */
export const ConversationTimeline = memo(function ConversationTimeline({
  sessionId,
  turns,
  streaming = false,
  connectionInterrupted = false,
  sessionArtifactFiles,
  onChangeFile,
  onOpenToolCard,
  onOpenAgent,
  onOpenToolDiff,
  onUndo,
  onOpenWorkspaceFiles,
  onLoadTrajectory,
  undoTurnId,
  onReview,
  defaultToolGroupsOpen,
}: ConversationTimelineProps) {
  return (
    <div className="flex flex-col">
      {turns.map((unit) => (
        <ConversationTurnView
          key={unit.key}
          unit={unit}
          sessionId={sessionId}
          streaming={streaming}
          connectionInterrupted={connectionInterrupted}
          sessionArtifactFiles={sessionArtifactFiles}
          onChangeFile={onChangeFile}
          onOpenToolCard={onOpenToolCard}
          onOpenAgent={onOpenAgent}
          onOpenToolDiff={onOpenToolDiff}
          onUndo={onUndo && unit.turnId === undoTurnId ? onUndo : undefined}
          onReview={onReview}
          onOpenWorkspaceFiles={onOpenWorkspaceFiles}
          onLoadTrajectory={onLoadTrajectory}
          defaultToolGroupsOpen={defaultToolGroupsOpen}
        />
      ))}
    </div>
  );
});
