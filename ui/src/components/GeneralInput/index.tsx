import React, {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from "react";
import { InlineError } from "@/components/ui/alert";
import { HeightTransition } from "@/components/ui/height-transition";
import {
  PromptInput,
  type PromptInputAttachmentsHandle,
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
import {
  findFirstFreeSlotRange,
  insertAssetPlaceholders,
  parseAssetPlaceholders,
  removeAssetPlaceholders,
  resolveAssetPlaceholderDeletion,
  resolveAssetKind,
  validateAssetBindings,
} from "./assetTokens";
import PromptContextChips from "./PromptContextChips";
import { useComposerPromptContexts } from "@/hooks/useComposerPromptContexts";
import { serializeComposerPromptContexts } from "@/lib/promptContexts";
import ComposerFooter from "./ComposerFooter";
import { shouldShowPlanToggle } from "./composerMode";
import { useComposerModelCatalog } from "./useComposerModelCatalog";
import {
  createFrameCoalescer,
  DURATION,
  EASE_SPRING_CSS,
} from "@/lib/motion";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";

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
  /** 已点停止、终态未落定：按钮禁用显示「停止中…」，Esc 不重复触发。 */
  stopping?: boolean;
  /**
   * 任务进行中注入指导（控制面，不开新 run）。
   * 提供后 busy 时仍可输入并发送，走 inject 而非 send。
   */
  /**
   * 返回 false/"held" 表示没送达：输入框保留原文，不清空。
   * 返回 true/undefined/"new_run" 视为已接手（new_run 由调用方改走正常发送）。
   */
  onInject?: (
    text: string
  ) => void | boolean | "new_run" | "held" | Promise<void | boolean | "new_run" | "held">;
  size: string;
  product?: CHAT.Product;
  collaborationMode?: CollaborationMode;
  agentKey?: string | null;
  collaborationLocked?: boolean;
  onCollaborationModeChange?: (mode: CollaborationMode) => void;
  send: (p: CHAT.TInputInfo) => void;
  /** 指导已送达后留痕（时间线指导行）。 */
  onGuidanceSent?: (text: string) => void;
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

/**
 * 输入框高度大跳变才播 WAAPI 过渡（动效批6）：粘贴多行 / 发送清空 /
 * 草稿回填这类跨多行变化平滑长高收高；单行增减（打字换行）保持
 * 瞬时跟手，动画只会让光标行慢半拍。40px ≈ 一行半。
 */
export const TEXTAREA_HEIGHT_ANIMATE_MIN_DELTA_PX = 40;

export function shouldAnimateTextareaHeight(input: {
  previousHeight: number;
  nextHeight: number;
  reduceMotion: boolean;
}): boolean {
  return (
    !input.reduceMotion &&
    input.previousHeight > 0 &&
    Math.abs(input.nextHeight - input.previousHeight) >
      TEXTAREA_HEIGHT_ANIMATE_MIN_DELTA_PX
  );
}

export function shouldHandleComposerEnter(event: {
  key: string;
  shiftKey: boolean;
}): boolean {
  return event.key === "Enter" && !event.shiftKey;
}

/** 在光标 / 选区处插入换行，返回新值与插入后光标位置（受长度上限约束）。 */
export function insertComposerNewline(
  value: string,
  selectionStart: number,
  selectionEnd: number,
  maxChars: number = MAX_QUERY_CHARS
): { value: string; caret: number } {
  const start = Math.max(0, Math.min(selectionStart, value.length));
  const end = Math.max(start, Math.min(selectionEnd, value.length));
  const nextValue = (
    value.slice(0, start) + "\n" + value.slice(end)
  ).slice(0, maxChars);
  return { value: nextValue, caret: Math.min(start + 1, nextValue.length) };
}

/** placeholder 随上下文：运行中/计划/集群各说清下一步会发生什么。 */
export function resolveComposerPlaceholder(options: {
  placeholder: string;
  busy: boolean;
  hasInject: boolean;
  forcePlanMode: boolean;
  collaborationMode: string;
}): string {
  if (options.busy) {
    return options.hasInject
      ? "任务进行中，可发送指导…"
      : "任务进行中，等待本轮完成…";
  }
  if (options.forcePlanMode) return "描述任务，Cute 会先给出计划…";
  if (options.collaborationMode === "cluster")
    return "描述任务，集群将协作完成…";
  return options.placeholder;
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
    stopping = false,
    onInject,
    size,
    collaborationMode = "normal",
    agentKey = null,
    collaborationLocked = false,
    onCollaborationModeChange,
    send,
    onGuidanceSent,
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
  const questionRef = useRef(question);
  questionRef.current = question;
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
  /** 发送成功脉冲序号：只在真实 send/inject 后递增，驱动发送键一次 morph。 */
  const [sentPulse, setSentPulse] = useState(0);
  /**
   * busy 时的投递方式：立即指导走 inject；本轮后排队保存在本机
   * （服务端没有强制排队/附件排队接口），本轮结束自动发送。
   */
  const [deliveryMode, setDeliveryMode] = useState<"guide" | "queue">("guide");
  const [queuedMessage, setQueuedMessage] = useState<{
    text: string;
    payload: CHAT.TInputInfo;
    queuedAt: number;
  } | null>(() => {
    try {
      const raw = window.sessionStorage.getItem(
        `cute-queued-message:${sessionId}`
      );
      if (!raw) return null;
      const parsed = JSON.parse(raw) as {
        text?: string;
        payload?: CHAT.TInputInfo;
        queuedAt?: number;
      };
      if (!parsed.text || !parsed.payload?.message) return null;
      if (Date.now() - (parsed.queuedAt || 0) > 30 * 60 * 1000) {
        window.sessionStorage.removeItem(`cute-queued-message:${sessionId}`);
        return null;
      }
      return {
        text: parsed.text,
        payload: parsed.payload,
        queuedAt: parsed.queuedAt || Date.now(),
      };
    } catch {
      return null;
    }
  });
  const prevBusyRef = useRef(busy);
  const clearQueuedMessage = useCallback(() => {
    setQueuedMessage(null);
    try {
      window.sessionStorage.removeItem(`cute-queued-message:${sessionId}`);
    } catch {
      // sessionStorage 不可用时只清内存态。
    }
  }, [sessionId]);
  const tempData = useRef<{ compositing?: boolean }>({});
  const inputShellRef = useRef<HTMLDivElement | null>(null);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const reduceMotion = usePrefersReducedMotion();
  const textareaHeightAnimRef = useRef<Animation | null>(null);
  const textareaAdjustedRef = useRef(false);
  const promptAttachmentsRef = useRef<PromptInputAttachmentsHandle | null>(null);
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
    catalogStatus,
    catalogError,
    retryCatalog,
    selectedModel,
    handleModelChange,
    currentModelMeta,
    supportsThinking,
  } = useComposerModelCatalog(sessionId, sessionModel);

  const applyQuestion = useCallback(
    (nextValue: string) => {
      const bounded =
        nextValue.length > MAX_QUERY_CHARS
          ? nextValue.slice(0, MAX_QUERY_CHARS)
          : nextValue;
      questionRef.current = bounded;
      setQuestion(bounded);
      onDraftChange?.(bounded);
    },
    [onDraftChange]
  );

  const assetBindings = attachmentOrder.map((id) => {
    const state = attachmentUploads[id];
    return {
      id,
      slot: state?.slot,
      kind: state?.kind,
      status: state?.status,
      relativePath: state?.uploadedFile?.relativePath,
    };
  });
  const assetValidation = validateAssetBindings(question, assetBindings);
  const hasAnyAsset =
    assetValidation.occurrences.length > 0 || attachmentOrder.length > 0;
  const hasUploadingAttachment = attachmentOrder.some((id) => {
    const status = attachmentUploads[id]?.status;
    return status === "pending" || status === "uploading";
  });
  const hasFailedAttachment = attachmentOrder.some(
    (id) => attachmentUploads[id]?.status === "error"
  );
  const canInject =
    Boolean(onInject) &&
    Boolean(question.trim()) &&
    !disabled &&
    busy &&
    !hasAnyAsset &&
    !hasUploadingAttachment &&
    !hasFailedAttachment &&
    assetValidation.valid;
  const canSend =
    Boolean(question.trim()) &&
    !disabled &&
    !busy &&
    !hasUploadingAttachment &&
    !hasFailedAttachment &&
    assetValidation.valid;
  const effectiveDeliveryMode: "guide" | "queue" = hasAnyAsset
    ? "queue"
    : deliveryMode;
  const canQueue =
    busy &&
    Boolean(question.trim()) &&
    !disabled &&
    !hasUploadingAttachment &&
    !hasFailedAttachment &&
    assetValidation.valid &&
    !queuedMessage;
  const canSubmit =
    canSend || (effectiveDeliveryMode === "queue" ? canQueue : canInject);
  const submitBlockMessage = assetValidation.issues[0]?.message || null;
  // 发送钮禁用原因：tooltip 直接说清卡在哪，不让用户对着灰按钮猜。
  const submitBlockReason = canSubmit
    ? null
    : submitBlockMessage ||
      (disabled
        ? "当前不可发送"
        : hasUploadingAttachment
          ? "附件上传中，上传完成后可发送"
          : hasFailedAttachment
            ? "有附件上传失败，移除或重试后可发送"
            : !question.trim()
              ? "输入内容后可发送"
              : busy
                ? "任务进行中"
                : null);
  const showPlanToggle = shouldShowPlanToggle({
    showBtn,
    collaborationMode,
  });

  useEffect(() => {
    const wasBusy = prevBusyRef.current;
    prevBusyRef.current = busy;
    if (wasBusy && !busy && queuedMessage) {
      const payload = queuedMessage.payload;
      clearQueuedMessage();
      send(payload);
      toast.success("排队消息已发送");
    }
  }, [busy, clearQueuedMessage, queuedMessage, send]);

  useEffect(() => {
    const nextDraft = draftValue.slice(0, MAX_QUERY_CHARS);
    questionRef.current = nextDraft;
    setQuestion((previous) => (previous === nextDraft ? previous : nextDraft));
  }, [draftValue]);

  // 输入栏随内容增高（Shift+Enter 换行 / 粘贴多行都算）：field-sizing
  // 之外再显式量 scrollHeight 兜底，封顶 25vh 后内部滚动。CSS 的
  // min-height 决定空输入高度，这里只写 height 不动 min-height。
  const adjustTextareaHeight = useCallback(() => {
    const textarea = textareaRef.current;
    if (!textarea) return;
    // 先量当前呈现高度（含 WAAPI 进行中的中间值），再取消旧动画
    // 同步落新高度 —— 同一帧内完成，打字接管不闪跳。
    const previousHeight = textarea.getBoundingClientRect().height;
    textareaHeightAnimRef.current?.cancel();
    textareaHeightAnimRef.current = null;
    textarea.style.height = "auto";
    const cap = Math.max(54, Math.floor(window.innerHeight * 0.25));
    // scrollHeight 只读一次：写完 height 再读会多一次强制布局。
    const contentHeight = textarea.scrollHeight;
    const nextHeight = Math.min(contentHeight, cap);
    textarea.style.height = `${nextHeight}px`;
    textarea.style.overflowY = contentHeight > cap ? "auto" : "hidden";
    const isFirstAdjust = !textareaAdjustedRef.current;
    textareaAdjustedRef.current = true;
    if (
      isFirstAdjust ||
      typeof textarea.animate !== "function" ||
      !shouldAnimateTextareaHeight({
        previousHeight,
        nextHeight,
        reduceMotion,
      })
    ) {
      return;
    }
    const animation = textarea.animate(
      [{ height: `${previousHeight}px` }, { height: `${nextHeight}px` }],
      {
        duration: DURATION.dropdown * 1000,
        easing: EASE_SPRING_CSS,
      }
    );
    textareaHeightAnimRef.current = animation;
    animation.onfinish = () => {
      if (textareaHeightAnimRef.current === animation) {
        textareaHeightAnimRef.current = null;
      }
    };
  }, [reduceMotion]);
  useLayoutEffect(() => {
    adjustTextareaHeight();
  }, [adjustTextareaHeight, question, size]);
  useEffect(() => {
    // resize 高频连发（拖窗口边）：frame coalescer 合并到每帧一次，
    // 不逐事件量 scrollHeight 强制布局。
    const coalescer = createFrameCoalescer<void>(() =>
      adjustTextareaHeight()
    );
    const onResize = () => coalescer.schedule(undefined);
    window.addEventListener("resize", onResize);
    return () => {
      window.removeEventListener("resize", onResize);
      coalescer.cancel();
    };
  }, [adjustTextareaHeight]);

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
    applyQuestion(nextDraft);
    onDraftConsumed?.();
    requestAnimationFrame(() => {
      textareaRef.current?.focus();
    });
  }, [applyQuestion, draftMessage, onDraftConsumed]);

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
      if (!nextAttachments.length) {
        return;
      }

      const currentQuestion = questionRef.current;
      const textarea = textareaRef.current;
      const selectionStart = Math.min(
        textarea?.selectionStart ?? currentQuestion.length,
        currentQuestion.length
      );
      const selectionEnd = Math.min(
        Math.max(selectionStart, textarea?.selectionEnd ?? currentQuestion.length),
        currentQuestion.length
      );
      const kinds = nextAttachments.map((attachment) =>
        resolveAssetKind(attachment.file)
      );
      const occupiedSlots = new Set<number>([
        ...Object.values(attachmentUploads)
          .map((state) => state.slot)
          .filter((slot): slot is number => slot !== undefined),
        ...parseAssetPlaceholders(currentQuestion).map((item) => item.slot),
      ]);
      const firstSlot = findFirstFreeSlotRange(occupiedSlots, kinds.length);
      const inserted = insertAssetPlaceholders(
        currentQuestion,
        selectionStart,
        selectionEnd,
        firstSlot,
        kinds
      );
      if (inserted.text.length > MAX_QUERY_CHARS) {
        toast.warning("正文已达长度上限，无法插入附件占位符");
        const ids = nextAttachments.map((attachment) => attachment.id);
        requestAnimationFrame(() => {
          ids.forEach((id) => promptAttachmentsRef.current?.remove(id));
        });
        return;
      }

      applyQuestion(inserted.text);
      requestAnimationFrame(() => {
        const target = textareaRef.current;
        if (!target) {
          return;
        }
        target.focus();
        const caret = Math.min(inserted.caret, inserted.text.length);
        target.setSelectionRange(caret, caret);
      });
      addAttachmentUploads(
        nextAttachments.map((attachment, index) => ({
          id: attachment.id,
          file: attachment.file,
          slot: firstSlot + index,
          kind: kinds[index],
        }))
      );
    },
    [addAttachmentUploads, applyQuestion, attachmentUploads]
  );

  const handleQuestionChange = useCallback(
    (value: string) => {
      const nextQuestion =
        value.length > MAX_QUERY_CHARS ? value.slice(0, MAX_QUERY_CHARS) : value;
      const activeSlots = new Set(
        parseAssetPlaceholders(nextQuestion).map((item) => item.slot)
      );
      const removedIds = attachmentOrder.filter((id) => {
        const slot = attachmentUploads[id]?.slot;
        return slot === undefined || !activeSlots.has(slot);
      });
      removedIds.forEach((id) => {
        removeAttachmentUpload(id);
        promptAttachmentsRef.current?.remove(id);
      });
      applyQuestion(nextQuestion);
    },
    [
      applyQuestion,
      attachmentOrder,
      attachmentUploads,
      removeAttachmentUpload,
    ]
  );

  const handleRemoveAttachment = useCallback(
    (id: string) => {
      const state = attachmentUploads[id];
      removeAttachmentUpload(id);
      if (state?.slot !== undefined) {
        applyQuestion(removeAssetPlaceholders(questionRef.current, state.slot));
      }
    },
    [applyQuestion, attachmentUploads, removeAttachmentUpload]
  );

  /**
   * 提交失败 shake（动效批6）：只在 handleSubmit 真正拦下提交时播
   * （校验不过 / 附件未就绪 / 排队冲突 / 注入被 held），打字期错误
   * 不抖。幅度 4px 两来回，reduced 关。WAAPI 不进 state。
   */
  const shakeComposer = useCallback(() => {
    const shell = inputShellRef.current;
    if (reduceMotion || !shell || typeof shell.animate !== "function") {
      return;
    }
    shell.animate(
      [
        { transform: "translateX(0)" },
        { transform: "translateX(-4px)" },
        { transform: "translateX(4px)" },
        { transform: "translateX(-4px)" },
        { transform: "translateX(0)" },
      ],
      { duration: DURATION.quick * 1000, easing: "ease-in-out" }
    );
  }, [reduceMotion]);

  const handleSubmit = ({ text }: { text: string; files: unknown[] }) => {
    const trimmed = text.trim().slice(0, MAX_QUERY_CHARS);
    const submittedValidation = validateAssetBindings(trimmed, assetBindings);
    const submittedAssetSlots = submittedValidation.activeSlots;
    const submittedFiles = attachmentOrder
      .map((id): CHAT.TFile | null => {
        const state = attachmentUploads[id];
        if (
          !state?.uploadedFile ||
          state.slot === undefined ||
          !state.kind ||
          !submittedAssetSlots.has(state.slot)
        ) {
          return null;
        }
        return {
          ...state.uploadedFile,
          slot: state.slot,
          assetKind: state.kind,
        };
      })
      .filter((file): file is CHAT.TFile => Boolean(file));
    const submittedHasAsset =
      submittedValidation.occurrences.length > 0 ||
      submittedFiles.length > 0;
    if (
      !trimmed ||
      disabled ||
      hasUploadingAttachment ||
      hasFailedAttachment ||
      !submittedValidation.valid
    ) {
      if (submittedValidation.issues[0]) {
        toast.warning(submittedValidation.issues[0].message);
      }
      // 空提交不抖（没出错，只是没内容）；其余拦下都是提交失败。
      if (trimmed) {
        shakeComposer();
      }
      return;
    }

    // 预览区上下文（代码评论 / 网页元素 / 选段）拼成 prompt 尾块。
    // **尾块不参与正文的 8000 截断** —— 正文先截断，再拼接（与 ZCode 一致）。
    const messageWithContexts = serializeComposerPromptContexts(trimmed, promptContexts.contexts);

    if (busy) {
      if (effectiveDeliveryMode === "queue" || submittedHasAsset) {
        if (queuedMessage) {
          toast.warning("已有排队消息，先取消或等它发送后再排队");
          shakeComposer();
          return;
        }
        const payload = buildSubmitPayload({
          question: messageWithContexts,
          collaborationMode,
          agentKey,
          uploadedFiles: submittedFiles,
          model: selectedModel || undefined,
          thinking: supportsThinking ? thinking : undefined,
          thinkingEffort:
            supportsThinking && thinking ? thinkingEffort : undefined,
          forcePlanMode: false,
        });
        const queued = { text: trimmed, payload, queuedAt: Date.now() };
        setQueuedMessage(queued);
        try {
          window.sessionStorage.setItem(
            `cute-queued-message:${sessionId}`,
            JSON.stringify(queued)
          );
        } catch {
          // 存不下也保留内存态，本轮结束照样自动发送。
        }
        applyQuestion("");
        setForcePlanMode(false);
        clearAttachmentUploads();
        promptContexts.clear();
        toast.success(
          submittedHasAsset
            ? "带附件的消息已排队，本轮结束后自动发送（保存在本机）"
            : "已排队，本轮结束后自动发送（保存在本机）"
        );
        return;
      }
      if (!onInject) {
        return;
      }
      // ACK 前不清输入：注入失败/held 时原文还留在框里，用户改完可重发。
      void Promise.resolve(onInject(messageWithContexts)).then((outcome) => {
        if (outcome === false || outcome === "held") {
          shakeComposer();
          return;
        }
        setSentPulse((v) => v + 1);
        onGuidanceSent?.(trimmed);
        if (questionRef.current.trim() === trimmed) {
          applyQuestion("");
        }
        setForcePlanMode(false);
        promptContexts.clear();
      });
      return;
    }

    send(
      buildSubmitPayload({
        question: messageWithContexts,
        collaborationMode,
        agentKey,
        uploadedFiles: submittedFiles,
        model: selectedModel || undefined,
        thinking: supportsThinking ? thinking : undefined,
        thinkingEffort: supportsThinking && thinking ? thinkingEffort : undefined,
        forcePlanMode: showPlanToggle && forcePlanMode,
      })
    );

    setSentPulse((v) => v + 1);
    applyQuestion("");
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

    applyQuestion(text);
    const frame = requestAnimationFrame(() => {
      submitRef.current(text);
      onAutoSubmitConsumed?.(autoSubmitMessage.id);
    });
    return () => cancelAnimationFrame(frame);
  }, [applyQuestion, autoSubmitMessage, onAutoSubmitConsumed]);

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

    if (
      (event.key === "Backspace" || event.key === "Delete") &&
      !event.metaKey &&
      !event.ctrlKey &&
      !event.altKey &&
      !tempData.current.compositing &&
      !event.nativeEvent.isComposing
    ) {
      const textarea = event.currentTarget;
      const deletion = resolveAssetPlaceholderDeletion(
        questionRef.current,
        textarea.selectionStart,
        textarea.selectionEnd,
        event.key
      );
      if (deletion) {
        event.preventDefault();
        const current = questionRef.current;
        const nextQuestion =
          current.slice(0, deletion.start) + current.slice(deletion.end);
        handleQuestionChange(nextQuestion);
        const caret = Math.min(deletion.caret, nextQuestion.length);
        requestAnimationFrame(() => {
          const target = textareaRef.current;
          if (!target) {
            return;
          }
          target.focus();
          target.setSelectionRange(caret, caret);
        });
        return;
      }
    }

    if (tempData.current.compositing || event.nativeEvent.isComposing) return;

    // 输入框聚焦时 Esc 停止当前任务（与停止 pill 同一入口）。
    if (event.key === "Escape" && busy && onStop && !stopping) {
      event.preventDefault();
      onStop();
      return;
    }

    // Shift+Enter / Ctrl+Enter / Cmd+Enter 都显式在光标处插换行：不依赖
    // textarea 原生行为（form 内可能被别处拦截），换行进 state 原样保留，
    // 发送与气泡渲染（pre-wrap）都不会压成空格。
    if (
      event.key === "Enter" &&
      (event.shiftKey || event.metaKey || event.ctrlKey)
    ) {
      event.preventDefault();
      if (question.length >= MAX_QUERY_CHARS) {
        return;
      }
      const textarea = event.currentTarget;
      const inserted = insertComposerNewline(
        question,
        textarea.selectionStart,
        textarea.selectionEnd
      );
      handleQuestionChange(inserted.value);
      requestAnimationFrame(() => {
        textarea.selectionStart = inserted.caret;
        textarea.selectionEnd = inserted.caret;
        textarea.focus();
      });
      return;
    }

    if (!shouldHandleComposerEnter(event)) return;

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
          attachmentsRef={promptAttachmentsRef}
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
            {/* 附件区容器高度过渡：chip 增减/换行时输入框平滑长高，
                不瞬跳顶版面（dock 高度容器，底边锚定）。 */}
            <HeightTransition contentKey="attachments" animateHeightChanges>
            <PromptInputAttachments className="cute-composer-attachments px-3 pt-2.5 pb-0">
              {(file) => (
                <UploadAttachmentChip
                  key={file.id}
                  attachment={file}
                  uploadState={attachmentUploads[file.id]}
                  onRemoveAttachment={handleRemoveAttachment}
                  onRetryAttachment={retryAttachmentUpload}
                />
              )}
            </PromptInputAttachments>
            </HeightTransition>

            <PromptContextChips
              className="px-3 pt-2 pb-0"
              contexts={promptContexts.contexts}
              onRemoveCodeComment={promptContexts.removeCodeComment}
              onRemoveWebElement={promptContexts.removeWebElement}
              onRemoveConversationSelection={promptContexts.removeConversationSelection}
            />

            <div className="relative w-full min-w-0 flex-1">
            <PromptInputTextarea
              ref={textareaRef}
              className={cn(
                "cute-composer-textarea text-left text-ui-lg leading-[1.5] text-foreground placeholder:text-foreground-subtle placeholder:opacity-100",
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
              placeholder={resolveComposerPlaceholder({
                placeholder,
                busy,
                hasInject: Boolean(onInject),
                forcePlanMode,
                collaborationMode,
              })}
              value={question}
            />
            {/* 字数计数绝对定位预留槽：80% 后淡入，不顶高输入框；
                颜色随接近上限过渡，数字等宽不跳。 */}
            <div
              aria-hidden={question.length < Math.floor(MAX_QUERY_CHARS * 0.8)}
              className={cn(
                "pointer-events-none absolute bottom-1 right-3 rounded-full bg-surface/90 px-1.5 py-0.5 text-ui-sm tabular-nums transition-[opacity,color] duration-[var(--duration-feedback)] ease-out motion-reduce:transition-none",
                question.length >= Math.floor(MAX_QUERY_CHARS * 0.8)
                  ? "opacity-100"
                  : "opacity-0",
                question.length >= MAX_QUERY_CHARS
                  ? "text-destructive"
                  : "text-foreground-subtlest"
              )}
            >
              {question.length}/{MAX_QUERY_CHARS}
            </div>
            </div>
            {queuedMessage ? (
              <div
                className="mx-3 mb-1 flex flex-wrap items-center gap-2 rounded-lg bg-hover/70 px-3 py-2"
                data-testid="composer-queued-message"
              >
                <span className="min-w-0 flex-1 truncate text-ui-sm text-foreground">
                  已排队（本机保存）：{queuedMessage.text}
                </span>
                <span className="text-ui-sm text-foreground-subtle">
                  {busy ? "本轮结束后自动发送" : "本轮已结束"}
                </span>
                {!busy ? (
                  <button
                    type="button"
                    onClick={() => {
                      const payload = queuedMessage.payload;
                      clearQueuedMessage();
                      send(payload);
                    }}
                    className="rounded-full bg-brand px-3 py-1 text-ui-sm text-foreground-inverse transition-colors hover:bg-brand/80"
                  >
                    立即发送
                  </button>
                ) : null}
                <button
                  type="button"
                  onClick={clearQueuedMessage}
                  className="rounded-full px-2 py-1 text-ui-sm text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
                >
                  取消排队
                </button>
              </div>
            ) : null}
            {submitBlockMessage ? (
              <InlineError className="px-3 pb-1 text-ui-sm text-danger">
                {submitBlockMessage}
              </InlineError>
            ) : null}
          </PromptInputBody>

          <ComposerFooter
            disabled={disabled}
            busy={busy}
            showBtn={showBtn}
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
            catalogStatus={catalogStatus}
            catalogError={catalogError}
            onRetryCatalog={retryCatalog}
            selectedModel={selectedModel}
            onModelChange={handleModelChange}
            contextUsage={contextUsage}
            contextWindow={currentModelMeta?.contextWindow}
            sessionId={sessionId}
            canSubmit={canSubmit}
            submitBlockReason={submitBlockReason}
            hasInject={Boolean(onInject)}
            sentPulse={sentPulse}
            onStop={onStop}
            stopping={stopping}
            subAgentCount={subAgentCount}
            subAgentRunningCount={subAgentRunningCount}
            onOpenSubAgents={onOpenSubAgents}
            deliveryMode={effectiveDeliveryMode}
            onDeliveryModeChange={setDeliveryMode}
            deliveryGuideDisabledReason={
              hasAnyAsset
                ? "带附件默认排队，本轮结束后发送"
                : !onInject
                  ? "当前任务不支持立即指导"
                  : null
            }
          />
        </PromptInput>
      </div>
    </TooltipProvider>
  );
};

export default GeneralInput;
