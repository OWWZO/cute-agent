import {
  createContext,
  memo,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type ReactNode,
} from "react";
import { cn } from "@/lib/utils";
import { Expandable } from "@/components/ui/expandable";
import {
  ContextMenu,
  ContextMenuContent,
  ContextMenuItem,
  ContextMenuSeparator,
  ContextMenuTrigger,
} from "@/components/ui/context-menu";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { TruncatedText } from "@/components/ui/truncated-text";
import { EmptyState } from "@/components/ui/empty-state";
import { copyToClipboard } from "@/utils";
import { toast } from "sonner";
import {
  ChevronDown,
  ChevronRight,
  Copy,
  Download,
  FileCode,
  FileIcon,
  FileSpreadsheet,
  FileText,
  Folder,
  FolderOpen,
  ImageIcon,
} from "lucide-react";
import {
  formatWorkspaceBytes,
  workspaceFileKey,
  type WorkspaceFileItem,
  type WorkspaceTreeNode,
} from "./workspaceFiles";
import type { WorkspaceDirectoryViewState } from "./useWorkspaceDirectoryBrowser";

type WorkspaceFileTreeProps = {
  nodes: WorkspaceTreeNode[];
  selectedFileKey?: string;
  onSelectFile?: (file: WorkspaceFileItem) => void;
  depth?: number;
  /** 完整树模式默认展开根层目录；懒加载模式必须关闭，避免一次请求所有子目录。 */
  autoExpandRootDirectories?: boolean;
  directoryStates?: ReadonlyMap<string, WorkspaceDirectoryViewState>;
  expandedPaths?: ReadonlySet<string>;
  onToggleDirectory?: (path: string, expanded: boolean) => void;
  onRetryDirectory?: (path: string) => void;
  /** 本层截断时按 cursor 续拉下一页。 */
  onLoadMoreDirectory?: (path: string) => void;
  /** 当前会话 cwd（homePath）；目录行双击进入并切换 cwd。 */
  cwdPath?: string;
  onEnterDirectory?: (path: string) => void;
  truncated?: boolean;
  total?: number;
  /** role="tree" 的无障碍标签。 */
  ariaLabel?: string;
};

/**
 * 文件树键盘模型（WAI-ARIA tree pattern）：整棵树只有一个 Tab 停靠点
 * （roving tabindex），↑/↓ 在可见行间移动，→ 展开目录 / 进入首个子行，
 * ← 收起目录 / 回到父行，Home/End 跳首尾，Enter/Space 走按钮原生点击。
 */
const TreeFocusContext = createContext<{
  focusedPath: string | null;
  setFocusedPath: (path: string) => void;
}>({ focusedPath: null, setFocusedPath: () => {} });

/** 单个目录一次最多渲染的行数；超出部分按「显示更多」分页，避免大目录一次铺满 DOM。 */
const TREE_PAGE_SIZE = 50;

function TreeMoreButton({
  remaining,
  onMore,
}: {
  remaining: number;
  onMore: () => void;
}) {
  if (remaining <= 0) {
    return null;
  }
  return (
    <button
      type="button"
      className="ml-4 flex h-7 items-center rounded-sm border border-transparent px-2 text-ui-sm text-foreground-subtle transition-colors hover:bg-surface-hover hover:text-foreground"
      onClick={onMore}
    >
      显示更多（剩余 {remaining}）
    </button>
  );
}

// ZCode WorkspaceFileTreeRowView.tsx:270 —— 行内图标槽统一 size-4、走三级前景。
// 类型色改走语义 token（DESIGN.md 禁 Tailwind 调色板色），保留"颜色即类型"的识别性。
const getFileIcon = (type: string) => {
  const ext = (type || "").toLowerCase();
  switch (ext) {
    case "png":
    case "jpg":
    case "jpeg":
    case "gif":
    case "webp":
    case "svg":
    case "bmp":
      return <ImageIcon className="size-4 text-foreground-subtle" />;
    case "csv":
    case "xlsx":
    case "xls":
      return <FileSpreadsheet className="size-4 text-success-text" />;
    case "html":
    case "htm":
    case "code":
    case "js":
    case "ts":
    case "tsx":
    case "jsx":
    case "py":
    case "java":
    case "css":
      return <FileCode className="size-4 text-brand" />;
    case "pdf":
      return <FileText className="size-4 text-destructive" />;
    case "doc":
    case "docx":
    case "md":
    case "markdown":
    case "txt":
      return <FileText className="size-4 text-foreground-subtle" />;
    default:
      return <FileIcon className="size-4 text-foreground-subtlest" />;
  }
};

