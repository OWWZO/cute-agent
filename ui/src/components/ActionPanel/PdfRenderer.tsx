import React, { Suspense, lazy, useEffect, useMemo, useState } from "react";
import { downloadFile } from "@/utils";
import { normalizeFileUrlForBrowser } from "@/utils/fileUrl";
import DocumentFallback from "./DocumentFallback";
import { cn } from "@/lib/utils";

// react-pdf（含 pdf.js 与 worker）体积较大，懒加载让它只在首次打开 PDF 预览时进入 bundle，
// 不拖慢没有用到 PDF 的会话的启动（对齐 ZCode previewPanePdfContent 的做法）。
const PdfViewer = lazy(() => import("./PdfViewer"));

interface PdfRendererProps {
  fileUrl: string;
  fileName?: string;
  downloadUrl?: string;
  missingReason?: string;
  hideChrome?: boolean;
  className?: string;
}

const resolveLoadError = (error: unknown) => {
  const message = error instanceof Error ? error.message : String(error || "");
  return message || "引用资源不存在或已失效";
};

/**
 * PDF 预览适配层：负责加载 / 失败态。
 * 阅读器是 <PdfViewer>（连续滚动 + 左侧缩略图栏 + 顶部工具条），
 * 文件名 / 下载 / 打印都归它的工具条管，这里不再重复渲染头部。
 *
 * 文档地址直接交给 pdf.js：预览接口的 FileResponse 支持 Range（206），
 * pdf.js 会按页/分段拉取，首屏只等第一段，而不是等整档下载完。
 */
const PdfRenderer: React.FC<PdfRendererProps> = React.memo((props) => {
  const {
    fileUrl,
    fileName,
    downloadUrl,
    missingReason,
    hideChrome = false,
    className,
  } = props;

  const resolvedUrl = useMemo(
    () => normalizeFileUrlForBrowser(fileUrl || ""),
    [fileUrl]
  );
  const resolvedDownload = useMemo(
    () =>
      normalizeFileUrlForBrowser(downloadUrl || fileUrl || "") || resolvedUrl,
    [downloadUrl, fileUrl, resolvedUrl]
  );

  const displayName = fileName || "document.pdf";

  // 切换文档时清掉上一份的加载错误，避免沿用旧文件的失败态。
  const [loadError, setLoadError] = useState<Error | null>(null);
  useEffect(() => {
    setLoadError(null);
  }, [resolvedUrl]);

  const shellClass = cn(
    "relative flex h-full w-full min-h-0 flex-col overflow-hidden bg-background",
    !hideChrome && "rounded-xl border border-border",
    className
  );

  if (missingReason || !resolvedUrl) {
    return (
      <DocumentFallback
        label="PDF"
        title="PDF 不可预览"
        description={missingReason || "引用资源不存在或已失效"}
        fileName={fileName}
        downloadUrl={resolvedDownload}
        className={className}
        type="error"
      />
    );
  }

  if (loadError) {
    return (
      <DocumentFallback
        label="PDF"
        title="PDF 不可预览"
        description={resolveLoadError(loadError)}
        fileName={fileName}
        downloadUrl={resolvedDownload}
        className={className}
        type="error"
      />
    );
  }

  return (
    <div className={shellClass}>
      {/* 这个 Suspense 承载 PdfViewer 的动态 import（react-pdf 体积大，按需加载）；
          文档自身的加载态由 PdfViewer 内部的 <Document loading> 承载。 */}
      <Suspense
        fallback={
          <div className="flex min-h-0 flex-1 items-center justify-center text-ui-base text-foreground-subtle">
            正在加载 PDF…
          </div>
        }
      >
        <PdfViewer
          source={resolvedUrl}
          fileUrl={resolvedUrl}
          // 面板自己已经有文件名 / 下载入口时（工作区文件 tab 的 embedded 形态）不再重复。
          fileName={hideChrome ? undefined : displayName}
          onDownload={
            hideChrome || !resolvedDownload
              ? undefined
              : () => downloadFile(resolvedDownload, fileName)
          }
          onLoadError={setLoadError}
          className="min-h-0 flex-1"
        />
      </Suspense>
    </div>
  );
});

PdfRenderer.displayName = "PdfRenderer";

export default PdfRenderer;
