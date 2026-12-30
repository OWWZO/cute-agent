import { useEffect, useState } from 'react';
import { SimpleTooltip } from "@/components/ui/tooltip";

import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';
import { ZoomableImage } from '@/components/ui/zoomable-image';
import { cn } from '@/lib/utils';
import { resolveFilePreviewKind, type FilePreviewKind } from '@/lib/filePreview/kinds';
import {
  extractHomePathFromContentUrl,
  isTicketlessContentUrl,
} from '@/utils/homePreviewUrl';
import { resolveFreshPreviewUrl } from '@/services/agentWorkspace';
import {
  Box,
  CircleAlert,
  Expand,
  ExternalLink,
  FileArchive,
  FileCode,
  FileSpreadsheet,
  FileText,
  Presentation,
} from 'lucide-react';

/** 终答 Markdown 内嵌图：点击放大预览 */
export const MarkdownImagePreview: CuteType.FC<{
  src: string;
  alt?: string;
  width?: number;
  height?: number;
  /** 会话身份：无票/旧票图片 stat 换新票重试，不直接降级链接。 */
  sessionId?: string;
}> = ({ src, alt, width, height, sessionId }) => {
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  const [freshSrc, setFreshSrc] = useState("");
  const [statTriedFor, setStatTriedFor] = useState("");
  useEffect(() => {
    setFailedSrc(null);
    setFreshSrc("");
  }, [src]);
  const homePath = extractHomePathFromContentUrl(src);
  // 无票 content URL 直连必 401（旧会话嵌图降级链接的根因）：
  // 有会话身份时先 stat 换新票；旧票加载失败同样 stat 重试一次，
  // stat 也失败才降级链接文本，不留破图。
  const needsFresh =
    Boolean(sessionId && homePath) &&
    (isTicketlessContentUrl(src) || failedSrc === src);
  useEffect(() => {
    if (!needsFresh || statTriedFor === src) {
      return;
    }
    setStatTriedFor(src);
    let cancelled = false;
    void resolveFreshPreviewUrl(sessionId || "", homePath).then((url) => {
      if (!cancelled && url) {
        setFreshSrc(url);
        setFailedSrc(null);
      } else if (!cancelled) {
        setFailedSrc(src);
      }
    });
    return () => {
      cancelled = true;
    };
  }, [needsFresh, src, statTriedFor, sessionId, homePath]);
  if (!src) {
    return null;
  }
  const effectiveSrc =
    freshSrc || (isTicketlessContentUrl(src) && sessionId ? "" : src);
  if (!effectiveSrc) {
    // stat 换票中：占位不破图、不闪链接。
    return <span className="markdown-media-image-root" aria-hidden="true" />;
  }
  if (failedSrc === effectiveSrc) {
    return (
      <a href={effectiveSrc} target="_blank" rel="noreferrer">
        {alt || effectiveSrc}
      </a>
    );
  }
  return (
    <span className="markdown-media-image-root">
      <ZoomableImage
        src={effectiveSrc}
        alt={alt || '图片'}
        width={width}
        height={height}
        className="markdown-media-image"
        onError={() => setFailedSrc(effectiveSrc)}
      />
    </span>
  );
};

const FILE_CARD_ICON_BY_KIND: Partial<
  Record<FilePreviewKind, typeof FileText>
> = {
  xlsx: FileSpreadsheet,
  csv: FileSpreadsheet,
  pptx: Presentation,
  model3d: Box,
  code: FileCode,
  html: FileCode,
  diff: FileCode,
  binary: FileArchive,
};

