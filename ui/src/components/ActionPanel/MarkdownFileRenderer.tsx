import React, { useEffect, useMemo, useRef, useState } from "react";
import { useRequest } from "ahooks";
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { CircleAlert, Download } from "lucide-react";
import { downloadFile } from "@/utils";
import { isSafeBrowserUrl, normalizeFileUrlForBrowser } from "@/utils/fileUrl";
import { ViewerPanelShell } from "@/components/ui/viewer-panel-shell";
import MarkdownRenderer from "./MarkdownRenderer";
import MarkdownSelectionMenu from "./MarkdownSelectionMenu";
import SourceCodeView from "./SourceCodeView";
import PreviewModeToggle, { type PreviewViewMode } from "./PreviewModeToggle";
import Loading from "./Loading";

const LOADING_CLASS = "mr-32";
const ERROR_CLASS =
  "m-6 min-w-[260px] max-w-[calc(100%-48px)] [&_[data-slot=alert-description]]:break-words [&_[data-slot=alert-description]]:whitespace-normal";

/** 取不到文件时的统一文案：网络失败、空 URL、后端标记缺失共用。 */
const MISSING_RESOURCE_MESSAGE = "引用资源不存在或已失效";

/** 文本预览上限：超过 2 MB 的 Markdown 不应整块进内存。 */
const MAX_MARKDOWN_PREVIEW_BYTES = 2 * 1024 * 1024;

const BINARY_MIME_PREFIXES = ["image/", "audio/", "video/"];
const BINARY_MIME_TYPES = new Set([
  "application/octet-stream",
  "binary/octet-stream",
  "application/binary",
  "application/pdf",
  "application/zip",
  "application/x-zip-compressed",
]);

const isBinaryContentType = (contentType: string | null) => {
  const mime = (contentType || "").split(";", 1)[0]?.trim().toLowerCase() || "";
  if (!mime) return false;
  return (
    BINARY_MIME_PREFIXES.some((prefix) => mime.startsWith(prefix)) ||
    BINARY_MIME_TYPES.has(mime)
  );
};

const assertMarkdownPreviewSize = (contentLength: string | null) => {
  const declared = Number(contentLength);
  if (Number.isFinite(declared) && declared > MAX_MARKDOWN_PREVIEW_BYTES) {
    throw new Error("文件过大（超过 2 MB），无法预览");
  }
};

interface MarkdownFileRendererProps {
  fileUrl: string;
  fileName?: string;
  downloadUrl?: string;
  missingReason?: string;
  hideChrome?: boolean;
  className?: string;
  /**
   * 同工作区文件清单。Markdown 里的相对引用先按「文档目录 + 引用」精确匹配，
   * 未命中再按工作区路径兜底，最后才退回「以文档自身 URL 为基准」。
   */
  artifactFiles?: CHAT.TFile[];
  /** 取数失败通知宿主自动重验（stat 拿新票 URL），不传则只显错误卡。 */
  onLoadError?: () => void;
}

const resolveFetchError = (error: unknown) => {
  const message = error instanceof Error ? error.message : String(error || "");
  if (
    message.includes("Failed to fetch") ||
    message.includes("Network response was not ok") ||
    message.includes("NetworkError")
  ) {
    return MISSING_RESOURCE_MESSAGE;
  }
  return message || MISSING_RESOURCE_MESSAGE;
};

/**
 * Markdown 文件预览：渲染 / 源码双模式。
 *
 * - 渲染模式复用 `MarkdownRenderer`（GFM、mermaid、代码高亮、按需数学公式），
 *   并挂上「选中正文 → 加入聊天」（`MarkdownSelectionMenu`）；
 * - 源码模式复用 `SourceCodeView`（markdown 高亮 + 行号 + 行选择评论）。
 *
 * 与 `MarkdownRenderer` 的分工：后者只负责「把 markdown 渲染成 HTML」，
 * 流式聊天与文件预览共用；本组件负责「文件级」的取数、双模式切换与外壳。
 */