/**
 * ZCode WorkspaceFileTreeRowView.tsx:218-224 —— 文件树行的唯一真源。
 * h-7 / rounded-lg / border / hover:bg-surface-hover；选中态只换描边色，
 * 不铺实心底色（`border-input-border-focused`）。
 */
const treeRowClass = (active: boolean) =>
  cn(
    "group/file-tree-row relative flex h-7 w-full min-w-0 items-center gap-1.5 rounded-sm border pl-2 pr-2 py-1 text-left text-ui-base text-foreground outline-none transition-colors",
    // outline-none 会一并抹掉键盘焦点提示，这里用同色 inset 环补回
    // 可见焦点（树行贴边，外环会被裁；颜色仍走 --focus-ring-color）。
    "focus-visible:shadow-[inset_0_0_0_2px_var(--focus-ring-color)]",
    active
      ? "border-input-border-focused hover:bg-surface-hover"
      : "border-transparent hover:bg-surface-hover"
  );

type TreeRowContextMenu = {
  /** 主动作：文件打开预览 / 目录展开收起。 */
  openLabel: string;
  onOpen: () => void;
  /** 文件下载地址（downloadUrl 优先）；无地址不显示下载项。 */
  downloadUrl?: string;
  /** 目录双击同款：设为工作目录。 */
  onEnterDirectory?: () => void;
};

/** 目录行与文件行共用的按钮外壳：图标槽 / 截断名称 / 尾部元信息。
 *  右键菜单与 tooltip 共用同一触发按钮：菜单打开时抑制 tooltip，
 *  避免两层浮层叠在一起。 */
function TreeNodeRow({
  active = false,
  depth,
  tooltipLabel,
  onClick,
  onDoubleClick,
  leading,
  name,
  trailing,
  treePath,
  treeKind,
  expanded,
  contextMenu,
}: {
  active?: boolean;
  depth: number;
  tooltipLabel: string;
  onClick: () => void;
  onDoubleClick?: () => void;
  leading: ReactNode;
  name: string;
  trailing: ReactNode;
  treePath: string;
  treeKind: "dir" | "file";
  expanded?: boolean;
  contextMenu: TreeRowContextMenu;
}) {
  const { focusedPath, setFocusedPath } = useContext(TreeFocusContext);
  const [menuOpen, setMenuOpen] = useState(false);
  const copyText = async (text: string, successLabel: string) => {
    const ok = await copyToClipboard(text);
    if (ok) {
      toast.success(successLabel);
    } else {
      toast.error("复制失败");
    }
  };
  return (
    <ContextMenu onOpenChange={setMenuOpen}>
      <SimpleTooltip label={tooltipLabel} suppressed={menuOpen}>
        <ContextMenuTrigger asChild>
          <button
            type="button"
            role="treeitem"
            aria-level={depth + 1}
            aria-expanded={treeKind === "dir" ? Boolean(expanded) : undefined}
            aria-selected={active}
            data-tree-path={treePath}
            data-tree-context-menu="true"
            data-tree-kind={treeKind}
            data-tree-level={depth + 1}
            data-tree-expanded={treeKind === "dir" ? Boolean(expanded) : undefined}
            tabIndex={focusedPath === treePath ? 0 : -1}
            onFocus={() => setFocusedPath(treePath)}
            onClick={onClick}
            onDoubleClick={onDoubleClick}
            className={treeRowClass(active)}
            // w-full + marginLeft 会让深层行整体右溢，尾部大小列被面板裁掉
            // （26.0 KB 只剩 26…）；行宽必须扣掉缩进。
            style={{
              marginLeft: depth * 22,
              width: `calc(100% - ${depth * 22}px)`,
            }}
          >
            <span className="flex size-4 shrink-0 items-center justify-center text-foreground-subtle">
              {leading}
            </span>
            <TruncatedText text={name} tooltipLabel={false} className="flex-1" />
            {trailing}
          </button>
        </ContextMenuTrigger>
      </SimpleTooltip>
      <ContextMenuContent aria-label={`${name} 操作菜单`}>
        <ContextMenuItem onSelect={contextMenu.onOpen}>
          <FolderOpen />
          {contextMenu.openLabel}
        </ContextMenuItem>
        {contextMenu.onEnterDirectory ? (
          <ContextMenuItem onSelect={contextMenu.onEnterDirectory}>
            <Folder />
            设为工作目录
          </ContextMenuItem>
        ) : null}
        {contextMenu.downloadUrl ? (
          <ContextMenuItem asChild>
            <a href={contextMenu.downloadUrl} download={name}>
              <Download />
              下载文件
            </a>
          </ContextMenuItem>
        ) : null}
        <ContextMenuSeparator />
        <ContextMenuItem
          onSelect={() => void copyText(treePath, "路径已复制")}
        >
          <Copy />
          复制路径
        </ContextMenuItem>
        <ContextMenuItem
          onSelect={() => void copyText(name, "名称已复制")}
        >
          <Copy />
          复制名称
        </ContextMenuItem>
      </ContextMenuContent>
    </ContextMenu>
  );
}

