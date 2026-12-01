import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  PromptInput,
  type PromptInputAttachmentError,
  type PromptInputAttachmentItem,
  PromptInputAttachments,
  PromptInputBody,
  PromptInputTextarea,
} from "@/components/ai-elements/prompt-input";
import { TooltipProvider } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";
import { toast } from "sonner";
import {
  resolveAdjacentPromptPlaceholder,
  type PromptSelectionRequest,
} from "@/utils/suggestedPrompts";
import type { CollaborationMode } from "@/utils/agentMode";
import UploadAttachmentChip from "./UploadAttachmentChip";
import type { ContextMeterView } from "./ContextMeter";
import type { ThinkingEffort } from "./ThinkingToggle";
import { buildSubmitPayload } from "./inputMode";
import { useAttachmentUploads } from "./useAttachmentUploads";
import PromptContextChips from "./PromptContextChips";
import { useComposerPromptContexts } from "@/hooks/useComposerPromptContexts";
import { serializeComposerPromptContexts } from "@/lib/promptContexts";
import ComposerFooter from "./ComposerFooter";
import { shouldShowPlanToggle } from "./composerMode";
import { useComposerModelCatalog } from "./useComposerModelCatalog";

type Props = {
  sessionId: string;
  placeholder: string;
  showBtn: boolean;
  disabled: boolean;
  initialFiles?: File[];
  onInitialFilesConsumed?: () => void;
  /** SSE 推送的上下文占用 */
  contextUsage?: ContextMeterView | null;
  /** Agent 任务进行中时，在发送按钮旁展示轻量运行指示 */
  busy?: boolean;
  /** 任务进行中点击发送区停止本轮 */
  onStop?: () => void;
  /**
   * 任务进行中注入指导（控制面，不开新 run）。
   * 提供后 busy 时仍可输入并发送，走 inject 而非 send。
   */
  onInject?: (text: string) => void | Promise<void>;
  size: string;
  product?: CHAT.Product;
  collaborationMode?: CollaborationMode;
  agentKey?: string | null;
  collaborationLocked?: boolean;
  onCollaborationModeChange?: (mode: CollaborationMode) => void;
  send: (p: CHAT.TInputInfo) => void;
  /** 外部回填（Undo 上一轮 user query） */
  draftMessage?: string | null;
  onDraftConsumed?: () => void;
  /** 当前会话未发送的输入草稿 */
  draftValue?: string;
  onDraftChange?: (value: string) => void;
  /** OpenUI 等外部入口：先回填输入框，再用同一提交链路自动发送 */
  autoSubmitMessage?: { id: number; text: string } | null;
  onAutoSubmitConsumed?: (id: number) => void;
  /** 推荐模板回填后的选区请求，用于直接覆盖占位词 */
  promptSelectionRequest?: PromptSelectionRequest | null;
  /** 后台子智能体数量（输入框徽标，与右上角面板联动） */
  subAgentCount?: number;
  /** 其中仍在运行的数量（徽标 tooltip 用） */
  subAgentRunningCount?: number;
  /** 点击徽标 → 展开右上角智能体面板 */
  onOpenSubAgents?: () => void;
  /** 会话级模型（库值）：打开会话时回填选择框；null 表示库里没有，走 sessionStorage/默认回退 */
  sessionModel?: string | null;
  /** 会话级深度思考开关（库值）；null 表示库里没有 */
  sessionThinking?: boolean | null;
  /** 会话级思考强度（库值）；null 表示库里没有 */
  sessionThinkingEffort?: string | null;
};

/** 对话附件不按扩展名拦截；上传/登记链路对任意文件落盘。空字符串表示原生 file picker 与拖拽都接受全部类型。 */
export const ATTACHMENT_ACCEPT = "";

/** 单条 query 最大字符数（前端硬限制） */
export const MAX_QUERY_CHARS = 8000;

export function shouldHandleComposerEnter(event: {
  key: string;
  shiftKey: boolean;
}): boolean {
  return event.key === "Enter" && !event.shiftKey;
}

