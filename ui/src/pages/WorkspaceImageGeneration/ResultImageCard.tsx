import { useEffect, useRef, useState } from "react";
import { Download, ImageOff, Maximize2, RefreshCcw } from "lucide-react";

import { FadeImage } from "@/components/ui/fade-image";
import { ImageDotMatrix } from "@/components/ui/image-dot-matrix";
import { IMAGE_GENERATION, imageRevealStaggerMs } from "@/lib/motion";
import { useDelayedFlag } from "@/hooks/useDelayedFlag";

import { downloadFile } from "@/utils";

import { aspectRatioForSize, checkerboardStyle } from "./utils";

export interface ResultImageCardProps {
  url: string;
  label: string;
  downloadUrl?: string;
  /** 生成尺寸 "768x1024"：卡片按真实比例占位，不再方形裁切。 */
  size?: string | null;
  /** 同图候选地址（预览/下载/OSS/域名）：逐个试，全败才判失效。 */
  fallbackUrls?: string[];
  /** 底部只留提示词摘要一行，不再堆文件名/时间等元信息。 */
  prompt?: string;
  onPreview: (url: string) => void;
  /**
   * 过期卡恢复：把原提示词填回输入框重新生成。
   * 后端没有删除接口，不造「移除」假动作；无提示词时不传此回调。
   */
  onRegenerate?: () => void;
  /**
   * 仅新生成批次为 true：decode 后走 Halftone 点阵揭示。
   * 历史图/缩略图秒到，不走等待揭示流程（DESIGN.md §22.6）。
   */
  reveal?: boolean;
  /** 同批多图错峰序号，间隔递增不等距。 */
  revealIndex?: number;
}

/**
 * 结果图卡片。旧图本体目录丢失后 url 会 404：加载失败切占位
 * （图标 + 文件名 + 图片已失效），不再露棋盘格裂图，
 * 预览与下载一并撤掉，点了也只会打开死链接；有原提示词时给
 * 「重新生成」把提示词填回输入框。
 * 失败状态按 url 记，换图后自动恢复正常渲染。
 */
export function ResultImageCard(props: ResultImageCardProps) {
  const candidates = [
    props.url,
    ...(props.fallbackUrls || []),
  ].filter((url, index, all) => url && all.indexOf(url) === index);
  const [attempt, setAttempt] = useState<{ forUrl: string; index: number }>({
    forUrl: props.url,
    index: 0,
  });
  const index = attempt.forUrl === props.url ? attempt.index : 0;
  const currentUrl = candidates[Math.min(index, candidates.length - 1)] || props.url;
  const exhausted = index >= candidates.length;
  return (
    <ResultImageCardView
      {...props}
      url={currentUrl}
      loadFailed={exhausted}
      onLoadFailed={() =>
        setAttempt({ forUrl: props.url, index: index + 1 })
      }
    />
  );
}

const frostedButtonClassName =
  "cute-frosted-button pointer-events-auto inline-flex h-8 w-8 items-center justify-center rounded-full text-text shadow-sm transition hover:bg-surface-raised";

