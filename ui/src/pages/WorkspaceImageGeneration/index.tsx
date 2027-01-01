import { useEffect, useMemo, useRef, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { DURATION, EASE_OUT } from "@/lib/motion";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { useDrawerFocusTrap } from "@/hooks/useDrawerFocusTrap";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import type { KeyboardEvent } from "react";
import { Link } from "react-router-dom";
import { cn } from "@/lib/utils";
import {
  ArrowLeft,
  ArrowUp,
  Image as ImageIcon,
  Brush,
  Eraser,
  Paperclip,
  RefreshCcw,
  Sparkles,
  Trash2,
  UploadCloud,
  X,
} from "lucide-react";
import { SpinningIcon } from "@/components/ui/spinner";
import { ImageDotMatrix } from "@/components/ui/image-dot-matrix";
import { EmptyState } from "@/components/ui/empty-state";
import { useDelayedFlag } from "@/hooks/useDelayedFlag";
import { IMAGE_GENERATION } from "@/lib/motion";


import {
  IMAGE_RATIO_OPTIONS,
  imageHistorySectionState,
  mergeResultImagesByRecency,
  ratioForSize,
  aspectRatioForSize,
  resolveDownloadUrl,
  resolveImageFallbackUrls,
  resolvePreviewUrl,
} from "./utils";
import { ResultImageCard } from "./ResultImageCard";
import { useImageGenerationConfig } from "./useImageGenerationConfig";
import { useImageGenerationHistory } from "./useImageGenerationHistory";
import { useImageEditor } from "./useImageEditor";
import { useImageGenerationSession } from "./useImageGenerationSession";
import type { AssistantMessage, UserMessage } from "./types";

interface WorkspaceImageGenerationProps {
  embedded?: boolean;
  /** 保活插槽是否激活（批次 D）；非激活时不接管全局 paste。 */
  active?: boolean;
}

/**
 * 生成中占位：与结果图同比例占住网格第一格，中性点阵等待层
 * （fBm breath，DESIGN.md §22.6）+ 真实已等待秒数。
 * 不伪造阶段/百分比——后端没有真实进度，只报等待时长。
 * 300ms 防闪由调用方 useDelayedFlag 控制，快生成不闪点阵。
 */
function GeneratingPlaceholder({ size }: { size?: string }) {
  const [elapsed, setElapsed] = useState(0);
  useEffect(() => {
    const startedAt = Date.now();
    const timer = window.setInterval(() => {
      setElapsed(Math.floor((Date.now() - startedAt) / 1000));
    }, 1000);
    return () => window.clearInterval(timer);
  }, []);
  return (
    <div
      role="status"
      aria-label="正在生成图像"
      style={{ aspectRatio: aspectRatioForSize(size) || "1 / 1" }}
      className="relative overflow-hidden rounded-xl border border-line bg-surface-sunken shadow-sm"
    >
      <ImageDotMatrix mode="waiting" />
      <div
        className="absolute inset-x-0 bottom-0 flex items-center justify-center text-ui-caption text-text-muted"
        style={{ height: IMAGE_GENERATION.statusLineHeightPx }}
      >
        正在生成…{elapsed > 0 ? ` 已等待 ${elapsed} 秒` : ""}
      </div>
    </div>
  );
}

/**
 * 生成失败原地停住：静态点阵 + 真实失败原因 + 重试，
 * 不让等待层永远转，也不把失败伪装成空状态。
 */
function FailedPlaceholder({
  size,
  message,
  onRetry,
}: {
  size?: string;
  message: string;
  onRetry: () => void;
}) {
  return (
    <div
      role="alert"
      style={{ aspectRatio: aspectRatioForSize(size) || "1 / 1" }}
      className="relative overflow-hidden rounded-xl border border-line bg-surface-sunken shadow-sm"
    >
      <ImageDotMatrix mode="static" className="opacity-40" />
      <div className="absolute inset-0 flex flex-col items-center justify-center gap-2 px-4 text-center">
        <p className="text-ui-sm font-medium text-text">生成失败</p>
        <p className="line-clamp-3 max-w-full break-all text-ui-caption text-text-muted">
          {message}
        </p>
        <button
          type="button"
          onClick={onRetry}
          className="mt-1 inline-flex items-center gap-1 rounded-full bg-surface-raised px-3 py-1 text-ui-sm text-text shadow-sm transition hover:bg-hover"
        >
          <RefreshCcw className="h-3.5 w-3.5" aria-hidden />
          重试
        </button>
      </div>
    </div>
  );
}

function ImagePreviewModal({
  src,
  onClose,
}: {
  src: string | null;
  onClose: () => void;
}) {
  const modalRef = useRef<HTMLDivElement>(null);
  const reduce = usePrefersReducedMotion();
  useDrawerFocusTrap({
    active: Boolean(src),
    containerRef: modalRef,
    onClose,
  });
  // 退场冻结最后一张图，避免关闭瞬间先空白。
  const lastSrcRef = useRef(src);
  if (src) {
    lastSrcRef.current = src;
  }
  const displaySrc = src ?? lastSrcRef.current;

  return (
    <AnimatePresence initial={false}>
      {src && displaySrc ? (
        <motion.div
          key="image-preview"
          ref={modalRef}
          role="dialog"
          aria-modal="true"
          aria-label="图片预览"
          tabIndex={-1}
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4 outline-none"
          onClick={onClose}
          initial={{ opacity: 0 }}
          animate={{ opacity: 1 }}
          exit={{ opacity: 0 }}
          transition={{ duration: reduce ? DURATION.reduced : DURATION.dropdown, ease: EASE_OUT }}
        >
      <button
        type="button"
        aria-label="关闭预览"
        onClick={onClose}
        className="absolute right-4 top-4 flex h-9 w-9 items-center justify-center rounded-full bg-white/10 text-white transition hover:bg-white/20"
      >
        <X className="h-4 w-4" />
      </button>
          <motion.img
            src={displaySrc}
            alt="预览"
            className="max-h-[90vh] max-w-[90vw] rounded-md object-contain shadow-xl"
            onClick={(e) => e.stopPropagation()}
            initial={{ opacity: 0, scale: reduce ? 1 : 0.98 }}
            animate={{ opacity: 1, scale: 1 }}
            exit={{ opacity: 0, scale: reduce ? 1 : 0.98 }}
            transition={{ duration: reduce ? DURATION.reduced : DURATION.dropdown, ease: EASE_OUT }}
          />
        </motion.div>
      ) : null}
    </AnimatePresence>
  );
}

const WorkspaceImageGeneration: CuteType.FC<WorkspaceImageGenerationProps> = ({embedded, active = true,}) => {
  const { config, updateConfig } = useImageGenerationConfig();
  const {
    historyBatches,
    historyTotal,
    historyPageNo,
    historyLoading,
    historyLoadingMore,
    historyError,
    loadHistory,
  } = useImageGenerationHistory();
  const {
    images,
    editingImage,
    brushSize,
    toolMode,
    editorImageRef,
    maskCanvasRef,
    addFiles,
    collectEffectiveImages,
    closeEditor,
    openEditor,
    removeImage,
    clearCurrentMask,
    refreshEditorLayout,
    buildMaskCompositeDataUrls,
    setBrushSize,
    setToolMode,
  } = useImageEditor(active);
  const {
    prompt,
    setPrompt,
    messages,
    clearMessages,
    handleSend,
    statusText,
    statusTone,
  } = useImageGenerationSession({
    config,
    collectEffectiveImages,
    buildMaskCompositeDataUrls,
    reloadHistory: () => loadHistory(1, true),
  });

  const fileInputRef = useRef<HTMLInputElement>(null);
  const promptInputRef = useRef<HTMLInputElement>(null);
  const [previewImage, setPreviewImage] = useState<string | null>(null);
  const maskEditorRef = useRef<HTMLDivElement>(null);
  // 编辑器退场冻结最后一张图，避免关闭瞬间先空白（与预览弹窗同法）。
  const lastEditingImageRef = useRef(editingImage);
  if (editingImage) {
    lastEditingImageRef.current = editingImage;
  }
  const editorImage = editingImage ?? lastEditingImageRef.current;
  const reduceMotion = usePrefersReducedMotion();
  useDrawerFocusTrap({
    active: Boolean(editingImage),
    containerRef: maskEditorRef,
    onClose: closeEditor,
  });
  const isGenerating = messages.some(
    (m) => m.role === "assistant" && m.status === "loading"
  );
  // 300ms 内生成完不闪点阵占位，直接出图（§22.6 防闪）。
  const showGeneratingPlaceholder = useDelayedFlag(
    isGenerating,
    IMAGE_GENERATION.antiFlashMs,
    0
  );
  const lastAssistant = [...messages]
    .reverse()
    .find((m): m is AssistantMessage => m.role === "assistant");
  const lastUserPrompt = [...messages]
    .reverse()
    .find((m): m is UserMessage => m.role === "user")?.prompt;
  const failedMessage =
    !isGenerating && lastAssistant?.status === "error"
      ? lastAssistant.error || lastAssistant.summary || "请求失败"
      : null;

  const sessionImages = useMemo(
    () =>
      messages.flatMap((msg) =>
        msg.role === "assistant" && msg.status !== "loading"
          ? msg.images.map((img) => ({
            ...img,
            messageId: msg.id,
            prompt: "",
            createdAt: msg.timestamp,
          }))
          : []
      ),
    [messages]
  );

  const historyImages = useMemo(
    () =>
      historyBatches.flatMap((batch) =>
        batch.images
          .map((item, index) => {
            const previewUrl = resolvePreviewUrl(item);
            if (!previewUrl) return null;
            return {
              url: previewUrl,
              label: item.fileName || batch.prompt || `图片 ${index + 1}`,
              downloadUrl: resolveDownloadUrl(item) || undefined,
              size: batch.size,
              fallbackUrls: resolveImageFallbackUrls(item),
              messageId: batch.requestId,
              prompt: batch.prompt,
              createdAt: batch.createdAt,
              mode: batch.mode,
            };
          })
          .filter(Boolean) as Array<{
          url: string;
          label: string;
          downloadUrl?: string;
          size?: string | null;
          fallbackUrls?: string[];
          messageId: string;
          prompt: string;
          createdAt?: string | null;
          mode?: string;
        }>
      ),
    [historyBatches]
  );

  // 会话消息是旧→新、历史是新→旧，合并后统一按 createdAt 降序去重，
  // 否则刚生成的新图会被压在旧会话图后面。
  const myImages = useMemo(
    () => mergeResultImagesByRecency(sessionImages, historyImages),
    [historyImages, sessionImages]
  );

  // 新生成批次识别：生成开始时快照已有图 URL，结束后新出现的
  // 才走点阵揭示；历史图秒到不走揭示（§22.6）。
  const preGenerationUrlsRef = useRef<Set<string> | null>(null);
  useEffect(() => {
    if (isGenerating && !preGenerationUrlsRef.current) {
      preGenerationUrlsRef.current = new Set(myImages.map((img) => img.url));
    }
    if (!isGenerating && preGenerationUrlsRef.current) {
      const timer = window.setTimeout(() => {
        preGenerationUrlsRef.current = null;
      }, 4000);
      return () => window.clearTimeout(timer);
    }
    // myImages 只在生成开始瞬间取快照，不随其变化重跑。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isGenerating]);
  const newImageUrls = preGenerationUrlsRef.current
    ? myImages
        .map((img) => img.url)
        .filter((url) => !preGenerationUrlsRef.current?.has(url))
    : [];

  const historySectionState = imageHistorySectionState({
    imageCount: myImages.length,
    isGenerating,
    historyLoading,
    historyError,
  });

  const handleKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      void handleSend();
    }
  };

  // 参数行：比例分段直写 config.size（后端真支持），模型胶囊点开设置；风格无后端参数，不做假 chips。
  return (
    <div className="relative flex h-full flex-col bg-cute-bg text-text">
      {/* top actions */}
      <div className="absolute right-4 top-4 z-20 flex items-center gap-2 sm:right-6 sm:top-5">
        {!embedded ? (
          <Link
            to="/"
            target="_blank"
            rel="noreferrer"
            className="flex h-9 w-9 items-center justify-center rounded-full border border-line bg-surface-raised text-text-muted shadow-xs transition hover:text-text"
            aria-label="返回"
          >
            <ArrowLeft className="h-4 w-4" />
          </Link>
        ) : null}
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto [scrollbar-gutter:stable]">
        <div className="mx-auto w-full max-w-[var(--container-content)] px-5 pb-16 pt-14 sm:px-8 sm:pt-16">
          <h1 className="text-display-xl font-semibold text-text sm:text-display-3xl">
            生图
          </h1>
          <p className="mt-2 text-ui-caption text-text-muted">
            描述你想生成的图片，或上传参考图继续修改。
          </p>

          {/* capsule composer */}
          <div className="mt-6">
            <div className="flex items-center gap-2 rounded-full border border-line bg-surface-raised px-2 py-1.5 shadow-md transition focus-within:border-action/40 focus-within:shadow-[0_0_0_3px_var(--apple-accent-soft)]">
              <SimpleTooltip label="上传参考图">
                <Button variant="ghost" size="icon"
                  type="button"
                  aria-label="上传参考图"
                  onClick={() => fileInputRef.current?.click()}
                  className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full text-text-muted transition hover:bg-surface-sunken hover:text-text"
                >
                  <Paperclip className="h-4.5 w-4.5" />
                </Button>
              </SimpleTooltip>
              <input
                ref={fileInputRef}
                type="file"
                accept="image/*"
                multiple
                className="hidden"
                onChange={(event) => {
                  if (event.target.files?.length) {
                    void addFiles(event.target.files);
                  }
                  event.target.value = "";
                }}
              />
              <input
                ref={promptInputRef}
                value={prompt}
                onChange={(event) => setPrompt(event.target.value)}
                onKeyDown={handleKeyDown}
                placeholder={
                  images.length > 0 ? "描述如何修改这些图片..." : "描述新图片"
                }
                className="min-w-0 flex-1 border-none bg-transparent py-2.5 text-[length:var(--content-font-size)] text-text outline-none focus-visible:shadow-none placeholder:text-text-muted"
              />
              <div className="flex shrink-0 items-center gap-1.5 pr-0.5">
                {messages.length > 0 ? (
                  <Button variant="ghost" size="sm"
                    type="button"
                    onClick={clearMessages}
                    className="hidden h-9 items-center gap-1 rounded-full px-2.5 text-ui-sm text-text-muted transition hover:bg-surface-sunken hover:text-text sm:inline-flex"
                    aria-label="清空会话"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </Button>
                ) : null}
                <Button variant="plain" size="icon"
                  type="button"
                  onClick={() => void handleSend()}
                  disabled={!prompt.trim() || isGenerating}
                  className="flex h-10 w-10 items-center justify-center rounded-full bg-action text-text-on-accent transition hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-35"
                  aria-label="生成"
                >
                  {isGenerating ? (
                    <Sparkles className="h-4 w-4 animate-pulse" />
                  ) : (
                    <ArrowUp className="h-4 w-4" />
                  )}
                </Button>
              </div>
            </div>

            <div className="mt-3 flex flex-wrap items-center gap-2 px-1">
              <div
                role="radiogroup"
                aria-label="图片比例"
                className="inline-flex items-center gap-1 rounded-full bg-surface-sunken p-1"
              >
                {IMAGE_RATIO_OPTIONS.map((option) => {
                  const active = ratioForSize(config.size) === option.ratio;
                  return (
                    <button
                      key={option.ratio}
                      type="button"
                      role="radio"
                      aria-checked={active}
                      onClick={() => updateConfig("size", option.size)}
                      className={cn(
                        "inline-flex items-center gap-2 rounded-full px-3 py-1 text-ui-sm transition-colors",
                        active
                          ? "bg-surface-raised text-text shadow-sm"
                          : "text-text-muted hover:text-text"
                      )}
                    >
                      <span
                        aria-hidden
                        className={cn(
                          "rounded-xs border",
                          option.shapeClassName,
                          active ? "border-action" : "border-text-muted"
                        )}
                      />
                      {option.ratio}
                    </button>
                  );
                })}
              </div>
            </div>

            {images.length > 0 ? (
              <div className="mt-3 flex flex-wrap items-center gap-2 px-1">
                <span className="rounded-full bg-surface-sunken px-2.5 py-1 text-ui-sm font-normal text-text-muted">
                  图生图
                </span>
                <span className="text-ui-sm text-text-muted">
                  已上传 {images.length} 张参考图，将基于它们修改生成
                </span>
                {images.length > 1 ? (
                  <label className="ml-auto inline-flex items-center gap-1.5 text-ui-sm text-text-muted">
                    <input
                      type="checkbox"
                      checked={config.batchMode}
                      onChange={(event) =>
                        updateConfig("batchMode", event.target.checked)
                      }
                      className="h-3.5 w-3.5 rounded-md border-line"
                    />
                    多图批处理
                  </label>
                ) : null}
              </div>
            ) : null}

            {statusText ? (
              <div
                className={cn(
                  "mt-3 rounded-xl px-3.5 py-2.5 text-ui-sm font-normal",
                  statusTone === "success" &&
                    "bg-status-success-bg text-status-success-text",
                  statusTone === "error" &&
                    "bg-status-failed-bg text-status-failed-text",
                  statusTone === "default" &&
                    "bg-surface-sunken text-text-muted"
                )}
              >
                {statusText}
              </div>
            ) : null}

            {images.length > 0 ? (
              <div className="mt-3 flex flex-wrap gap-2">
                {images.map((item, index) => (
                  <div
                    key={item.id}
                    className="group relative h-16 w-16 overflow-hidden rounded-xl border border-line bg-surface-raised shadow-xs"
                  >
                    <img
                      src={item.objectUrl}
                      alt={`参考图 ${index + 1}`}
                      className="h-full w-full object-cover"
                    />
                    {item.maskDataUrl ? (
                      <div className="absolute left-1 top-1 rounded-md bg-danger px-1 text-ui-xs text-text-on-accent">
                        已涂抹
                      </div>
                    ) : null}
                    <div className="absolute inset-0 flex flex-col items-center justify-center gap-1 bg-black/50 opacity-0 transition group-hover:opacity-100 group-focus-within:opacity-100 [@media(hover:none)]:opacity-100">
                      <Button variant="plain" size="xs"
                        type="button"
                        onClick={() => openEditor(item.id)}
                        className="min-h-7 rounded-full bg-white px-3 py-0.5 text-ui-sm font-normal text-text"
                      >
                        涂抹
                      </Button>
                      <Button variant="plain" size="xs"
                        type="button"
                        onClick={() => removeImage(item.id)}
                        className="min-h-7 rounded-full bg-danger px-3 py-0.5 text-ui-sm font-medium text-text-on-accent"
                      >
                        移除
                      </Button>
                    </div>
                  </div>
                ))}
                <button
                  type="button"
                  onClick={() => fileInputRef.current?.click()}
                  className="flex h-16 w-16 flex-col items-center justify-center gap-1 rounded-xl border border-dashed border-line text-text-muted transition hover:border-line-strong hover:bg-surface-sunken"
                >
                  <UploadCloud className="h-4 w-4" />
                  <span className="text-ui-sm">添加</span>
                </button>
              </div>
            ) : null}
          </div>

          {/* my images：无图片也展示加载/错误/空状态，不留半屏空白 */}
          <section className="mt-12">
              <div className="mb-4 flex items-center justify-between gap-3">
                <h2 className="text-ui-xl font-semibold text-text">
                  我的图片
                </h2>
                <Button variant="plain" size="sm"
                  type="button"
                  onClick={() => void loadHistory(1, true)}
                  className="inline-flex items-center gap-1.5 rounded-full border border-line bg-surface-raised px-3 py-1.5 text-ui-sm font-normal text-text-muted transition hover:text-text"
                >
                  <SpinningIcon spinning={historyLoading}>
                    <RefreshCcw className="h-3.5 w-3.5" />
                  </SpinningIcon>
                  刷新
                </Button>
              </div>

              {historyError && historySectionState === "list" ? (
                <Alert variant="destructive" className="mb-4 rounded-xl border border-danger-soft bg-danger-soft px-4 py-3 text-ui-caption text-danger">
                  {historyError}
                </Alert>
              ) : null}

              {historySectionState === "loading" ? (
                <div
                  role="status"
                  aria-label="正在加载历史图片"
                  className="grid grid-cols-2 gap-3 sm:grid-cols-3 md:grid-cols-4"
                >
                  {[0, 1, 2, 3].map((index) => (
                    <div
                      key={index}
                      aria-hidden
                      style={{ aspectRatio: aspectRatioForSize(config.size) || "1 / 1" }}
                      className="animate-pulse rounded-xl border border-line bg-surface-sunken"
                    />
                  ))}
                  <p className="col-span-full text-center text-ui-caption text-text-muted">
                    正在加载历史图片…
                  </p>
                </div>
              ) : historySectionState === "empty" || historySectionState === "error" ? (
                failedMessage && lastUserPrompt ? (
                  <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 md:grid-cols-4">
                    <FailedPlaceholder
                      size={config.size}
                      message={failedMessage}
                      onRetry={() => void handleSend(lastUserPrompt)}
                    />
                  </div>
                ) : historySectionState === "error" ? (
                  <EmptyState
                    variant="unavailable"
                    unavailableKind={
                      typeof navigator !== "undefined" && !navigator.onLine
                        ? "offline"
                        : "error"
                    }
                    title="历史图片加载失败"
                    description="也可以直接在上方输入描述生成新图片。"
                    className="rounded-xl border border-dashed border-line bg-surface-raised"
                    action={
                      <Button
                        variant="action-outline"
                        size="sm"
                        type="button"
                        onClick={() => void loadHistory(1, true)}
                      >
                        <RefreshCcw className="h-3.5 w-3.5" aria-hidden />
                        重新加载
                      </Button>
                    }
                  />
                ) : (
                  <EmptyState
                    variant="compact"
                    icon={ImageIcon}
                    title={
                      historyTotal > 0
                        ? "历史记录暂无可预览图片"
                        : "还没有生成的图片"
                    }
                    description="在上方输入描述生成第一张图片，生成结果与历史记录都会出现在这里。"
                    className="rounded-xl border border-dashed border-line bg-surface-raised py-12"
                  />
                )
              ) : (
                <>
                  <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 md:grid-cols-4">
                    {showGeneratingPlaceholder ? (
                      <GeneratingPlaceholder size={config.size} />
                    ) : failedMessage && lastUserPrompt ? (
                      <FailedPlaceholder
                        size={config.size}
                        message={failedMessage}
                        onRetry={() => void handleSend(lastUserPrompt)}
                      />
                    ) : null}
                    {myImages.map((img, index) => (
                      <ResultImageCard
                        key={`${img.messageId}-${img.url}-${index}`}
                        url={img.url}
                        label={img.label}
                        downloadUrl={img.downloadUrl}
                        size={img.size}
                        fallbackUrls={img.fallbackUrls}
                        prompt={img.prompt}
                        reveal={newImageUrls.includes(img.url)}
                        revealIndex={Math.max(0, newImageUrls.indexOf(img.url))}
                        onPreview={setPreviewImage}
                        onRegenerate={
                          img.prompt?.trim()
                            ? () => {
                                setPrompt(img.prompt);
                                promptInputRef.current?.focus();
                                promptInputRef.current?.scrollIntoView({
                                  behavior: "smooth",
                                  block: "center",
                                });
                              }
                            : undefined
                        }
                      />
                    ))}
                  </div>
                  {historyBatches.length < historyTotal ? (
                    <Button variant="plain" size="sm"
                      type="button"
                      onClick={() => void loadHistory(historyPageNo + 1, false)}
                      disabled={historyLoadingMore}
                      className="mt-5 inline-flex w-full items-center justify-center gap-1.5 rounded-xl border border-line bg-surface-raised px-3 py-2.5 text-ui-caption font-normal text-text-muted transition hover:text-text disabled:opacity-60"
                    >
                      <SpinningIcon spinning={historyLoadingMore}>
                        <RefreshCcw className="h-3.5 w-3.5" />
                      </SpinningIcon>
                      {historyLoadingMore ? "加载中..." : "加载更多"}
                    </Button>
                  ) : null}
                </>
              )}
          </section>
        </div>
      </div>


      {/* mask editor overlay：进出场 fade + 内容微缩放，
          dropdown 220ms；reduced 只 opacity 120ms。 */}
      <AnimatePresence initial={false}>
      {editingImage && editorImage && (
        <motion.div
          key="mask-editor"
          ref={maskEditorRef}
          role="dialog"
          aria-modal="true"
          aria-label="编辑图片"
          tabIndex={-1}
          className="fixed inset-0 z-40 flex flex-col bg-black/80 outline-none"
          initial={{ opacity: 0 }}
          animate={{ opacity: 1 }}
          exit={{ opacity: 0 }}
          transition={{
            duration: reduceMotion ? DURATION.reduced : DURATION.dropdown,
            ease: EASE_OUT,
          }}
        >
          <div className="flex items-center justify-between gap-4 bg-black/40 px-6 py-3 backdrop-blur-sm">
            <div className="flex items-center gap-3">
              <span className="text-ui-base font-normal text-white/90">
                编辑 #{images.findIndex((i) => i.id === editorImage.id) + 1}
              </span>
              <span className="text-ui-sm text-white/50">
                {editorImage.naturalWidth}×{editorImage.naturalHeight}
              </span>
            </div>
            <div className="flex items-center gap-2">
              <Button variant="plain" size="sm"
                type="button"
                onClick={clearCurrentMask}
                className="inline-flex items-center gap-1.5 rounded-md bg-white/10 px-3 py-1.5 text-ui-caption text-white/80 transition hover:bg-white/20"
              >
                <Trash2 className="h-3.5 w-3.5" />
                清除涂抹
              </Button>
              <Button variant="plain" size="sm"
                type="button"
                onClick={closeEditor}
                className="inline-flex items-center gap-1.5 rounded-md bg-action px-4 py-1.5 text-ui-caption font-medium text-text-on-accent transition hover:bg-action/90"
              >
                <Sparkles className="h-3.5 w-3.5" />
                完成编辑
              </Button>
            </div>
          </div>

          <div className="flex flex-1 items-center justify-center overflow-auto p-6">
            <motion.div
              className="relative inline-block"
              initial={{ opacity: 0, scale: reduceMotion ? 1 : 0.98 }}
              animate={{ opacity: 1, scale: 1 }}
              exit={{ opacity: 0, scale: reduceMotion ? 1 : 0.98 }}
              transition={{
                duration: reduceMotion ? DURATION.reduced : DURATION.dropdown,
                ease: EASE_OUT,
              }}
            >
              <img
                ref={editorImageRef}
                src={editorImage.objectUrl}
                alt="编辑中"
                draggable={false}
                onLoad={refreshEditorLayout}
                className="block max-h-[70vh] max-w-full select-none rounded-md shadow-xl"
              />
              <canvas
                ref={maskCanvasRef}
                className="absolute inset-0 cursor-crosshair rounded-md touch-none"
              />
            </motion.div>
          </div>

          <div className="flex items-center justify-center gap-4 bg-black/40 px-6 py-3 backdrop-blur-sm">
            <div className="inline-flex rounded-full bg-white/10 p-0.5">
              <button
                type="button"
                onClick={() => setToolMode("brush")}
                className={cn(
                  "inline-flex items-center gap-1.5 rounded-full px-4 py-2 text-ui-caption font-normal transition",
                  toolMode === "brush"
                    ? "bg-white/20 text-white shadow-sm"
                    : "text-white/60 hover:text-white/90"
                )}
              >
                <Brush className="h-4 w-4" />
                笔刷
              </button>
              <button
                type="button"
                onClick={() => setToolMode("eraser")}
                className={cn(
                  "inline-flex items-center gap-1.5 rounded-full px-4 py-2 text-ui-caption font-normal transition",
                  toolMode === "eraser"
                    ? "bg-white/20 text-white shadow-sm"
                    : "text-white/60 hover:text-white/90"
                )}
              >
                <Eraser className="h-4 w-4" />
                擦除
              </button>
            </div>

            <div className="inline-flex items-center gap-3 rounded-full bg-white/10 px-4 py-2 text-ui-caption text-white/70">
              <span>笔刷大小</span>
              <input
                type="range"
                min={8}
                max={96}
                step={2}
                value={brushSize}
                onChange={(event) => setBrushSize(Number(event.target.value))}
                className="w-24 accent-white"
              />
              <span className="min-w-[2ch] font-mono text-white">{brushSize}</span>
            </div>
          </div>
        </motion.div>
      )}
      </AnimatePresence>

      <ImagePreviewModal src={previewImage} onClose={() => setPreviewImage(null)} />
    </div>
  );
};

export default WorkspaceImageGeneration;
