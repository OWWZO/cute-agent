import { cn } from "@/lib/utils";
import { copyToClipboard, downloadFile } from "@/utils";
import { toast } from "sonner";
import { toastErrorOnce, toastErrorWithRetry } from "@/lib/toastActions";
import React, { memo, useMemo, useState } from "react";
import ActionViewFrame from "./ActionViewFrame";
import { FilePreviewSwitch } from "../ActionPanel";
import { useBoolean, useMemoizedFn } from "ahooks";
import { Spinner } from "@/components/ui/spinner";
import { SearchField } from "@/components/ui/search-field";
import { Card, CardContent } from "@/components/ui/card";
import { Button } from "@/components/ui/button";
import { Separator } from "@/components/ui/separator";
import {
  isBinaryPreviewFileLike,
  isTextCopyableFileLike,
  resolveTaskFilePreviewKind,
} from "@/utils/taskArtifacts";
import {
  FileText,
  Download,
  Copy,
  FileSpreadsheet,
  FileCode,
  FileIcon,
  Presentation,
} from "lucide-react";
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from "@/components/ui/tooltip";
import {
  buildWorkspaceTree,
  workspaceFileKey,
  type WorkspaceFileItem,
} from "./workspaceFiles";
import WorkspaceFileTree from "./WorkspaceFileTree";

type FileItem = WorkspaceFileItem;

// 类型色统一走语义 token（ZCode 迁移要求：禁写死 hex / Tailwind 调色板）。
const getFileIcon = (type: string) => {
  switch (type) {
    case "csv":
    case "xlsx":
    case "xls":
      return <FileSpreadsheet className="h-4 w-4 text-success-text" />;
    case "html":
    case "code":
      return <FileCode className="h-4 w-4 text-brand" />;
    case "pdf":
      return <FileText className="h-4 w-4 text-destructive" />;
    case "ppt":
    case "pptx":
    case "pps":
    case "ppsx":
      return <Presentation className="h-4 w-4 text-warning" />;
    case "doc":
    case "docx":
      return <FileText className="h-4 w-4 text-brand" />;
    case "md":
    case "markdown":
    case "txt":
      return <FileText className="h-4 w-4 text-foreground-subtle" />;
    default:
      return <FileIcon className="h-4 w-4 text-foreground-subtlest" />;
  }
};

// --- 文件搜索与类型筛选 ---
type FileTypeFilter = "all" | "document" | "spreadsheet" | "presentation" | "code" | "image" | "other";

const FILE_TYPE_FILTERS: Array<{ key: FileTypeFilter; label: string }> = [
  {
    key: "all",
    label: "全部",
  },
  {
    key: "document",
    label: "文档",
  },
  {
    key: "spreadsheet",
    label: "表格",
  },
  {
    key: "presentation",
    label: "演示",
  },
  {
    key: "code",
    label: "代码",
  },
  {
    key: "image",
    label: "图片",
  },
  {
    key: "other",
    label: "其他",
  },
];

const getFileTypeGroup = (file: FileItem): FileTypeFilter => {
  const kind = resolveTaskFilePreviewKind(file);
  if (kind === "markdown" || kind === "pdf" || kind === "docx" || kind === "doc") {
    return "document";
  }
  if (kind === "text") {
    const ext = (file.type || file.name?.split(".").pop() || "").toLowerCase();
    return ext === "txt" ? "document" : "other";
  }
  if (kind === "xlsx" || kind === "csv") {
    return "spreadsheet";
  }
  if (kind === "pptx") {
    return "presentation";
  }
  if (kind === "code" || kind === "html") {
    return "code";
  }
  if (kind === "image" || kind === "svg") {
    return "image";
  }
  return "other";
};

