import { memo, useCallback, useEffect, useMemo, useState } from "react";
import { Spinner } from "@/components/ui/spinner";
import { FolderTree } from "lucide-react";

import WorkspaceFileTree from "./WorkspaceFileTree";
import { useWorkspaceDirectoryBrowser } from "./useWorkspaceDirectoryBrowser";
import {
  buildWorkspaceTree,
  type WorkspaceFileItem,
} from "./workspaceFiles";
import { agentWorkspaceApi } from "@/services/agentWorkspace";

type WorkspaceHomePanelProps = {
  /** 旧入口/单测兜底：没有 sessionId 时仍可用现成文件列表建树。 */
  files?: WorkspaceFileItem[];
  sessionId?: string;
  active?: boolean;
  /** 面包屑下钻目标目录；nonce 变化即重新定位（同目录重复点也生效）。 */
  focusPath?: { path: string; nonce: number } | null;
  /** 该会话恢复的展开目录集（刷新恢复，见 workspacePanelStateStorage）。 */
  initialExpandedPaths?: readonly string[];
  onExpandedPathsChange?: (paths: string[]) => void;
  onOpenFile: (file: WorkspaceFileItem) => void;
};

const WorkspaceHomePanel = memo(function WorkspaceHomePanel({
  files = [],
  sessionId,
  active = true,
  focusPath,
  initialExpandedPaths,
  onExpandedPathsChange,
  onOpenFile,
}: WorkspaceHomePanelProps) {
  const browser = useWorkspaceDirectoryBrowser({
    sessionId,
    enabled: Boolean(sessionId) && active,
    initialExpandedPaths,
    onExpandedPathsChange,
  });
  const fallbackTree = useMemo(() => buildWorkspaceTree(files), [files]);
  useEffect(() => {
    if (focusPath && sessionId) {
      browser.revealDirectory(focusPath.path);
    }
    // 只认 nonce：同目录重复下钻也要重新展开（用户可能手动收起过）。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focusPath?.nonce, sessionId]);
  // 会话 cwd（homePath）：面包屑展示 + 点击祖先段切换，目录双击进入。
  const [cwd, setCwd] = useState("");
  const [cwdError, setCwdError] = useState("");
  useEffect(() => {
    if (!sessionId || !active) {
      return;
    }
    let cancelled = false;
    void agentWorkspaceApi
      .getCwd(sessionId)
      .then((result) => {
        if (!cancelled && result?.cwd) {
          setCwd(result.cwd);
        }
      })
      .catch(() => {
        // cwd 读取失败不阻断文件树，面包屑不展示即可。
      });
    return () => {
      cancelled = true;
    };
  }, [sessionId, active]);
  const enterDirectory = useCallback(
    (path: string) => {
      if (!sessionId || !path || path === cwd) {
        return;
      }
      setCwdError("");
      void agentWorkspaceApi
        .changeCwd(sessionId, path)
        .then((result) => {
          if (result?.cwd) {
            setCwd(result.cwd);
            browser.revealDirectory(result.cwd);
          }
        })
        .catch((cause: unknown) => {
          setCwdError(
            cause instanceof Error && cause.message
              ? cause.message
              : "切换工作目录失败"
          );
        });
    },
    // browser 引用每渲染新建，只依赖 sessionId/cwd 与 revealDirectory 身份。
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [sessionId, cwd]
  );
  const cwdSegments = cwd ? cwd.split("/").filter(Boolean) : [];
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
          <div className="mb-1 flex items-center justify-between px-2 py-1">
            <span className="text-ui-caption font-semibold text-foreground-subtle">
              文件
            </span>
            <span className="text-ui-sm tabular-nums text-foreground-subtle">
              {headerCount}
            </span>
          </div>
          {useDirectoryBrowser && cwdSegments.length ? (
            <div
              className="mb-1 flex min-w-0 items-center gap-0.5 px-2 py-0.5 text-ui-sm text-foreground-subtle"
              aria-label={`当前工作目录 ${cwd}`}
            >
              <span className="shrink-0">cwd</span>
              {cwdSegments.map((segment, index) => {
                const target = cwdSegments.slice(0, index + 1).join("/");
                const isCurrent = index === cwdSegments.length - 1;
                return (
                  <span key={target} className="flex min-w-0 items-center gap-0.5">
                    <span aria-hidden="true">/</span>
                    <button
                      type="button"
                      disabled={isCurrent}
                      className={
                        isCurrent
                          ? "truncate font-semibold text-foreground"
                          : "truncate underline-offset-2 hover:underline"
                      }
                      onClick={() => enterDirectory(target)}
                    >
                      {segment}
                    </button>
                  </span>
                );
              })}
            </div>
          ) : null}
          {cwdError ? (
            <div className="mx-2 mb-2 rounded-lg border border-warning-bd bg-warning-soft px-2.5 py-1.5 text-ui-sm text-warning">
              {cwdError}
            </div>
          ) : null}
          {useDirectoryBrowser && browser.rootError ? (
            <div className="mx-2 mb-2 flex items-center justify-between gap-2 rounded-lg border border-warning-bd bg-warning-soft px-2.5 py-1.5 text-ui-sm text-warning">
              <span className="min-w-0 truncate">
                目录刷新失败：{browser.rootError}
              </span>
              <button
                type="button"
                className="shrink-0 font-normal underline-offset-2 hover:underline"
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
            expandedPaths={
              useDirectoryBrowser ? browser.expandedPaths : undefined
            }
            onToggleDirectory={
              useDirectoryBrowser ? browser.toggleDirectory : undefined
            }
            onRetryDirectory={
              useDirectoryBrowser
                ? (path) => {
                    void browser.refreshDirectory(path);
                  }
                : undefined
            }
            cwdPath={useDirectoryBrowser ? cwd : undefined}
            onEnterDirectory={useDirectoryBrowser ? enterDirectory : undefined}
            onLoadMoreDirectory={useDirectoryBrowser ? (path) => void browser.loadMoreDirectory(path) : undefined}
            truncated={useDirectoryBrowser ? browser.rootTruncated : false}
            total={useDirectoryBrowser ? browser.rootTotal : undefined}
          />
        </div>
      ) : showLoading ? (
        <div className="flex min-h-0 flex-1 items-center justify-center px-8 pb-12">
          <div className="max-w-[300px] text-center">
            <div className="mx-auto mb-4 flex size-12 items-center justify-center rounded-lg border border-line bg-surface-sunken text-foreground-subtle">
              <Spinner className="size-5" />
            </div>
            <p className="text-ui-base font-semibold text-foreground">
              正在加载工作区文件…
            </p>
          </div>
        </div>
      ) : showError ? (
        <div className="flex min-h-0 flex-1 items-center justify-center px-8 pb-12">
          <div className="max-w-[300px] text-center">
            <div className="mx-auto mb-4 flex size-12 items-center justify-center rounded-lg border border-line bg-surface-sunken text-foreground-subtle">
              <FolderTree className="size-5" />
            </div>
            <p className="text-ui-base font-semibold text-foreground">
              工作区文件加载失败
            </p>
            <p className="mt-1.5 break-words text-ui-sm leading-6 text-foreground-subtle">
              {browser.rootError}
            </p>
            <button
              type="button"
              className="mt-3 rounded-lg border border-line px-3 py-1.5 text-ui-sm text-foreground transition-colors hover:bg-surface-hover"
              onClick={() => void browser.refreshDirectory("")}
            >
              重试
            </button>
          </div>
        </div>
      ) : (
        <div className="flex min-h-0 flex-1 items-center justify-center px-8 pb-12">
          <div className="max-w-[300px] text-center">
            <div className="mx-auto mb-4 flex size-12 items-center justify-center rounded-lg border border-line bg-surface-sunken text-foreground-subtle">
              <FolderTree className="size-5" />
            </div>
            <p className="text-ui-base font-semibold text-foreground">
              还没有工作区内容
            </p>
            <p className="mt-1.5 text-ui-sm leading-6 text-foreground-subtle">
              对话生成的文件和预览会出现在这里；任务与子智能体仍可从对话中的卡片打开。
            </p>
            <ul className="mt-4 space-y-1.5 text-left text-ui-sm text-foreground-subtle">
              {[
                "让 Cute 生成一份报告，文件会出现在这里",
                "改完代码后，在这里查看变更与预览",
                "上传附件后，可从这里打开查看",
              ].map((example) => (
                <li key={example} className="rounded-lg bg-surface-sunken px-3 py-2">
                  {example}
                </li>
              ))}
            </ul>
          </div>
        </div>
      )}
    </div>
  );
});

WorkspaceHomePanel.displayName = "WorkspaceHomePanel";

export default WorkspaceHomePanel;