const TreeNode = memo(function TreeNode({
  node,
  selectedFileKey,
  onSelectFile,
  depth,
  autoExpandRootDirectories,
  directoryStates,
  expandedPaths,
  onToggleDirectory,
  onRetryDirectory,
  onLoadMoreDirectory,
  cwdPath,
  onEnterDirectory,
}: {
  node: WorkspaceTreeNode;
  selectedFileKey?: string;
  onSelectFile?: (file: WorkspaceFileItem) => void;
  depth: number;
  autoExpandRootDirectories: boolean;
  directoryStates?: ReadonlyMap<string, WorkspaceDirectoryViewState>;
  expandedPaths?: ReadonlySet<string>;
  onToggleDirectory?: (path: string, expanded: boolean) => void;
  onRetryDirectory?: (path: string) => void;
  onLoadMoreDirectory?: (path: string) => void;
  cwdPath?: string;
  onEnterDirectory?: (path: string) => void;
}) {
  const [expanded, setExpanded] = useState(
    autoExpandRootDirectories && depth === 0
  );
  const [visibleCount, setVisibleCount] = useState(TREE_PAGE_SIZE);

  if (node.kind === "dir") {
    const isExpanded = expandedPaths
      ? expandedPaths.has(node.path)
      : expanded;
    const visibleChildren = node.children.slice(0, visibleCount);
    const directoryState = directoryStates?.get(node.path);
    const sizeLabel =
      node.size > 0 ? formatWorkspaceBytes(node.size) : "";
    return (
      <div>
        <TreeNodeRow
          depth={depth}
          treePath={node.path}
          treeKind="dir"
          expanded={isExpanded}
          tooltipLabel={
            onEnterDirectory
              ? `${node.path} · 双击设为工作目录`
              : sizeLabel
                ? `${node.name} · ${sizeLabel}`
                : node.name
          }
          onDoubleClick={
            onEnterDirectory ? () => onEnterDirectory(node.path) : undefined
          }
          onClick={() => {
            const nextExpanded = !isExpanded;
            if (!expandedPaths) {
              setExpanded(nextExpanded);
            }
            onToggleDirectory?.(node.path, nextExpanded);
          }}
          contextMenu={{
            openLabel: isExpanded ? "收起目录" : "展开目录",
            onOpen: () => {
              const nextExpanded = !isExpanded;
              if (!expandedPaths) {
                setExpanded(nextExpanded);
              }
              onToggleDirectory?.(node.path, nextExpanded);
            },
            onEnterDirectory: onEnterDirectory
              ? () => onEnterDirectory(node.path)
              : undefined,
          }}
          leading={<Folder className="size-4" />}
          name={node.name}
          trailing={
            <>
              {cwdPath === node.path ? (
                <span className="shrink-0 rounded-full bg-surface-sunken px-1.5 py-0.5 text-ui-sm text-foreground-subtle">
                  cwd
                </span>
              ) : null}
              {sizeLabel ? (
                <span className="shrink-0 whitespace-nowrap text-ui-sm tabular-nums text-foreground-subtle">
                  {sizeLabel}
                </span>
              ) : null}
              {typeof node.childCount === "number" ? (
                <span className="shrink-0 whitespace-nowrap text-ui-sm tabular-nums text-foreground-subtlest">
                  {node.childCount} 项
                </span>
              ) : null}
              {node.hasChildren === false ? (
                <span className="size-3 shrink-0" />
              ) : isExpanded ? (
                <ChevronDown className="size-3 shrink-0 text-foreground-subtlest" />
              ) : (
                <ChevronRight className="size-3 shrink-0 text-foreground-subtlest" />
              )}
            </>
          }
        />
        <Expandable open={isExpanded}>
          <div role="group" className="mt-0.5 flex flex-col gap-0.5">
            {visibleChildren.map((child) => (
              <TreeNode
                key={child.path}
                node={child}
                selectedFileKey={selectedFileKey}
                onSelectFile={onSelectFile}
                depth={depth + 1}
                autoExpandRootDirectories={autoExpandRootDirectories}
                directoryStates={directoryStates}
                expandedPaths={expandedPaths}
                onToggleDirectory={onToggleDirectory}
                onRetryDirectory={onRetryDirectory}
                onLoadMoreDirectory={onLoadMoreDirectory}
                cwdPath={cwdPath}
                onEnterDirectory={onEnterDirectory}
              />
            ))}
            {directoryState?.status === "loading" ? (
              <div className="ml-4 px-2 py-1 text-ui-sm text-foreground-subtle">
                正在加载…
              </div>
            ) : null}
            {directoryState?.status === "error" ? (
              <button
                type="button"
                className="ml-4 flex h-7 items-center rounded-sm border border-transparent px-2 text-left text-ui-sm text-destructive transition-colors hover:bg-surface-hover"
                onClick={() => onRetryDirectory?.(node.path)}
              >
                {directoryState.error || "加载失败"}，点击重试
              </button>
            ) : null}
            {directoryState?.status === "loaded" &&
            node.children.length === 0 ? (
              <div className="ml-4 px-2 py-1 text-ui-sm text-foreground-subtle">
                空文件夹
              </div>
            ) : null}
            {directoryState?.truncated ? (
              directoryState.nextCursor && onLoadMoreDirectory ? (
                <button
                  type="button"
                  className="ml-4 flex h-7 items-center rounded-sm border border-transparent px-2 text-left text-ui-sm text-foreground-subtle transition-colors hover:bg-surface-hover hover:text-foreground"
                  onClick={() => onLoadMoreDirectory(node.path)}
                >
                  当前目录内容较多，已显示 {directoryState.total} 项，加载更多
                </button>
              ) : (
                <div className="ml-4 px-2 py-1 text-ui-sm text-foreground-subtle">
                  当前目录内容较多，仅显示前 {directoryState.total} 项
                </div>
              )
            ) : null}
            <TreeMoreButton
              remaining={node.children.length - visibleChildren.length}
              onMore={() => setVisibleCount((prev) => prev + TREE_PAGE_SIZE)}
            />
          </div>
        </Expandable>
      </div>
    );
  }

  const key = workspaceFileKey(node.file);
  const active = key === selectedFileKey;
  return (
    <TreeNodeRow
      active={active}
      depth={depth}
      treePath={node.path}
      treeKind="file"
      tooltipLabel={
        node.file.missing
          ? node.file.missingReason || "内容不可读取"
          : `${node.name} · ${formatWorkspaceBytes(node.size)}`
      }
      onClick={() => onSelectFile?.(node.file)}
      contextMenu={{
        openLabel: "打开预览",
        onOpen: () => onSelectFile?.(node.file),
        downloadUrl: node.file.missing
          ? undefined
          : node.file.downloadUrl || node.file.url || undefined,
      }}
      leading={getFileIcon(node.file.type)}
      name={node.name}
      trailing={
        node.file.missing ? (
          <span className="max-w-24 shrink-0 truncate text-ui-sm text-destructive">
            {node.file.missingReason || "不可读取"}
          </span>
        ) : (
          <span className="shrink-0 whitespace-nowrap text-ui-sm tabular-nums text-foreground-subtle">
            {formatWorkspaceBytes(node.size)}
          </span>
        )
      }
    />
  );
});