const FileList: React.FC<{
  /** 会话文件清单（已由上层聚合）。 */
  filesOverride: FileItem[];
  activeFile?: CHAT.TFile;
  clearActiveFile?: () => void;
  /** 嵌入工作区浏览器时隐藏二级标题栏 */
  embedded?: boolean;
  /** 强制按源码视图打开（用于工作区「源码」分段） */
  forceSource?: boolean;
  /** 文本类预览取数失败通知宿主自动重验（stat 拿新票 URL）。 */
  onPreviewLoadError?: () => void;
}> = memo((props) => {
  const {
    filesOverride,
    clearActiveFile,
    activeFile,
    embedded = false,
    forceSource = false,
    onPreviewLoadError,
  } = props;

  const [activeItem, setActiveItem] = useState<string | undefined>();
  const [searchText, setSearchText] = useState("");
  const [typeFilter, setTypeFilter] = useState<FileTypeFilter>("all");
  const [copying, { setFalse: stopCopying, setTrue: startCopying }] = useBoolean(false);

  const clearActive = useMemoizedFn(() => {
    clearActiveFile?.();
    setActiveItem(undefined);
  });

  const { list: fileList, map: fileMap } = useMemo(() => {
    const list = filesOverride;
    const map = Object.fromEntries(
      list.map((item) => [workspaceFileKey(item), item])
    ) as Record<string, FileItem>;
    return {
      list,
      map,
    };
  }, [filesOverride]);

  const visibleFiles = useMemo(() => {
    const keyword = searchText.trim().toLowerCase();
    return fileList.filter((file) => {
      if (typeFilter !== "all" && getFileTypeGroup(file) !== typeFilter) {
        return false;
      }
      if (!keyword) {
        return true;
      }
      const name = (file.name || "").toLowerCase();
      const relativePath = (file.relativePath || "").toLowerCase();
      return name.includes(keyword) || relativePath.includes(keyword);
    });
  }, [fileList, searchText, typeFilter]);

  // 选中文件、复制状态变化不应重建目录树；只有可见文件集合变化时才重算。
  const treeNodes = useMemo(() => buildWorkspaceTree(visibleFiles), [visibleFiles]);

  const fileItem = activeFile || (activeItem ? fileMap[activeItem] : undefined);
  // 文件对象可能来自旧 artifact 行：上游漏标 missing 时，空 URL 同样不可预览。
  // 这里兜底成缺失态，避免把空 URL 交给 FilePreviewSwitch 抛异常。
  const missing =
    !!fileItem &&
    (("missing" in fileItem && Boolean(fileItem.missing)) ||
      (!fileItem.url && !fileItem.downloadUrl));
  const missingReason =
    fileItem && "missingReason" in fileItem ? fileItem.missingReason : undefined;
  const downloadUrl =
    fileItem && "downloadUrl" in fileItem ? fileItem.downloadUrl : undefined;
  const previewKind = fileItem ? resolveTaskFilePreviewKind(fileItem) : "unknown";
  const canCopyText = Boolean(fileItem && isTextCopyableFileLike(fileItem));
  const isBinaryFile = Boolean(fileItem && isBinaryPreviewFileLike(fileItem));

  const copy = useMemoizedFn(async () => {
    if (!fileItem?.url || !canCopyText) return;
    startCopying();
    try {
      const response = await fetch(fileItem.url);
      if (!response.ok) throw new Error("Network response was not ok");
      const data = await response.text();
      const ok = await copyToClipboard(data);
      if (ok) toast.success("复制成功");
      else toastErrorOnce("复制失败，请手动复制");
    } catch {
      toastErrorWithRetry("读取文件失败，未复制", () => void copy());
    } finally {
      stopCopying();
    }
  });

  // File List View
  if (!fileItem) {
    if (!fileList?.length) {
      return (
        <div className="flex h-full items-center justify-center">
          <Card className="w-64 bg-muted/15 py-8 shadow-none ring-0">
            <CardContent className="flex flex-col items-center justify-center py-0 text-center">
              <div className="mb-3 flex h-12 w-12 items-center justify-center rounded-full bg-hover">
                <FileText className="h-5 w-5 text-foreground-subtle" />
              </div>
              <p className="text-sm font-normal text-foreground">暂无文件</p>
              <p className="mt-1 text-xs text-foreground-subtle">任务生成的文件将在这里显示</p>
            </CardContent>
          </Card>
        </div>
      );
    }

    const hasActiveFilters = searchText.trim().length > 0 || typeFilter !== "all";

    return (
      <div className="flex h-full flex-col">
        <div className="flex flex-col gap-2 px-2 pt-2">
          <SearchField
            value={searchText}
            onValueChange={setSearchText}
            placeholder="搜索文件名或路径"
            aria-label="搜索文件"
            resultCount={searchText.trim() ? visibleFiles.length : undefined}
          />
          <div className="flex flex-wrap gap-1">
            {FILE_TYPE_FILTERS.map((filter) => {
              const active = filter.key === typeFilter;
              return (
                <button
                  key={filter.key}
                  type="button"
                  aria-pressed={active}
                  className={cn(
                    "shrink-0 rounded-full border px-2.5 py-1 text-xs font-normal transition-colors",
                    active
                      ? "border-chat-tab-active-border bg-chat-tab-active-bg text-chat-text"
                      : "border-chat-border bg-chat-surface text-chat-text-soft hover:border-chat-border-strong hover:text-chat-text"
                  )}
                  onClick={() => setTypeFilter(filter.key)}
                >
                  {filter.label}
                </button>
              );
            })}
          </div>
        </div>
        <div className="min-h-0 flex-1 overflow-auto [scrollbar-gutter:stable] p-2">
          {visibleFiles.length ? (
            <WorkspaceFileTree
              nodes={treeNodes}
              selectedFileKey={activeItem}
              onSelectFile={(file) => setActiveItem(workspaceFileKey(file))}
            />
          ) : (
            <div className="flex h-full flex-col items-center justify-center gap-2 px-2">
              <p className="text-center text-ui-sm text-foreground-subtle">
                {hasActiveFilters ? "没有匹配的文件" : "暂无文件"}
              </p>
              {hasActiveFilters ? (
                <button
                  type="button"
                  onClick={() => {
                    setSearchText("");
                    setTypeFilter("all");
                  }}
                  className="rounded-md px-2 py-1 text-ui-sm font-normal text-chat-accent transition-colors hover:bg-fill-2"
                >
                  清除筛选
                </button>
              ) : null}
            </div>
          )}
        </div>
      </div>
    );
  }

  // File Detail View
  if (missing) {
    return (
      <div className="flex h-full items-center justify-center">
        <Card className="w-72 bg-muted/15 py-8 shadow-none ring-0">
          <CardContent className="flex flex-col items-center justify-center py-0 text-center">
            <div className="mb-3 flex h-12 w-12 items-center justify-center rounded-full bg-hover">
              <FileText className="h-5 w-5 text-foreground-subtle" />
            </div>
            <p className="text-sm font-normal text-foreground">文件不可读取</p>
            <p className="mt-1 text-xs text-foreground-subtle">
              {missingReason || "引用资源不存在或已失效"}
            </p>
          </CardContent>
        </Card>
      </div>
    );
  }

  // File Detail View — 类型分派统一交给 FilePreviewSwitch（全项目唯一分派点）
  const renderContent = () => (
    <FilePreviewSwitch
      fileUrl={fileItem.url}
      fileName={fileItem.name}
      mimeType={fileItem.mimeType || fileItem.type}
      downloadUrl={downloadUrl || fileItem.url}
      missingReason={missingReason}
      artifactFiles={fileList}
      forceSource={forceSource}
      onLoadError={onPreviewLoadError}
      embedded={embedded}
    />
  );

  if (embedded) {
    const isSpreadsheet = previewKind === "xlsx" || previewKind === "csv";
    // 这些渲染器自带 ViewerPanelShell（含顶栏与滚动容器），外壳必须让位，否则会套出双层边框。
    const isSelfScrollingPreview =
      !forceSource &&
      Boolean(fileItem.url) &&
      (previewKind === "pptx" ||
        previewKind === "pdf" ||
        previewKind === "svg" ||
        previewKind === "markdown" ||
        previewKind === "video" ||
        previewKind === "audio");
    const isMedia =
      previewKind === "image" ||
      previewKind === "svg" ||
      previewKind === "pdf" ||
      previewKind === "model3d" ||
      previewKind === "xlsx" ||
      previewKind === "csv" ||
      previewKind === "pptx" ||
      previewKind === "html";
    // 源码类：全幅白底 + 行号高亮，不套文档卡片
    const isSourceCode = previewKind === "code" || previewKind === "diff";
    // 文档类（Markdown 等）走最后一个分支：对齐 ZCode
    // `previewPaneMarkdownContent.tsx:42,54` 的 `w-full h-full bg-background
    // overflow-auto` + `p-4` —— 内容直接铺在面板里，**不套卡片**。旧版的
    // `rounded-xl border + shadow` 会在已经带边框的面板里再画一圈线，
    // 属于「卡里套卡」的另一种形态。
    const contentShellClass = isSpreadsheet
      ? "min-h-0 flex-1 overflow-hidden bg-chat-surface"
      : isSelfScrollingPreview
        ? "min-h-0 flex-1 overflow-hidden"
        : isMedia || isSourceCode
          ? "min-h-0 flex-1 overflow-auto [scrollbar-gutter:stable] bg-chat-surface"
          : "mx-auto min-h-0 w-full max-w-[720px] flex-1 overflow-auto [scrollbar-gutter:stable] bg-chat-surface p-6 sm:p-8";

    return (
      <div className="flex h-full min-h-0 flex-col">
        <div className={contentShellClass}>{renderContent()}</div>
      </div>
    );
  }

  // 表格、PPTX、PDF 以及自带外壳的 SVG / Markdown / 音视频预览都需要撑满面板并自管滚动，
  // 不能套 h-full overflow-auto p-4。
  const isImmersiveDetail =
    previewKind === "csv" ||
    previewKind === "xlsx" ||
    (!forceSource &&
      Boolean(fileItem.url) &&
      (previewKind === "pptx" ||
        previewKind === "pdf" ||
        previewKind === "svg" ||
        previewKind === "markdown" ||
        previewKind === "video" ||
        previewKind === "audio"));

  return (
    <ActionViewFrame
      contentClassName={isImmersiveDetail ? "flex min-h-0 flex-col overflow-hidden bg-chat-surface/50" : "bg-chat-surface/50"}
      titleNode={
        <div className="flex min-w-0 items-center gap-2">
          {getFileIcon(fileItem.type)}
          <span className="truncate">{fileItem.name}</span>
        </div>
      }
      onClickTitle={clearActive}
    >
      <div className={isImmersiveDetail ? "flex h-full min-h-0 flex-col" : undefined}>
        <TooltipProvider>
          <div className="flex shrink-0 items-center justify-end gap-1 px-4 py-2">
            <Tooltip>
              <TooltipTrigger asChild>
                <Button
                  variant="ghost"
                  size="icon"
                  className="h-8 w-8 text-foreground-subtle hover:text-foreground"
                  onClick={() =>
                    downloadFile(
                      downloadUrl || fileItem.url || "",
                      fileItem.name
                    )
                  }
                >
                  <Download className="h-4 w-4" />
                </Button>
              </TooltipTrigger>
              <TooltipContent>
                <p>下载</p>
              </TooltipContent>
            </Tooltip>

            {canCopyText && !isBinaryFile && (
              <Tooltip>
                <TooltipTrigger asChild>
                  <Button
                    variant="ghost"
                    size="icon"
                    className="h-8 w-8 text-foreground-subtle hover:text-foreground"
                    onClick={copy}
                    disabled={copying}
                  >
                    {copying ? (
                      <Spinner className="h-4 w-4 text-action" />
                    ) : (
                      <Copy className="h-4 w-4" />
                    )}
                  </Button>
                </TooltipTrigger>
                <TooltipContent>
                  <p>复制</p>
                </TooltipContent>
              </Tooltip>
            )}
          </div>
        </TooltipProvider>

        <Separator className="shrink-0 bg-surface-hover" />

        <div
          className={
            isImmersiveDetail
              ? "min-h-0 flex-1 overflow-hidden"
              : "h-full overflow-auto p-4"
          }
        >
          {renderContent()}
        </div>
      </div>
    </ActionViewFrame>
  );
});

FileList.displayName = "FileList";

export default FileList;
