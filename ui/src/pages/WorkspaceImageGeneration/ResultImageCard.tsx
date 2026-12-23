import { useState } from "react";
import { Download, ImageOff } from "lucide-react";

import { FadeImage } from "@/components/ui/fade-image";

import { checkerboardStyle } from "./utils";

export interface ResultImageCardProps {
  url: string;
  label: string;
  downloadUrl?: string;
  onPreview: (url: string) => void;
}

/**
 * 结果图卡片。旧图本体目录丢失后 url 会 404：加载失败切占位
 * （图标 + 文件名 + 图片已失效），不再露棋盘格裂图，
 * 预览与下载一并撤掉，点了也只会打开死链接。
 * 失败状态按 url 记，换图后自动恢复正常渲染。
 */
export function ResultImageCard({
  url,
  label,
  downloadUrl,
  onPreview,
}: ResultImageCardProps) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  return (
    <ResultImageCardView
      url={url}
      label={label}
      downloadUrl={downloadUrl}
      onPreview={onPreview}
      loadFailed={failedUrl === url}
      onLoadFailed={() => setFailedUrl(url)}
    />
  );
}

export function ResultImageCardView({
  url,
  label,
  downloadUrl,
  onPreview,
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
          className="pointer-events-none h-full w-full object-cover transition duration-[var(--duration-slow)] group-hover:scale-[1.03]"
        />
      </div>
      {downloadUrl ? (
        <div className="pointer-events-none absolute inset-x-0 bottom-0 z-20 flex justify-end p-2 opacity-0 transition group-hover:opacity-100 group-focus-within:opacity-100 [@media(hover:none)]:opacity-100">
          <a
            href={downloadUrl}
            target="_blank"
            rel="noreferrer"
            onClick={(event) => event.stopPropagation()}
            className="pointer-events-auto inline-flex h-8 w-8 items-center justify-center rounded-full bg-surface-raised/95 text-text shadow-sm"
            aria-label="下载图片"
          >
            <Download className="h-3.5 w-3.5" />
          </a>
        </div>
      ) : null}
    </div>
  );
}
