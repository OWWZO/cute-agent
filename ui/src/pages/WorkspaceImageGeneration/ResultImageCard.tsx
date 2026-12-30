import { useState } from "react";
import { Download, ImageOff, Maximize2, RefreshCcw } from "lucide-react";

import { FadeImage } from "@/components/ui/fade-image";

import { downloadFile } from "@/utils";

import { checkerboardStyle } from "./utils";

export interface ResultImageCardProps {
  url: string;
  label: string;
  downloadUrl?: string;
  /** 底部只留提示词摘要一行，不再堆文件名/时间等元信息。 */
  prompt?: string;
  onPreview: (url: string) => void;
  /**
   * 过期卡恢复：把原提示词填回输入框重新生成。
   * 后端没有删除接口，不造「移除」假动作；无提示词时不传此回调。
   */
  onRegenerate?: () => void;
}

/**
 * 结果图卡片。旧图本体目录丢失后 url 会 404：加载失败切占位
 * （图标 + 文件名 + 图片已失效），不再露棋盘格裂图，
 * 预览与下载一并撤掉，点了也只会打开死链接；有原提示词时给
 * 「重新生成」把提示词填回输入框。
 * 失败状态按 url 记，换图后自动恢复正常渲染。
 */
export function ResultImageCard(props: ResultImageCardProps) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  return (
    <ResultImageCardView
      {...props}
      loadFailed={failedUrl === props.url}
      onLoadFailed={() => setFailedUrl(props.url)}
    />
  );
}

const frostedButtonClassName =
  "cute-frosted-button pointer-events-auto inline-flex h-8 w-8 items-center justify-center rounded-full text-text shadow-sm transition hover:bg-surface-raised";

export function ResultImageCardView({
  url,
  label,
  downloadUrl,
  prompt,
  onPreview,
  onRegenerate,
  loadFailed,
  onLoadFailed,
}: ResultImageCardProps & {
  loadFailed: boolean;
  onLoadFailed: () => void;
}) {
  if (loadFailed) {
    return (
      <div className="flex aspect-square flex-col items-center justify-center gap-2 overflow-hidden rounded-xl bg-surface-sunken px-4 text-center shadow-sm">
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
    <div className="group relative aspect-square overflow-hidden rounded-xl bg-surface-sunken shadow-sm">
      <button
        type="button"
        onClick={() => onPreview(url)}
        className="absolute inset-0 z-10 h-full w-full cursor-zoom-in"
        aria-label={`预览 ${label}`}
      />
      <div className="h-full w-full" style={checkerboardStyle}>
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
          className="pointer-events-none h-full w-full object-cover group-hover:scale-[1.03]"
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