const MarkdownFileRenderer: CuteType.FC<MarkdownFileRendererProps> = React.memo((props) => {
  const {
    fileUrl,
    fileName,
    downloadUrl,
    missingReason,
    hideChrome = false,
    className,
    artifactFiles,
    onLoadError,
  } = props;

  const [mode, setMode] = useState<PreviewViewMode>("preview");
  const markdownRootRef = useRef<HTMLDivElement | null>(null);

  const resolvedUrl = useMemo(
    () => normalizeFileUrlForBrowser(fileUrl || ""),
    [fileUrl]
  );
  const resolvedDownload = useMemo(
    () => normalizeFileUrlForBrowser(downloadUrl || fileUrl || "") || resolvedUrl,
    [downloadUrl, fileUrl, resolvedUrl]
  );
  const safeDownload = useMemo(
    () =>
      isSafeBrowserUrl(resolvedDownload, ["http:", "https:", "blob:"])
        ? resolvedDownload
        : "",
    [resolvedDownload]
  );

  const { data: content, loading, error } = useRequest(
    async () => {
      if (missingReason) throw new Error(missingReason);
      if (!resolvedUrl) throw new Error(MISSING_RESOURCE_MESSAGE);
      const response = await fetch(resolvedUrl);
      if (!response.ok) throw new Error("Network response was not ok");
      const contentType = response.headers.get("content-type");
      if (isBinaryContentType(contentType)) {
        throw new Error("当前文件不是文本格式，无法预览");
      }
      assertMarkdownPreviewSize(response.headers.get("content-length"));
      const text = await response.text();
      if (new TextEncoder().encode(text).byteLength > MAX_MARKDOWN_PREVIEW_BYTES) {
        throw new Error("文件过大（超过 2 MB），无法预览");
      }
      return text;
    },
    { refreshDeps: [resolvedUrl, missingReason] }
  );

  const displayError = error ? resolveFetchError(error) : null;

  // 取数失败不长期缓存：通知宿主 stat 重验拿新 URL 自动重试一次
  // （防循环守卫在宿主）。missingReason 是上游已判定缺失，不重复重验。
  useEffect(() => {
    if (error && !missingReason) {
      onLoadError?.();
    }
  }, [error, missingReason, onLoadError]);

  return (
    <ViewerPanelShell
      label="MD"
      subtitle={fileName || "Markdown 预览"}
      className={className}
      hideHeader={hideChrome}
      headerRight={
        <>
          <PreviewModeToggle mode={mode} onChange={setMode} />
          {safeDownload ? (
            <Button variant="ghost" size="sm" onClick={() => downloadFile(safeDownload, fileName)}>
              <Download className="h-3.5 w-3.5" />
              下载
            </Button>
          ) : null}
        </>
      }
      bodyClassName="min-h-0 flex-1 p-0"
    >
      {loading ? (
        <div className="flex h-full min-h-[240px] items-center justify-center">
          <Loading className={LOADING_CLASS} />
        </div>
      ) : displayError ? (
        <div className="p-4">
          <Alert variant="destructive" className={ERROR_CLASS}>
            <CircleAlert />
            <AlertTitle>Markdown 不可读取</AlertTitle>
            <AlertDescription>{displayError}</AlertDescription>
          </Alert>
        </div>
      ) : mode === "source" ? (
        <SourceCodeView code={content || ""} language="markdown" sourcePath={fileName} />
      ) : (
        <div
          ref={markdownRootRef}
          className="chat-dialogue h-full min-h-0 overflow-auto bg-chat-surface"
        >
          <div className="mx-auto max-w-[720px] px-6 py-6 sm:px-8">
            <MarkdownRenderer
              markDownContent={content || ""}
              artifactFiles={artifactFiles}
              baseUrl={resolvedUrl}
              rewriteBareRefs={false}
              className="chat-markdown conclusion-markdown"
            />
          </div>
          <MarkdownSelectionMenu rootRef={markdownRootRef} sourcePath={fileName} />
        </div>
      )}
    </ViewerPanelShell>
  );
});

MarkdownFileRenderer.displayName = "MarkdownFileRenderer";

export default MarkdownFileRenderer;
