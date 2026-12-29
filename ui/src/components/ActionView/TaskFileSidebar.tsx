import { memo, useMemo, useState, type ReactNode } from "react";
import { Spinner } from "@/components/ui/spinner";
import { ArrowLeft, Copy, Download, Link2, RefreshCw } from "lucide-react";
import {
  buildWorkspaceTree,
  collectWorkspaceFiles,
  collectWorkspaceTreeFiles,
  workspaceFileKey,
  workspaceRelativePath,
  type WorkspaceFileItem,
} from "./workspaceFiles";
import WorkspaceFileTree from "./WorkspaceFileTree";
import { useWorkspaceDirectoryBrowser } from "./useWorkspaceDirectoryBrowser";
import { agentFileApi } from "@/services/agentFile";
import { copyToClipboard } from "@/utils";
import { toast } from "sonner";
import { toastErrorOnce, toastErrorWithRetry } from "@/lib/toastActions";

type ToolbarButtonProps = {
  label: string;
  onClick?: () => void;
  disabled?: boolean;
  children: ReactNode;
};

/** 侧栏工具条按钮：统一尺寸 / 颜色 / 禁用态，title 与 aria-label 同源。 */
function ToolbarButton({ label, onClick, disabled, children }: ToolbarButtonProps) {
  return (
    <button
      type="button"
      className="inline-flex h-7 w-7 items-center justify-center rounded-md text-chat-text-muted transition-colors hover:bg-sidebar-hover hover:text-chat-text disabled:opacity-40"
      title={label}
      aria-label={label}
      disabled={disabled}
      onClick={onClick}
    >
      {children}
    </button>
  );
}

type TaskFileSidebarProps = {
  /** 会话文件清单（已由上层聚合）。 */
  files?: CHAT.TFile[];
  selectedFileKey?: string;
  sessionId?: string;
  /** 该会话恢复的展开目录集（刷新恢复，见 filePanelStateStorage）。 */
  initialExpandedPaths?: readonly string[];
  onExpandedPathsChange?: (paths: string[]) => void;
  onSelectFile?: (file: WorkspaceFileItem) => void;
  onBack: () => void;
  onRefresh?: () => void;
};