const WorkspaceFileTree = memo(function WorkspaceFileTree(
  props: WorkspaceFileTreeProps
) {
  const {
    nodes,
    selectedFileKey,
    onSelectFile,
    depth = 0,
    autoExpandRootDirectories = true,
    directoryStates,
    expandedPaths,
    onToggleDirectory,
    onRetryDirectory,
    onLoadMoreDirectory,
    cwdPath,
    onEnterDirectory,
    truncated = false,
    total,
    ariaLabel = "文件",
  } = props;
  const [visibleCount, setVisibleCount] = useState(TREE_PAGE_SIZE);
  const [focusedPath, setFocusedPath] = useState<string | null>(
    () => nodes[0]?.path ?? null
  );
  const treeRef = useRef<HTMLDivElement>(null);
  // 列表换了（搜索过滤 / 切会话）且原聚焦行已不在树里时，把 Tab 停靠点
  // 还给首行，避免整棵树没有 tabIndex=0 的行、键盘进不来。
  useEffect(() => {
    const exists = (list: WorkspaceTreeNode[]): boolean =>
      list.some(
        (node) =>
          node.path === focusedPath ||
          (node.kind === "dir" && exists(node.children))
      );
    if (!focusedPath || !exists(nodes)) {
      setFocusedPath(nodes[0]?.path ?? null);
    }
  }, [focusedPath, nodes]);
  const focusTreeItem = useCallback((item: HTMLElement | undefined) => {
    if (!item) return;
    setFocusedPath(item.dataset.treePath ?? null);
    item.focus();
  }, []);
  const handleTreeKeyDown = useCallback(
    (event: KeyboardEvent<HTMLDivElement>) => {
      const current = (event.target as HTMLElement).closest<HTMLElement>(
        '[role="treeitem"]'
      );
      if (!current || !treeRef.current) return;
      const items = Array.from(
        treeRef.current.querySelectorAll<HTMLElement>('[role="treeitem"]')
      );
      const index = items.indexOf(current);
      if (index < 0) return;
      const level = Number(current.dataset.treeLevel ?? 1);
      const isDir = current.dataset.treeKind === "dir";
      const isExpanded = current.dataset.treeExpanded === "true";
      switch (event.key) {
        case "ArrowDown":
          event.preventDefault();
          focusTreeItem(items[Math.min(index + 1, items.length - 1)]);
          break;
        case "ArrowUp":
          event.preventDefault();
          focusTreeItem(items[Math.max(index - 1, 0)]);
          break;
        case "Home":
          event.preventDefault();
          focusTreeItem(items[0]);
          break;
        case "End":
          event.preventDefault();
          focusTreeItem(items[items.length - 1]);
          break;
        case "ArrowRight":
          event.preventDefault();
          if (isDir && !isExpanded) {
            current.click();
          } else if (isDir) {
            const firstChild = items[index + 1];
            if (
              firstChild &&
              Number(firstChild.dataset.treeLevel ?? 1) > level
            ) {
              focusTreeItem(firstChild);
            }
          }
          break;
        case "ArrowLeft":
          event.preventDefault();
          if (isDir && isExpanded) {
            current.click();
          } else {
            for (let i = index - 1; i >= 0; i -= 1) {
              if (Number(items[i].dataset.treeLevel ?? 1) < level) {
                focusTreeItem(items[i]);
                break;
              }
            }
          }
          break;
        default:
          break;
      }
    },
    [focusTreeItem]
  );
  if (!nodes.length) {
    return (
      <EmptyState variant="row" title="当前会话暂无文件" className="justify-center py-8" />
    );
  }
  const visibleNodes = nodes.slice(0, visibleCount);
  return (
    <TreeFocusContext.Provider value={{ focusedPath, setFocusedPath }}>
    <div
      ref={treeRef}
      role="tree"
      aria-label={ariaLabel}
      onKeyDown={handleTreeKeyDown}
      className="flex flex-col gap-0.5"
    >
      {visibleNodes.map((node) => (
        <TreeNode
          key={node.path}
          node={node}
          selectedFileKey={selectedFileKey}
          onSelectFile={onSelectFile}
          depth={depth}
          autoExpandRootDirectories={autoExpandRootDirectories}
          directoryStates={directoryStates}
          expandedPaths={expandedPaths}
          onToggleDirectory={onToggleDirectory}
          onRetryDirectory={onRetryDirectory}
          cwdPath={cwdPath}
          onEnterDirectory={onEnterDirectory}
        />
      ))}
      <TreeMoreButton
        remaining={nodes.length - visibleNodes.length}
        onMore={() => setVisibleCount((prev) => prev + TREE_PAGE_SIZE)}
      />
      {truncated ? (
        onLoadMoreDirectory ? (
          <button
            type="button"
            className="flex h-7 items-center rounded-sm border border-transparent px-2 text-left text-ui-sm text-foreground-subtle transition-colors hover:bg-surface-hover hover:text-foreground"
            onClick={() => onLoadMoreDirectory("")}
          >
            当前目录内容较多，已显示 {total ?? nodes.length} 项，加载更多
          </button>
        ) : (
          <div className="px-2 py-1 text-ui-sm text-foreground-subtle">
            当前目录内容较多，仅显示前 {total ?? nodes.length} 项
          </div>
        )
      ) : null}
    </div>
    </TreeFocusContext.Provider>
  );
});

WorkspaceFileTree.displayName = "WorkspaceFileTree";

export default WorkspaceFileTree;
