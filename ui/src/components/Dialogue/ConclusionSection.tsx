import { memo, useMemo } from "react";
import AttachmentList from "@/components/AttachmentList";
import { Message, MessageContent } from "@/components/ai-elements/message";
import { CuteUiMarkdown } from "@/components/cuteui/CuteUiMarkdown";
import { MessageToolbar } from "./MessageToolbar";
import {
  pickFeaturedDeliveryFiles,
  shouldShowWorkspaceFilesEntry,
} from "./contentHelpers";

function ConclusionSectionInner(props: {
  /** 终答正文（已剥离 $$$ 产物段）。 */
  content: string;
  /** 终答是否仍在流式输出。 */
  streaming?: boolean;
  sessionId: string;
  messageId: string;
  /** 修复意图的稳定身份；实时生成与历史回放都使用 runId/requestId。 */
  repairId?: string;
  /** 终答行声明的产物路径（`$$$` 段）。 */
  artifactKeys: string[];
  changeFile?: CHAT.OpenFileHandler;
  sessionArtifactFiles?: CHAT.TFile[];
  onOpenWorkspaceFiles?: () => void;
  onReview?: () => void;
  onReplay?: () => void;
  replayActive?: boolean;
}) {
  const {
  content,
  streaming = false,
  sessionId,
  messageId,
  repairId,
  artifactKeys,
  changeFile,
  sessionArtifactFiles,
  onOpenWorkspaceFiles,
  onReview,
  onReplay,
  replayActive = false,
  } = props;
  const summaryText = content.trim();
  const summary = summaryText || "任务已完成";
  const attachmentFiles = useMemo(
    () => pickFeaturedDeliveryFiles(artifactKeys, sessionArtifactFiles),
    [artifactKeys, sessionArtifactFiles]
  );
  const showWorkspaceFilesEntry = useMemo(
    () =>
      Boolean(onOpenWorkspaceFiles) &&
      shouldShowWorkspaceFilesEntry(
        attachmentFiles,
        artifactKeys,
        sessionArtifactFiles
      ),
    [artifactKeys, attachmentFiles, onOpenWorkspaceFiles, sessionArtifactFiles]
  );

  return (
    <div className="mt-5">
      <Message from="assistant" className="min-w-0 w-full">
        <MessageContent>
          <CuteUiMarkdown
            content={summary}
            streaming={streaming}
            artifactFiles={sessionArtifactFiles}
            className="chat-markdown conclusion-markdown cute-markdown"
            sessionId={sessionId}
            messageId={messageId}
            repairId={repairId}
          />
        </MessageContent>
        {!streaming && (summaryText || onReview || onReplay) ? (
          <MessageToolbar
            response={summaryText}
            alwaysVisible
            onReview={onReview}
            onReplay={onReplay}
            replayActive={replayActive}
          />
        ) : null}
      </Message>
      {/* 终答仍在流式输出时先不露出工作区入口：$$$ 点名边流边解析，
          入口会随解析结果反复显隐。 */}
      {!streaming && attachmentFiles.length > 0 ? (
        <div className="cute-stage-in mt-4 flex items-center gap-2 text-ui-base font-semibold text-foreground">
          <span className="inline-flex size-5 items-center justify-center rounded-full bg-[var(--apple-success)] text-ui-sm text-white" aria-hidden="true">✓</span>
          交付成果
          <span className="font-normal text-foreground-subtle">{attachmentFiles.length} 个文件</span>
        </div>
      ) : null}
      <AttachmentList
        sessionId={sessionId}
        files={attachmentFiles}
        preview={true}
        review={(file) => changeFile?.(file)}
        showWorkspaceFilesEntry={showWorkspaceFilesEntry && !streaming}
        onOpenWorkspaceFiles={onOpenWorkspaceFiles}
      />
    </div>
  );
};

export const ConclusionSection = memo(ConclusionSectionInner);

export default ConclusionSection;