const fileLabelFromHref = (href: string) => {
  try {
    const pathname = /^[a-z][a-z0-9+.-]*:/i.test(href)
      ? new URL(href).pathname
      : href.split(/[?#]/)[0] || href;
    const leaf = pathname.split('/').filter(Boolean).pop() || '';
    return decodeURIComponent(leaf) || '文件';
  } catch {
    return '文件';
  }
};

/**
 * Markdown 图片语法指向非图片文件时的降级卡片。
 *
 * `![报告](report.pdf)` 交给 `<img>` 只会得到裂图；这里按真实文件类型渲染一张
 * 可打开的卡片，不 fetch 内容、不预加载，点击后由独立预览接手。
 */
export const MarkdownFileCard: CuteType.FC<{
  href: string;
  label?: string;
}> = ({ href, label }) => {
  if (!href) {
    return null;
  }
  const name = label?.trim() || fileLabelFromHref(href);
  const kind = resolveFilePreviewKind({ name, url: href });
  const Icon = FILE_CARD_ICON_BY_KIND[kind] || FileText;
  return (
    <SimpleTooltip label={name}>
      <a
        className="markdown-file-card my-1 inline-flex max-w-full items-center gap-2 rounded-lg border border-chat-border bg-chat-surface-muted px-3 py-2 text-ui-sm text-chat-text transition-colors hover:bg-chat-surface"
        href={href}
        target="_blank"
        rel="noreferrer"
      >
        <Icon className="h-4 w-4 shrink-0 text-chat-text-muted" />
        <span className="min-w-0 flex-1 truncate">{name}</span>
        <ExternalLink className="h-3.5 w-3.5 shrink-0 text-chat-text-muted" />
      </a>
    </SimpleTooltip>
  );
};

function resolveMediaErrorCopy(kind: 'video' | 'audio'): string {
  return kind === 'video'
    ? '无法播放该视频，请打开文件或下载后用本地播放器播放。'
    : '无法播放该音频，请打开文件或下载后用本地播放器播放。';
}

export const MarkdownMediaError: CuteType.FC<{
  kind: 'video' | 'audio';
  src: string;
}> = ({ kind, src }) => (
  <div
    role="status"
    className="my-1 flex max-w-full items-center gap-2 rounded-lg border border-chat-border bg-chat-surface-muted px-3 py-2 text-ui-sm text-chat-text-soft"
  >
    <CircleAlert className="h-4 w-4 shrink-0" />
    <span className="min-w-0 flex-1">{resolveMediaErrorCopy(kind)}</span>
    <a
      className="shrink-0 underline hover:text-chat-text"
      href={src}
      target="_blank"
      rel="noreferrer"
    >
      打开文件
    </a>
  </div>
);

/** 终答 Markdown 内嵌音视频：内联播放 + 放大预览 Modal */
export const MarkdownMediaPlayer: CuteType.FC<{
  kind: 'video' | 'audio';
  src: string;
  title?: string;
}> = ({ kind, src, title }) => {
  const [open, setOpen] = useState(false);
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  useEffect(() => {
    setFailedSrc(null);
  }, [src]);
  if (!src) {
    return null;
  }
  if (failedSrc === src) {
    return <MarkdownMediaError kind={kind} src={src} />;
  }

  // 内联与放大预览只差 class / autoPlay / title，统一在这里生成，避免四处各自维护。
  // 普通函数而非嵌套组件：不参与 React 生命周期，也不会引入额外的挂载点。
  const renderMedia = (preview: boolean) => {
    const mediaProps = {
      className: `markdown-media-${kind}${preview ? '-preview' : ''}`,
      src,
      controls: true,
      preload: 'metadata' as const,
      autoPlay: preview,
      title: preview ? undefined : title,
      onError: () => setFailedSrc(src),
    };
    return kind === 'video' ? <video {...mediaProps} /> : <audio {...mediaProps} />;
  };

  return (
    <>
      <div className="markdown-media-player-wrap">
        {renderMedia(false)}
        <SimpleTooltip label="放大预览">
          <button
            type="button"
            className="markdown-media-expand-btn"
            aria-label="放大预览"
            onClick={() => setOpen(true)}
          >
            <Expand className="h-3.5 w-3.5" />
          </button>
        </SimpleTooltip>
      </div>
      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent
          className={cn(
            "markdown-media-preview-modal",
            kind === "video"
              ? "max-w-[min(920px,96vw)]"
              : "max-w-[min(520px,94vw)]"
          )}
        >
          <DialogHeader>
            <DialogTitle>
              {title || (kind === "video" ? '视频预览' : '音频预览')}
            </DialogTitle>
          </DialogHeader>
          {/* DialogContent 只在打开时挂载子节点，无需再判断 open */}
          {renderMedia(true)}
        </DialogContent>
      </Dialog>
    </>
  );
};
