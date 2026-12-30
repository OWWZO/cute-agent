import { useEffect, useState } from "react";
import { ChevronRight, ImageIcon, X } from "lucide-react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { isImageFileLike } from "@/utils/taskArtifacts";
import { toFilePreviewUrl } from "@/utils/fileUrl";
import { isTicketlessContentUrl } from "@/utils/homePreviewUrl";
import { resolveFreshPreviewUrl } from "@/services/agentWorkspace";
import { cn } from "@/lib/utils";
import { staggerDelay } from "@/lib/motion";
import {
  FILE_KIND_TONE,
  type FileKind,
  resolveFileExtension,
  resolveFileKind,
} from "@/utils/fileKind";

type Props = {
  files?: CHAT.TFile[];
  /** 会话身份：缩略图旧票/无票时 stat 换新票重试。 */
  sessionId?: string;
  preview?: boolean;
  remove?: (index: number) => void;
  review?: (file: CHAT.TFile) => void;
  showWorkspaceFilesEntry?: boolean;
  onOpenWorkspaceFiles?: () => void;
};

function AllFilesIcon() {
  return (
    <svg viewBox="0 0 40 40" className="size-10" fill="none" aria-hidden="true">
      <rect
        x="11"
        y="7"
        width="16"
        height="20"
        rx="2.5"
        className="fill-surface-hover stroke-border"
      />
      <rect
        x="9"
        y="10"
        width="18"
        height="20"
        rx="2.5"
        className="fill-card stroke-border"
      />
      <path
        d="M7 18.2c0-1.2.9-2.2 2.1-2.2h5.4c.5 0 .9-.2 1.2-.6l.9-1.1c.3-.4.8-.6 1.3-.6h10.2c1.2 0 2.1 1 2.1 2.2V29c0 1.5-1.2 2.7-2.7 2.7H9.7C8.2 31.7 7 30.5 7 29V18.2z"
        className="fill-hover stroke-border"
      />
    </svg>
  );
}

function WorkspaceFilesEntry({ onOpen }: { onOpen?: () => void }) {
  return (
    <button
      type="button"
      className="group flex w-full items-center gap-3 rounded-xl border border-card-border bg-surface px-3.5 py-3 text-left transition-colors hover:bg-surface-hover"
      onClick={() => onOpen?.()}
    >
      <span className="flex size-10 shrink-0 items-center justify-center">
        <AllFilesIcon />
      </span>
      <div className="min-w-0 flex-1">
        <div className="truncate text-ui-base font-normal text-foreground">
          全部文件
        </div>
        <div className="mt-0.5 truncate text-ui-sm text-foreground-subtle">
          查看或下载文件
        </div>
      </div>
      <span className="inline-flex h-8 shrink-0 items-center rounded-lg border border-card-border bg-card px-3.5 text-ui-sm font-normal text-foreground transition-colors group-hover:bg-hover">
        预览
      </span>
    </button>
  );
}

/** Attachment 列表把 py 并入 code 展示。 */
function resolveKind(file: CHAT.TFile): FileKind {
  if (isImageFileLike(file)) {
    return "img";
  }
  const kind = resolveFileKind(file.type, file.name);
  return kind === "py" ? "code" : kind;
}

function typeLabel(file: CHAT.TFile, kind: FileKind): string {
  const ext = resolveFileExtension(file.type, file.name).toUpperCase();
  const base = (() => {
    switch (kind) {
      case "img":
        return `Image · ${ext || "PNG"}`;
      case "xlsx":
        return `Spreadsheet · ${ext || "XLSX"}`;
      case "md":
        return `Document · ${ext || "MD"}`;
      case "html":
        return "Web page · HTML";
      case "pdf":
        return "Document · PDF";
      case "css":
        return "样式文件 · CSS";
      case "code":
        return `Code · ${ext || "FILE"}`;
      default:
        return ext ? `File · ${ext}` : "File";
    }
  })();
  // 副标题给「类型 · 所在目录」：旧实现拿去扩展名文件名/完整
  // 路径充数（report.md 下显示 report、chart 显示截断路径），
  // 与标题重复且无信息量。目录只取父目录名，短而可辨。
  const dir = parentDirName(file);
  return dir ? `${base} · ${dir}` : base;
}

function parentDirName(file: CHAT.TFile): string {
  const path = (file.homePath || file.relativePath || file.originFileName || "")
    .replace(/\\/g, "/");
  const segments = path.split("/").filter(Boolean);
  return segments.length >= 2 ? segments[segments.length - 2] : "";
}