const GeneralInput: CuteType.FC<Props> = (props) => {
  const {
    sessionId,
    placeholder,
    showBtn,
    disabled,
    initialFiles,
    onInitialFilesConsumed,
    contextUsage = null,
    busy = false,
    onStop,
    onInject,
    size,
    product,
    collaborationMode = "normal",
    agentKey = null,
    collaborationLocked = false,
    onCollaborationModeChange,
    send,
    draftMessage = null,
    onDraftConsumed,
    draftValue = "",
    onDraftChange,
    autoSubmitMessage = null,
    onAutoSubmitConsumed,
    promptSelectionRequest = null,
    subAgentCount = 0,
    subAgentRunningCount = 0,
    onOpenSubAgents,
    /** 会话级偏好（库值）：打开会话时回填模型选择框，null/undefined 走既有回退链 */
    sessionModel = null,
    sessionThinking = null,
    sessionThinkingEffort = null,
  } = props;

  const [question, setQuestion] = useState(() =>
    draftValue.slice(0, MAX_QUERY_CHARS)
  );
  // 库值为 null（用户从未在这个会话显式选过）时回退到默认；组件按 sessionId 有 key，
  // 切换会话即重新挂载，初始值读到的就是当前会话的库值。
  const [thinking, setThinking] = useState(() => sessionThinking ?? true);
  const [thinkingEffort, setThinkingEffort] = useState<ThinkingEffort>(() =>
    sessionThinkingEffort === "low" ||
    sessionThinkingEffort === "medium" ||
    sessionThinkingEffort === "high"
      ? sessionThinkingEffort
      : "high"
  );
  const [forcePlanMode, setForcePlanMode] = useState(false);
  const tempData = useRef<{ compositing?: boolean }>({});
  const inputShellRef = useRef<HTMLDivElement | null>(null);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const appliedPromptRequestRef = useRef<number | null>(null);
  const appliedAutoSubmitRef = useRef<number | null>(null);
  const submitRef = useRef<(text: string) => void>(() => {});
  const {
    attachmentUploads,
    attachmentOrder,
    clearAttachmentUploads,
    removeAttachmentUpload,
    retryAttachmentUpload,
    addAttachmentUploads,
  } = useAttachmentUploads(sessionId);
  const promptContexts = useComposerPromptContexts(sessionId);
  const {
    models,
    selectedModel,
    handleModelChange,
    currentModelMeta,
    supportsThinking,
  } = useComposerModelCatalog(sessionId, sessionModel);

  const isDataAgent = product?.type === "dataAgent";

  const hasUploadingAttachment = attachmentOrder.some((id) => {
    const status = attachmentUploads[id]?.status;
    return status === "pending" || status === "uploading";
  });
  const hasFailedAttachment = attachmentOrder.some(
    (id) => attachmentUploads[id]?.status === "error"
  );
  const uploadedFiles = attachmentOrder
    .map((id) => attachmentUploads[id]?.uploadedFile)
    .filter((file): file is CHAT.TFile => Boolean(file));
  const canInject =
    Boolean(onInject) &&
    Boolean(question.trim()) &&
    !disabled &&
    busy &&
    !hasUploadingAttachment &&
    !hasFailedAttachment;
  const canSend =
    Boolean(question.trim()) &&
    !disabled &&
    !busy &&
    !hasUploadingAttachment &&
    !hasFailedAttachment;
  const canSubmit = canSend || canInject;
  const showPlanToggle = shouldShowPlanToggle({
    showBtn,
    isDataAgent,
    collaborationMode,
  });

  useEffect(() => {
    const nextDraft = draftValue.slice(0, MAX_QUERY_CHARS);
    setQuestion((previous) => (previous === nextDraft ? previous : nextDraft));
  }, [draftValue]);

  useEffect(() => {
    const request = promptSelectionRequest;
    if (
      !request ||
      appliedPromptRequestRef.current === request.requestId ||
      question !== request.text
    ) {
      return;
    }

    const textarea =
      textareaRef.current ||
      (inputShellRef.current?.querySelector("textarea") as HTMLTextAreaElement | null);
    if (!textarea) {
      return;
    }

    const firstPlaceholder = request.placeholderRanges[0];
    textarea.focus();
    textarea.setSelectionRange(
      firstPlaceholder?.start ?? question.length,
      firstPlaceholder?.end ?? question.length
    );
    appliedPromptRequestRef.current = request.requestId;
  }, [promptSelectionRequest, question]);

  useEffect(() => {
    if (!draftMessage) return;
    const nextDraft = draftMessage.slice(0, MAX_QUERY_CHARS);
    setQuestion(nextDraft);
    onDraftChange?.(nextDraft);
    onDraftConsumed?.();
    requestAnimationFrame(() => {
      textareaRef.current?.focus();
    });
  }, [draftMessage, onDraftChange, onDraftConsumed]);

  const handleAttachmentError = useCallback((error: PromptInputAttachmentError) => {
    if (error.code === "accept") {
      toast.warning("不支持该文件类型");
      return;
    }
    if (error.code === "max_file_size") {
      toast.warning("文件过大，请压缩后再试");
      return;
    }
    if (error.code === "max_files") {
      toast.warning("一次添加的文件过多，部分未加入");
      return;
    }
    if (error.code === "partial") {
      toast.warning("部分文件类型或大小不符合要求，已忽略");
    }
  }, []);

  const handleAttachmentsAdded = useCallback(
    (attachments: PromptInputAttachmentItem[]) => {
      const nextAttachments = attachments.filter(
        (attachment): attachment is PromptInputAttachmentItem & { file: File } =>
          Boolean(attachment.file)
      );
      addAttachmentUploads(
        nextAttachments.map((attachment) => ({
          id: attachment.id,
          file: attachment.file,
        }))
      );
    },
    [addAttachmentUploads]
  );

  const handleQuestionChange = (value: string) => {
    const nextQuestion =
      value.length > MAX_QUERY_CHARS ? value.slice(0, MAX_QUERY_CHARS) : value;
    setQuestion(nextQuestion);
    onDraftChange?.(nextQuestion);
  };

  const handleSubmit = ({ text }: { text: string; files: unknown[] }) => {
    const trimmed = text.trim().slice(0, MAX_QUERY_CHARS);
    if (!trimmed || disabled || hasUploadingAttachment || hasFailedAttachment) return;

    // 预览区上下文（代码评论 / 网页元素 / 选段）拼成 prompt 尾块。
    // **尾块不参与正文的 8000 截断** —— 正文先截断，再拼接（与 ZCode 一致）。
    const messageWithContexts = serializeComposerPromptContexts(trimmed, promptContexts.contexts);

    if (busy && onInject) {
      void Promise.resolve(onInject(messageWithContexts));
      setQuestion("");
      onDraftChange?.("");
      setForcePlanMode(false);
      promptContexts.clear();
      return;
    }
    if (busy) {
      return;
    }

    send(
      buildSubmitPayload({
        question: messageWithContexts,
        collaborationMode,
        agentKey,
        isDataAgent,
        uploadedFiles,
        model: selectedModel || undefined,
        thinking: supportsThinking ? thinking : undefined,
        thinkingEffort: supportsThinking && thinking ? thinkingEffort : undefined,
        forcePlanMode: showPlanToggle && forcePlanMode,
      })
    );

    setQuestion("");
    onDraftChange?.("");
    setForcePlanMode(false);
    clearAttachmentUploads();
    promptContexts.clear();
  };
  submitRef.current = (text) => handleSubmit({ text, files: [] });

  useEffect(() => {
    if (
      !autoSubmitMessage ||
      appliedAutoSubmitRef.current === autoSubmitMessage.id
    ) {
      return;
    }
    appliedAutoSubmitRef.current = autoSubmitMessage.id;
    const text = autoSubmitMessage.text.trim().slice(0, MAX_QUERY_CHARS);
    if (!text) {
      onAutoSubmitConsumed?.(autoSubmitMessage.id);
      return;
    }

    setQuestion(text);
    onDraftChange?.(text);
    const frame = requestAnimationFrame(() => {
      submitRef.current(text);
      onAutoSubmitConsumed?.(autoSubmitMessage.id);
    });
    return () => cancelAnimationFrame(frame);
  }, [autoSubmitMessage, onAutoSubmitConsumed, onDraftChange]);

  const handleKeyDown: React.KeyboardEventHandler<HTMLTextAreaElement> = (event) => {
    if (event.key === "Tab" && promptSelectionRequest?.placeholders.length) {
      const textarea = event.currentTarget;
      const direction: 1 | -1 = event.shiftKey ? -1 : 1;
      const nextPlaceholder = resolveAdjacentPromptPlaceholder(
        question,
        promptSelectionRequest,
        textarea.selectionStart,
        textarea.selectionEnd,
        direction
      );
      if (nextPlaceholder) {
        event.preventDefault();
        textarea.focus();
        textarea.setSelectionRange(nextPlaceholder.start, nextPlaceholder.end);
        return;
      }
    }

    if (!shouldHandleComposerEnter(event)) return;
    if (tempData.current.compositing || event.nativeEvent.isComposing) return;

    if (event.metaKey || event.ctrlKey) {
      event.preventDefault();
      if (question.length >= MAX_QUERY_CHARS) {
        return;
      }
      const textarea = event.currentTarget;
      const { selectionStart, selectionEnd } = textarea;
      const nextValue = (
        question.slice(0, selectionStart) + "\n" + question.slice(selectionEnd)
      ).slice(0, MAX_QUERY_CHARS);
      handleQuestionChange(nextValue);
      requestAnimationFrame(() => {
        const caret = Math.min(selectionStart + 1, nextValue.length);
        textarea.selectionStart = caret;
        textarea.selectionEnd = caret;
        textarea.focus();
      });
      return;
    }

    if (!canSubmit) {
      event.preventDefault();
      return;
    }

    event.preventDefault();
    event.currentTarget.form?.requestSubmit();
  };

  return (
    <TooltipProvider>
      <div className="w-full" ref={inputShellRef}>
        <PromptInput
          accept={ATTACHMENT_ACCEPT}
          className="cute-input-flat w-full"
          convertBlobUrlsOnSubmit={false}
          initialFiles={initialFiles}
          onInitialFilesConsumed={onInitialFilesConsumed}
          multiple={true}
          onAttachmentsAdded={handleAttachmentsAdded}
          onError={handleAttachmentError}
          onSubmit={handleSubmit}
        >
          <PromptInputBody>
            <PromptInputAttachments className="cute-composer-attachments px-1.5 pt-2.5 pb-0">
              {(file) => (
                <UploadAttachmentChip
                  key={file.id}
                  attachment={file}
                  uploadState={attachmentUploads[file.id]}
                  onRemoveAttachment={removeAttachmentUpload}
                  onRetryAttachment={retryAttachmentUpload}
                />
              )}
            </PromptInputAttachments>

            <PromptContextChips
              className="px-1.5 pt-2 pb-0"
              contexts={promptContexts.contexts}
              onRemoveCodeComment={promptContexts.removeCodeComment}
              onRemoveWebElement={promptContexts.removeWebElement}
              onRemoveConversationSelection={promptContexts.removeConversationSelection}
            />

            <PromptInputTextarea
              ref={textareaRef}
              className={cn(
                "cute-composer-textarea px-4 text-ui-lg leading-[1.5] text-foreground placeholder:text-foreground-subtlest placeholder:opacity-100",
                size === "big"
                  ? "cute-composer-textarea-big min-h-[76px] pt-3.5"
                  : "cute-composer-textarea-medium min-h-[54px] pt-3"
              )}
              disabled={disabled}
              maxLength={MAX_QUERY_CHARS}
              onChange={(event) => handleQuestionChange(event.target.value)}
              onCompositionEnd={() => {
                tempData.current.compositing = false;
              }}
              onCompositionStart={() => {
                tempData.current.compositing = true;
              }}
              onKeyDown={handleKeyDown}
              placeholder={placeholder}
              value={question}
            />
            {question.length >= Math.floor(MAX_QUERY_CHARS * 0.8) ? (
              <div
                className={cn(
                  "px-4 pb-1 text-right text-ui-xs tabular-nums",
                  question.length >= MAX_QUERY_CHARS
                    ? "text-destructive"
                    : "text-foreground-subtlest"
                )}
              >
                {question.length}/{MAX_QUERY_CHARS}
              </div>
            ) : null}
          </PromptInputBody>

          <ComposerFooter
            disabled={disabled}
            busy={busy}
            showBtn={showBtn}
            isDataAgent={isDataAgent}
            collaborationMode={collaborationMode}
            collaborationLocked={collaborationLocked}
            onCollaborationModeChange={(nextMode) => {
              onCollaborationModeChange?.(nextMode);
              if (nextMode === "normal") {
                setForcePlanMode(false);
              }
            }}
            forcePlanMode={forcePlanMode}
            onToggleForcePlanMode={() =>
              setForcePlanMode((value) => !value)
            }
            thinking={thinking}
            thinkingEffort={thinkingEffort}
            supportsThinking={supportsThinking}
            onThinkingChange={(on, effort) => {
              setThinking(on);
              setThinkingEffort(effort);
            }}
            models={models}
            selectedModel={selectedModel}
            onModelChange={handleModelChange}
            contextUsage={contextUsage}
            contextWindow={currentModelMeta?.contextWindow}
            canSubmit={canSubmit}
            hasInject={Boolean(onInject)}
            onStop={onStop}
            subAgentCount={subAgentCount}
            subAgentRunningCount={subAgentRunningCount}
            onOpenSubAgents={onOpenSubAgents}
          />
        </PromptInput>
      </div>
    </TooltipProvider>
  );
};

export default GeneralInput;
