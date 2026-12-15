import { memo, useMemo } from "react";
import { FolderTree, LoaderCircle } from "lucide-react";

import WorkspaceFileTree from "./WorkspaceFileTree";
import { useWorkspaceDirectoryBrowser } from "./useWorkspaceDirectoryBrowser";
import {
  buildWorkspaceTree,
  type WorkspaceFileItem,
} from "./workspaceFiles";

type WorkspaceHomePanelProps = {
  /** 旧入口/单测兜底：没有 sessionId 时仍可用现成文件列表建树。 */
  files?: WorkspaceFileItem[];
  sessionId?: string;
  active?: boolean;
  onOpenFile: (file: WorkspaceFileItem) => void;
};

const WorkspaceHomePanel = memo(function WorkspaceHomePanel({
  files = [],
  sessionId,
  active = true,
  onOpenFile,
}: WorkspaceHomePanelProps) {
  const browser = useWorkspaceDirectoryBrowser({
    sessionId,
    enabled: Boolean(sessionId) && active,
  });
  const fallbackTree = useMemo(() => buildWorkspaceTree(files), [files]);
  const useDirectoryBrowser = Boolean(sessionId);
  const tree = useDirectoryBrowser ? browser.nodes : fallbackTree;
  const hasItems = tree.length > 0;
  const showLoading =
    useDirectoryBrowser &&
    !browser.rootLoaded &&
    browser.rootLoading &&
    !hasItems;
  const showError =
    useDirectoryBrowser &&
    !browser.rootLoaded &&
    Boolean(browser.rootError) &&
    !hasItems;
  const headerCount = useDirectoryBrowser
    ? browser.rootLoaded
      ? browser.rootTotal
      : tree.length
    : files.length;

  return (
    <div className="flex h-full min-h-0 flex-col overflow-hidden">
      {hasItems ? (
        <div className="min-h-0 flex-1 overflow-y-auto px-2 py-3 scrollbar-thin">
          <div className="mb-1 flex items-center justify-between px-2.5 py-1">
            <span className="text-ui-xs font-medium tracking-[0.08em] text-foreground-subtlest">
              文件
            </span>
            <span className="text-ui-xs tabular-nums text-foreground-subtlest">
              {headerCount}
            </span>
          </div>
          {useDirectoryBrowser && browser.rootError ? (
            <div className="mx-2 mb-2 flex items-center justify-between gap-2 rounded-lg border border-[var(--color-warning-bd)] bg-[var(--color-warning-soft)] px-2.5 py-1.5 text-ui-xs text-[var(--color-warning)]">
              <span className="min-w-0 truncate">
                目录刷新失败：{browser.rootError}
              </span>
              <button
                type="button"
                className="shrink-0 font-medium underline-offset-2 hover:underline"
                onClick={() => void browser.refreshDirectory("")}
              >
                重试
              </button>
            </div>
          ) : null}
          <WorkspaceFileTree
            nodes={tree}
            onSelectFile={onOpenFile}
            autoExpandRootDirectories={!useDirectoryBrowser}
            directoryStates={
              useDirectoryBrowser ? browser.directoryStates : undefined
            }
            onToggleDirectory={
              useDirectoryBrowser
                ? (path, expanded) => {
                    if (expanded) {
                      void browser.ensureDirectory(path);
                    }
                  }
                : undefined
            }
            onRetryDirectory={
              useDirectoryBrowser
                ? (path) => {
                    void browser.refreshDirectory(path);
                  }
                : undefined
            }
            truncated={useDirectoryBrowser ? browser.rootTruncated : false}
            total={useDirectoryBrowser ? browser.rootTotal : undefined}
          />
        </div>
      ) : showLoading ? (
        <div className="flex min-h-0 flex-1 items-center justify-center px-8 pb-12">
          <div className="max-w-[300px] text-center">
            <div className="mx-auto mb-4 flex size-12 items-center justify-center rounded-2xl border border-[var(--color-line)] bg-surface-sunken text-foreground-subtle shadow-sm">
              <LoaderCircle className="size-5 animate-spin" />
            </div>
            <p className="text-ui-base font-medium text-foreground">
              正在加载工作区文件…
            </p>
          </div>
        </div>
      ) : showError ? (
        <div className="flex min-h-0 flex-1 items-center justify-center px-8 pb-12">
          <div className="max-w-[300px] text-center">
            <div className="mx-auto mb-4 flex size-12 items-center justify-center rounded-2xl border border-[var(--color-line)] bg-surface-sunken text-foreground-subtle shadow-sm">
              <FolderTree className="size-5" />
            </div>
            <p className="text-ui-base font-medium text-foreground">
              工作区文件加载失败
            </p>
            <p className="mt-1.5 break-words text-ui-sm leading-6 text-foreground-subtle">
              {browser.rootError}
            </p>
            <button
              type="button"
              className="mt-3 rounded-lg border border-[var(--color-line)] px-3 py-1.5 text-ui-sm text-foreground transition-colors hover:bg-surface-hover"
              onClick={() => void browser.refreshDirectory("")}
            >
              重试
            </button>
          </div>
        </div>
      ) : (
        <div className="flex min-h-0 flex-1 items-center justify-center px-8 pb-12">
          <div className="max-w-[300px] text-center">
            <div className="mx-auto mb-4 flex size-12 items-center justify-center rounded-2xl border border-[var(--color-line)] bg-surface-sunken text-foreground-subtle shadow-sm">
              <FolderTree className="size-5" />
            </div>
            <p className="text-ui-base font-medium text-foreground">
              还没有工作区内容
            </p>
            <p className="mt-1.5 text-ui-sm leading-6 text-foreground-subtle">
              对话生成的文件和预览会出现在这里；任务与子智能体仍可从对话中的卡片打开。
            </p>
          </div>
        </div>
      )}
    </div>
  );
});

WorkspaceHomePanel.displayName = "WorkspaceHomePanel";

export default WorkspaceHomePanel;