export function ResultImageCardView({
  url,
  label,
  downloadUrl,
  size,
  prompt,
  onPreview,
  onRegenerate,
  reveal = false,
  revealIndex = 0,
  loadFailed,
  onLoadFailed,
}: ResultImageCardProps & {
  loadFailed: boolean;
  onLoadFailed: () => void;
}) {
  const aspectRatio = aspectRatioForSize(size) || "1 / 1";
  // 揭示只认挂载时的 reveal：父级清掉新图标记后不中断进行中的揭示。
  const [revealArmed] = useState(reveal);
  const [decoded, setDecoded] = useState(false);
  const [revealDone, setRevealDone] = useState(false);
  const mountedAtRef = useRef(performance.now());
  // 点阵层 300ms 防闪：decode 快于防闪窗直接揭示，不闪一帧点阵；
  // 慢于防闪窗先呼吸等待，decode 后转 Halftone 收缩揭示。
  const overlayVisible = useDelayedFlag(
    revealArmed && !revealDone && !loadFailed,
    IMAGE_GENERATION.antiFlashMs,
    0
  );

  useEffect(() => {
    if (!revealArmed || loadFailed) return;
    let cancelled = false;
    const image = new Image();
    image.src = url;
    image
      .decode()
      .then(() => {
        if (cancelled) return;
        // 300ms 内就绪跳过点阵直接揭示，避免闪一帧点阵。
        if (performance.now() - mountedAtRef.current < IMAGE_GENERATION.antiFlashMs) {
          setRevealDone(true);
        } else {
          setDecoded(true);
        }
      })
      .catch(() => {
        // decode 失败交给 FadeImage 的 onError 候选链处理，不在此判失效。
        if (!cancelled) setRevealDone(true);
      });
    return () => {
      cancelled = true;
    };
  }, [loadFailed, revealArmed, url]);
  if (loadFailed) {
    return (
      <div
        style={{ aspectRatio }}
        className="flex flex-col items-center justify-center gap-2 overflow-hidden rounded-xl bg-surface-sunken px-4 text-center shadow-sm"
      >
        <ImageOff className="h-6 w-6 text-text-muted" aria-hidden />
        <div className="line-clamp-2 max-w-full break-all text-ui-sm text-text">
          {label}
        </div>
        <div className="text-ui-caption text-text-muted">图片已失效</div>
        {onRegenerate ? (
          <button
            type="button"
            onClick={onRegenerate}
            className="mt-1 inline-flex items-center gap-1 rounded-full bg-surface-raised px-3 py-1 text-ui-sm text-text shadow-sm transition hover:bg-hover"
          >
            <RefreshCcw className="h-3.5 w-3.5" aria-hidden />
            重新生成
          </button>
        ) : null}
      </div>
    );
  }

  return (
    <div style={{ aspectRatio }} className="group relative overflow-hidden rounded-xl bg-surface-sunken shadow-sm">
      <button
        type="button"
        onClick={() => onPreview(url)}
        className="absolute inset-0 z-10 h-full w-full cursor-zoom-in"
        aria-label={`预览 ${label}`}
      />
      <div className="relative h-full w-full" style={checkerboardStyle}>
        {overlayVisible ? (
          <ImageDotMatrix
            mode={decoded ? "reveal" : "waiting"}
            delayMs={imageRevealStaggerMs(revealIndex)}
            onRevealDone={() => setRevealDone(true)}
            className="z-[5]"
          />
        ) : null}
        <FadeImage
          src={url}
          alt={label}
          loading="lazy"
          onError={onLoadFailed}
          onLoad={(event) => {
            // 个别浏览器对坏图也触发 load，但 naturalWidth 为 0。
            if (event.currentTarget.naturalWidth === 0) {
              onLoadFailed();
            }
          }}
          className="pointer-events-none h-full w-full object-contain group-hover:scale-[1.03]"
        />
      </div>
      {prompt?.trim() ? (
        <div
          aria-hidden
          className="pointer-events-none absolute inset-x-0 bottom-0 z-10 truncate bg-gradient-to-t from-black/45 to-transparent px-3 pb-2 pt-6 text-ui-sm text-white"
        >
          {prompt.trim()}
        </div>
      ) : null}
      <div className="pointer-events-none absolute inset-x-0 top-0 z-20 flex justify-end gap-2 p-2 opacity-0 transition-opacity group-hover:opacity-100 group-focus-within:opacity-100 [@media(hover:none)]:opacity-100">
        <button
          type="button"
          onClick={() => onPreview(url)}
          className={frostedButtonClassName}
          aria-label="放大预览"
        >
          <Maximize2 className="h-3.5 w-3.5" />
        </button>
        {downloadUrl ? (
          <button
            type="button"
            onClick={(event) => {
              event.stopPropagation();
              void downloadFile(downloadUrl, label);
            }}
            className={frostedButtonClassName}
            aria-label="下载图片"
          >
            <Download className="h-3.5 w-3.5" />
          </button>
        ) : null}
      </div>
    </div>
  );
}