function displayTitle(file: CHAT.TFile): string {
  const name = (file.name || "").replace(/\\/g, "/");
  return name.split("/").filter(Boolean).pop() || "未命名文件";
}

function FileThumb({
  file,
  kind,
  sessionId,
  className,
  imageClassName,
  badgeClassName,
  imageIconClassName,
}: {
  file: CHAT.TFile;
  kind: FileKind;
  sessionId?: string;
  className: string;
  imageClassName: string;
  badgeClassName?: string;
  imageIconClassName?: string;
}) {
  // 缩略图只用预览地址：file.url 可能是旧快照 / 下载地址（下载
  // 响应进 <img> 必破图）；缺失或加载失败降级图标，不留破图。
  const thumbSrc =
    !file.missing && isImageFileLike(file)
      ? toFilePreviewUrl(file.previewUrl || file.url || file.downloadUrl || "")
      : "";
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  const [freshSrc, setFreshSrc] = useState("");
  const [statTriedFor, setStatTriedFor] = useState("");
  useEffect(() => {
    setFailedSrc(null);
    setFreshSrc("");
  }, [thumbSrc]);
  const homePath = file.homePath || file.relativePath || file.originFileName || "";
  // 无票 content URL 直连必 401、旧票签名已过期必失败：有会话
  // 身份时先 stat 换新票再渲染，不先破图再降级通用图标。
  const needsFresh =
    Boolean(sessionId && homePath) &&
    (isTicketlessContentUrl(thumbSrc) || failedSrc === thumbSrc);
  useEffect(() => {
    if (!needsFresh || !thumbSrc || statTriedFor === thumbSrc) {
      return;
    }
    setStatTriedFor(thumbSrc);
    let cancelled = false;
    void resolveFreshPreviewUrl(sessionId || "", homePath).then((url) => {
      if (!cancelled && url) {
        setFreshSrc(toFilePreviewUrl(url));
        setFailedSrc(null);
      }
    });
    return () => {
      cancelled = true;
    };
  }, [needsFresh, thumbSrc, statTriedFor, sessionId, homePath]);
  const effectiveSrc =
    freshSrc || (isTicketlessContentUrl(thumbSrc) && sessionId ? "" : thumbSrc);
  return (
    <span
      className={cn(
        "flex shrink-0 items-center justify-center rounded-lg",
        className,
        FILE_KIND_TONE
      )}
    >
      {effectiveSrc && failedSrc !== effectiveSrc ? (
        <img
          src={effectiveSrc}
          alt=""
          loading="lazy"
          decoding="async"
          onError={() => setFailedSrc(effectiveSrc)}
          className={cn("rounded-lg object-cover", imageClassName)}
        />
      ) : kind === "img" && imageIconClassName ? (
        <ImageIcon className={imageIconClassName} strokeWidth={1.6} />
      ) : (
        <KindBadge kind={kind} className={badgeClassName} />
      )}
    </span>
  );
}

function FileMeta({
  file,
  kind,
  className,
  titleClassName,
  subtitleClassName,
}: {
  file: CHAT.TFile;
  kind: FileKind;
  className?: string;
  titleClassName: string;
  subtitleClassName: string;
}) {
  return (
    <div className={cn("min-w-0", className)}>
      <div className={cn("truncate", titleClassName)}>{displayTitle(file)}</div>
      <div className={cn("truncate", subtitleClassName)}>
        {typeLabel(file, kind)}
      </div>
    </div>
  );
}

function KindBadge({ kind, className }: { kind: FileKind; className?: string }) {
  // 对齐 ClawsGO：X / T / 图片图标字母角标
  if (kind === "xlsx") {
    return (
      <span className={cn("text-ui-base font-semibold", className)}>
        X
      </span>
    );
  }
  if (kind === "md" || kind === "pdf" || kind === "file" || kind === "css") {
    return (
      <span className={cn("text-ui-base font-semibold", className)}>
        T
      </span>
    );
  }
  if (kind === "html" || kind === "code") {
    return (
      <span className={cn("text-ui-sm font-semibold", className)}>
        &lt;/&gt;
      </span>
    );
  }
  return <ImageIcon className={cn("size-5", className)} strokeWidth={1.6} />;
}