const TaskFileSidebar = memo(function TaskFileSidebar(props: TaskFileSidebarProps) {
  const {
    files: sessionFiles,
    selectedFileKey,
    sessionId,
    initialExpandedPaths,
    onExpandedPathsChange,
    onSelectFile,
    onBack,
    onRefresh,
  } = props;
  const fallbackFiles = useMemo(
    () => collectWorkspaceFiles(sessionFiles),
    [sessionFiles]
  );
  const browser = useWorkspaceDirectoryBrowser({
    sessionId,
    enabled: Boolean(sessionId),
    initialExpandedPaths,
    onExpandedPathsChange,
  });
  const useBrowser = Boolean(sessionId);
  const fallbackTree = useMemo(
    () => buildWorkspaceTree(fallbackFiles),
    [fallbackFiles]
  );
  const tree = useBrowser ? browser.nodes : fallbackTree;
  const files = useMemo(() => {
    if (!useBrowser) {
      return fallbackFiles;
    }
    const merged = new Map<string, WorkspaceFileItem>();
    for (const file of [
      ...collectWorkspaceTreeFiles(browser.nodes),
      ...fallbackFiles,
    ]) {
      const key = workspaceFileKey(file);
      if (key && !merged.has(key)) {
        merged.set(key, file);
      }
    }
    return [...merged.values()];
  }, [browser.nodes, fallbackFiles, useBrowser]);
  const [archiving, setArchiving] = useState(false);

  const resolveSelected = () =>
    files.find((item) => workspaceFileKey(item) === selectedFileKey) || files[0];

  const handleCopySelectedLink = async () => {
    const selected = resolveSelected();
    const url = selected?.downloadUrl || selected?.url;
    if (!url) {
      toast.warning("暂无可复制链接");
      return;
    }
    const ok = await copyToClipboard(url);
    if (!ok) {
      toastErrorOnce("复制失败");
      return;
    }
    toast.success("链接已复制");
  };

  const handleCopySelectedPath = async () => {
    const selected = resolveSelected();
    const path = selected ? workspaceRelativePath(selected) || selected.name : "";
    if (!path) {
      toast.warning("暂无文件");
      return;
    }
    const ok = await copyToClipboard(path);
    if (!ok) {
      toastErrorOnce("复制失败");
      return;
    }
    toast.success("路径已复制");
  };

  const handleDownloadAll = async () => {
    if (!sessionId) {
      toast.warning("当前没有会话");
      return;
    }
    if (!files.length) {
      toast.warning("当前会话暂无文件");
      return;
    }
    setArchiving(true);
    try {
      await agentFileApi.downloadWorkspaceArchive(sessionId);
      toast.success("已开始下载工作区");
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "工作区打包失败", () => void handleDownloadAll());
    } finally {
      setArchiving(false);
    }
  };

  const handleRefresh = async () => {
    if (useBrowser) {
      await browser.refreshLoadedDirectories();
    }
    onRefresh?.();
  };

  const showRootLoading =
    useBrowser && !browser.rootLoaded && browser.rootLoading && !tree.length;
  const showRootError =
    useBrowser &&
    !browser.rootLoaded &&
    Boolean(browser.rootError) &&
    !tree.length;

  return (
    <div className="flex h-full min-h-0 flex-col">
      <div className="flex shrink-0 items-center justify-between gap-2 px-3 pb-2 pt-1">
        <div className="text-ui-caption font-normal text-chat-text">全部文件</div>
        <div className="flex items-center gap-0.5">
          <ToolbarButton
            label="下载全部"
            disabled={archiving || !files.length}
            onClick={() => void handleDownloadAll()}
          >
            <Download className="h-3.5 w-3.5" />
          </ToolbarButton>
          <ToolbarButton
            label="复制链接"
            onClick={() => void handleCopySelectedLink()}
          >
            <Link2 className="h-3.5 w-3.5" />
          </ToolbarButton>
          <ToolbarButton
            label="复制路径"
            onClick={() => void handleCopySelectedPath()}
          >
            <Copy className="h-3.5 w-3.5" />
          </ToolbarButton>
          <ToolbarButton
            label="刷新"
            disabled={!useBrowser && !onRefresh}
            onClick={() => void handleRefresh()}
          >
            <RefreshCw className="h-3.5 w-3.5" />
          </ToolbarButton>
        </div>
      </div>

      <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto px-2 pb-2">
        {showRootLoading ? (
          <div className="flex h-full min-h-32 flex-col items-center justify-center gap-2 px-4 text-center text-ui-sm text-foreground-subtle">
            <Spinner className="size-4" />
            <span>正在加载工作区文件…</span>
          </div>
        ) : showRootError ? (
          <div className="flex h-full min-h-32 flex-col items-center justify-center gap-2 px-4 text-center text-ui-sm text-foreground-subtle">
            <span className="break-words text-destructive">
              工作区文件加载失败：{browser.rootError}
            </span>
            <button
              type="button"
              className="rounded-lg border border-line px-3 py-1.5 text-ui-sm text-foreground transition-colors hover:bg-surface-hover"
              onClick={() => void browser.refreshDirectory("")}
            >
              重试
            </button>
          </div>
        ) : (
          <>
            {useBrowser && browser.rootError ? (
              <div className="mb-2 rounded-lg border border-warning-bd bg-warning-soft px-2 py-1.5 text-ui-sm text-warning">
                目录刷新失败：{browser.rootError}
              </div>
            ) : null}
            <WorkspaceFileTree
              nodes={tree}
              selectedFileKey={selectedFileKey}
              onSelectFile={onSelectFile}
              autoExpandRootDirectories={!useBrowser}
              directoryStates={
                useBrowser ? browser.directoryStates : undefined
              }
              expandedPaths={useBrowser ? browser.expandedPaths : undefined}
              onToggleDirectory={useBrowser ? browser.toggleDirectory : undefined}
              onRetryDirectory={
                useBrowser
                  ? (path) => {
                      void browser.refreshDirectory(path);
                    }
                  : undefined
              }
              onLoadMoreDirectory={useBrowser ? (path) => void browser.loadMoreDirectory(path) : undefined}
              truncated={useBrowser ? browser.rootTruncated : false}
              total={useBrowser ? browser.rootTotal : undefined}
            />
          </>
        )}
      </div>

      <div className="shrink-0 border-t border-chat-border/50 px-2 py-2">
        <button
          type="button"
          onClick={onBack}
          className="flex h-9 w-full items-center gap-2.5 rounded-lg px-2 text-ui-base font-normal text-chat-text transition-colors hover:bg-sidebar-hover"
        >
          <ArrowLeft className="h-[18px] w-[18px] text-chat-text-muted" />
          返回
        </button>
      </div>
    </div>
  );
});

TaskFileSidebar.displayName = "TaskFileSidebar";

export default TaskFileSidebar;
export type { WorkspaceFileItem };