const AttachmentList: CuteType.FC<Props> = (props) => {
  const {
    files,
    sessionId,
    preview,
    remove,
    review,
    showWorkspaceFilesEntry,
    onOpenWorkspaceFiles,
  } = props;
  const attachmentList = Array.isArray(files) ? files : [];

  if (!preview && !attachmentList.length) {
    return null;
  }

  // 交付态：重点文件主卡 + 其余 mini chips；工作区其余文件收成一张入口卡
  if (preview) {
    if (!attachmentList.length && !showWorkspaceFilesEntry) {
      return null;
    }
    const [primary, ...rest] = attachmentList;
    const primaryKind = primary ? resolveKind(primary) : null;

    return (
      <div className="mt-3.5 flex w-full max-w-full flex-col gap-2">
        {primary && primaryKind ? (
          <>
            <button
              type="button"
              className="cute-delivery-in group flex w-full items-center gap-3 rounded-xl bg-card px-4 py-3.5 text-left shadow-sm transition-[background-color,box-shadow] duration-[var(--duration-base)] ease-out hover:bg-surface-hover hover:shadow-md focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] active:scale-[0.995] motion-reduce:transition-none motion-reduce:active:scale-100"
              onClick={() => review?.(primary)}
            >
              <FileThumb
                sessionId={sessionId}
                file={primary}
                kind={primaryKind}
                className="size-10"
                imageClassName="size-10"
              />
              <FileMeta
                file={primary}
                kind={primaryKind}
                className="flex-1"
                titleClassName="text-ui-base font-normal text-foreground"
                subtitleClassName="mt-0.5 text-ui-sm text-foreground-subtle"
              />
              <span className="inline-flex h-8 shrink-0 items-center gap-1 rounded-full bg-hover px-3 text-ui-sm font-normal text-foreground transition-colors group-hover:bg-selected group-hover:text-chat-accent">
                打开
                <ChevronRight className="size-3.5" strokeWidth={2} />
              </span>
            </button>

            {rest.length > 0 ? (
              <div className="flex w-full flex-wrap gap-2">
                {rest.map((file, index) => {
                  const kind = resolveKind(file);
                  return (
                    <SimpleTooltip
                      key={`${file.resourceKey || file.name}-${index}`}
                      label={file.name}
                    >
                    <button
                      type="button"
                      className="cute-delivery-in flex min-w-0 max-w-[calc(33.33%-6px)] flex-[1_1_140px] items-center gap-2 rounded-xl border border-card-border bg-surface px-2.5 py-2 text-left transition-colors hover:bg-surface-hover"
                      style={{ animationDelay: `${staggerDelay(index + 1)}s` }}
                      onClick={() => review?.(file)}
                    >
                      <FileThumb
                        sessionId={sessionId}
                        file={file}
                        kind={kind}
                        className="size-7"
                        imageClassName="size-7"
                        badgeClassName="text-ui-sm"
                        imageIconClassName="size-3.5"
                      />
                      <FileMeta
                        file={file}
                        kind={kind}
                        titleClassName="text-ui-sm font-normal leading-tight text-foreground"
                        subtitleClassName="mt-0.5 text-ui-sm text-foreground-subtle"
                      />
                    </button>
                    </SimpleTooltip>
                  );
                })}
              </div>
            ) : null}
          </>
        ) : null}
        {showWorkspaceFilesEntry ? (
          <WorkspaceFilesEntry onOpen={onOpenWorkspaceFiles} />
        ) : null}
      </div>
    );
  }

  // 输入态附件：紧凑可删除
  return (
    <div className="flex w-full flex-wrap gap-2">
      {attachmentList.map((file, index) => {
        const kind = resolveKind(file);
        return (
          <div
            key={`${file.resourceKey || file.name}-${index}`}
            className="group relative flex max-w-sm items-center gap-2 rounded-xl border border-card-border bg-surface px-2.5 py-2"
          >
            <FileThumb
              sessionId={sessionId}
              file={file}
              kind={kind}
              className="size-8"
              imageClassName="size-8"
              badgeClassName="text-ui-sm"
            />
            <FileMeta
              file={file}
              kind={kind}
              className="flex-1"
              titleClassName="text-ui-base font-normal text-foreground"
              subtitleClassName="text-ui-sm text-foreground-subtle"
            />
            {remove ? (
              <button
                type="button"
                className="absolute -right-1.5 -top-1.5 flex size-5 items-center justify-center rounded-full border border-card-border bg-card text-foreground-subtle opacity-0 shadow-sm transition-opacity before:absolute before:-inset-1 before:content-[''] group-hover:opacity-100 group-focus-within:opacity-100 focus-visible:opacity-100 hover:text-foreground [@media(hover:none)]:opacity-100"
                onClick={(e) => {
                  e.stopPropagation();
                  remove(index);
                }}
                aria-label="移除附件"
              >
                <X className="size-3" />
              </button>
            ) : null}
          </div>
        );
      })}
    </div>
  );
};

export default AttachmentList;
