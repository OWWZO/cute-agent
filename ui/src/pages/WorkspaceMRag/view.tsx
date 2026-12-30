import { cn } from "@/lib/utils";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { Spinner } from "@/components/ui/spinner";
import {
  COPY_FEEDBACK_MS,
  CopyFeedbackIcon,
} from "@/components/CopyFeedbackIcon";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { copyToClipboard, downloadFile } from "@/utils";
import { BookOpenText, History, CircleAlert, DatabaseZap, Download, ExternalLink, Globe, Link2, RefreshCcw, Search, SendHorizontal, Square, Trash2, UploadCloud, X } from "lucide-react";
import { useRef, useState } from "react";
import { useDrawerFocusTrap } from "@/hooks/useDrawerFocusTrap";
import type { KeyboardEvent, ReactNode } from "react";

import MarkdownRenderer from "@/components/ActionPanel/MarkdownRenderer";
import WorkspaceAdminHeader from "@/components/WorkspaceAdminHeader";
import "@/styles/workspace-mrag.css";
import { motion, AnimatePresence } from "motion/react";
import { DURATION, DURATION_PANEL, EASE_SPRING, useEnterTransition } from "@/lib/motion";
import { EmptyState } from "@/components/ui/empty-state";
import { Skeleton } from "@/components/ui/skeleton";
import { ContentSwap, useListItemMotion } from "@/components/ui/content-swap";
import { toastErrorOnce } from "@/lib/toastActions";
import type {
  KnowledgeBase,
  KnowledgeBaseFile,
  MRagFullContentStatus,
  MRagSessionSummary,
  MRagTurn,
} from "./types";
import {
  formatFileDocCount,
  formatWorkspaceDateTime,
  resolveFileStatusMeta,
  toPrettyJson,
} from "./utils";

export type WorkspaceMRagViewProps = {
  embedded?: boolean;
  knowledgeBases: KnowledgeBase[];
  knowledgeBasesLoading: boolean;
  knowledgeBasesError: string;
  selectedKnowledgeBaseId: string;
  onSelectKnowledgeBase: (kbId: string) => void;
  onRefreshKnowledgeBases: () => void;
  deletingKnowledgeBaseId: string;
  onDeleteKnowledgeBase: (kbId: string) => void;
  createKnowledgeBaseName: string;
  createKnowledgeBaseDesc: string;
  onCreateKnowledgeBaseNameChange: (value: string) => void;
  onCreateKnowledgeBaseDescChange: (value: string) => void;
  creatingKnowledgeBase: boolean;
  onCreateKnowledgeBase: () => void;
  selectedKnowledgeBase: KnowledgeBase | null;
  files: KnowledgeBaseFile[];
  filesLoading: boolean;
  filesError: string;
  uploadingFiles: boolean;
  addingWebUrl: boolean;
  webUrl: string;
  onWebUrlChange: (value: string) => void;
  onUploadFiles: () => void;
  onAddWebUrl: () => void;
  onRefreshFiles: () => void;
  activeFullContentFileId: string;
  fullContentLoading: boolean;
  fullContentDrawerOpen: boolean;
  fullContentTitle: string;
  fullContentStatus: MRagFullContentStatus;
  fullContentError: string;
  fullContentMarkdown: string;
  onOpenFullContent: (fileId: string) => void;
  onCloseFullContent: () => void;
  onDeleteFile: (fileId: string) => void;
  sessions: MRagSessionSummary[];
  sessionsLoading: boolean;
  sessionsError: string;
  activeSessionId: string;
  sessionTurns: MRagTurn[];
  onCreateSession: () => void;
  onSelectSession: (sessionId: string) => void;
  question: string;
  onQuestionChange: (value: string) => void;
  querying: boolean;
  queryAnswer: string;
  queryError: string;
  queryRawChunks: unknown[];
  onSubmitQuery: () => void;
  onStopQuery: () => void;
  onClearQueryResult: () => void;
};

/* ------------------------------------------------------------------ */
/*  Button                                                            */
/* ------------------------------------------------------------------ */

function ActionButton(props: {
  label: string;
  icon: ReactNode;
  onClick?: () => void;
  href?: string;
  loading?: boolean;
  disabled?: boolean;
  ariaLabel?: string;
  variant?: "primary" | "secondary" | "danger" | "ghost";
}) {
  const {
    label,
    icon,
    onClick,
    href,
    loading,
    disabled,
    ariaLabel,
    variant = "secondary",
  } = props;

  const className = cn(
    "inline-flex min-h-8 items-center gap-1.5 rounded-md border px-3 text-ui-caption font-normal transition-[background-color,border-color,color,box-shadow,transform] duration-[var(--duration-base)] ease-[var(--ease-out)] focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] active:scale-[0.97]",
    variant === "primary" &&
      "border-action bg-action text-text-on-accent hover:border-action-hover hover:bg-action-hover disabled:opacity-40",
    variant === "secondary" &&
      "border-line-strong bg-surface-raised text-text [box-shadow:var(--shadow-xs)] hover:bg-surface-sunken disabled:opacity-40",
    variant === "danger" &&
      "border-danger-soft bg-danger-soft text-danger hover:border-danger disabled:opacity-40",
    variant === "ghost" &&
      "border-transparent text-text-muted hover:bg-surface-sunken hover:text-text disabled:opacity-40",
  );

  const content = (
    <>
      {loading ? <Spinner className="h-3.5 w-3.5" /> : icon}
      <span>{label}</span>
    </>
  );

  if (href) {
    return (
      <a
        href={href}
        target="_blank"
        rel="noreferrer"
        className={cn(
          className,
          disabled && "pointer-events-none opacity-40",
        )}
      >
        {content}
      </a>
    );
  }

  return (
    <button
      type="button"
      aria-label={ariaLabel}
      onClick={onClick}
      disabled={disabled || loading}
      className={className}
    >
      {content}
    </button>
  );
}

/** 中央区骨架：文档行占位与回答同构，shimmer 走 Skeleton 原语，不再叠 spinner。 */
function CenteredLoading(props: { label: string }) {
  return (
    <div
      role="status"
      aria-label={props.label}
      className="flex min-h-[48vh] flex-col justify-center gap-3"
    >
      {[64, 92, 84, 48].map((width, index) => (
        <Skeleton
          key={index}
          className={index === 0 ? "h-6" : "h-4"}
          style={{ width: `${width}%` }}
        />
      ))}
    </div>
  );
}

/** 抽屉列表骨架行：知识源/资料/历史共用。 */
function DrawerSkeletonRows(props: { label: string }) {
  return (
    <div role="status" aria-label={props.label} className="space-y-2 py-2">
      {[72, 56, 64].map((width, index) => (
        <div key={index} aria-hidden="true" className="px-2 py-2">
          <Skeleton className="h-3.5" style={{ width: `${width}%` }} />
          <Skeleton className="mt-2 h-3 w-2/3" />
        </div>
      ))}
    </div>
  );
}

/* ------------------------------------------------------------------ */
/*  Knowledge Base Card                                               */
/* ------------------------------------------------------------------ */

function KnowledgeBaseItem(props: {
  knowledgeBase: KnowledgeBase;
  selected: boolean;
  onSelect: () => void;
}) {
  const { knowledgeBase, selected, onSelect } = props;

  return (
    <button
      type="button"
      onClick={onSelect}
      data-active={selected}
      className={cn(
        "workspace-admin-list-item group relative w-full px-3.5 py-3",
        selected
          ? "border-line bg-hover"
          : "border-transparent",
      )}
    >
      <div>
        <div className="flex items-start justify-between gap-2">
          <div className="min-w-0">
            <div className="truncate text-ui-base font-normal text-text">
              {knowledgeBase.name}
            </div>
            <div className="mt-0.5 text-ui-sm text-text-muted">
              {knowledgeBase.description || "暂无描述"}
            </div>
            <div className="mt-1 font-mono text-ui-sm text-text-muted">
              ID: {knowledgeBase.id}
            </div>
          </div>
          <span
            className={cn(
              "shrink-0 rounded px-2 py-0.5 text-ui-sm font-normal",
              selected
                ? "bg-action-soft text-action"
                : "bg-surface-sunken text-text-muted",
            )}
          >
            {knowledgeBase.chunkType}
          </span>
        </div>
        <div className="mt-2 flex flex-wrap gap-x-3 gap-y-1 text-ui-sm text-text-muted">
          <span>创建于 {formatWorkspaceDateTime(knowledgeBase.createdAt)}</span>
          <span>更新于 {formatWorkspaceDateTime(knowledgeBase.updatedAt)}</span>
        </div>
      </div>
    </button>
  );
}

/* ------------------------------------------------------------------ */
/*  File Row                                                          */
/* ------------------------------------------------------------------ */

function FileRecordRow(props: {
  file: KnowledgeBaseFile;
  fullContentActive: boolean;
  onOpenFullContent: (fileId: string) => void;
  onDelete: (fileId: string) => void;
}) {
  const { file, fullContentActive, onOpenFullContent, onDelete } = props;
  const statusMeta = resolveFileStatusMeta(file.fileStatus);
  const isWebSource = file.sourceType === "url";

  return (
    <div className="group border-b border-chat-border py-2.5 transition-colors hover:bg-chat-surface-soft/40 last:border-b-0">
      <div className="flex items-center gap-3">
        <div
          className={cn(
            "flex h-7 w-7 shrink-0 items-center justify-center rounded-md",
            isWebSource
              ? "bg-status-info-bg text-status-info-text"
              : "bg-chat-surface-soft text-chat-text-muted",
          )}
        >
          {isWebSource ? (
            <Globe className="h-3.5 w-3.5" />
          ) : (
            <UploadCloud className="h-3.5 w-3.5" />
          )}
        </div>

        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-1.5">
            <span className="truncate text-ui-caption font-normal text-chat-text">
              {file.title}
            </span>
            <span
              className={cn(
                "shrink-0 rounded px-1 py-0 text-ui-xs font-normal leading-4",
                statusMeta.className,
              )}
            >
              {statusMeta.label}
            </span>
            {file.errorMessage ? (
              <SimpleTooltip label={file.errorMessage}>
                <span
                  className="shrink-0 text-danger"
                  role="img"
                  aria-label={`处理失败：${file.errorMessage}`}
                >
                  <CircleAlert className="h-3.5 w-3.5" aria-hidden="true" />
                </span>
              </SimpleTooltip>
            ) : null}
          </div>
          <div className="mt-0.5 flex items-center gap-1.5 truncate text-ui-sm text-chat-text-soft">
            <span>
              {isWebSource ? "网页" : file.fileExt?.toUpperCase() || "文件"}
            </span>
            <span className="text-chat-border-strong">·</span>
            <span>{formatFileDocCount(file)}</span>
            <span className="text-chat-border-strong">·</span>
            <span>{formatWorkspaceDateTime(file.updatedAt)}</span>
          </div>
        </div>

        <div className="flex shrink-0 items-center gap-0.5 opacity-0 transition-opacity group-hover:opacity-100 group-focus-within:opacity-100 [@media(hover:none)]:opacity-100">
          {isWebSource ? (
            <SimpleTooltip label="打开原链接">
            <a
              href={file.sourceUrl}
              target="_blank"
              rel="noreferrer"
              className="flex h-7 w-7 items-center justify-center rounded-md text-chat-text-muted transition-colors hover:bg-chat-surface-soft hover:text-chat-text"
              aria-label="打开原链接"
            >
              <ExternalLink className="h-3.5 w-3.5" />
            </a>
              </SimpleTooltip>
          ) : (
            <>
              {file.previewUrl && (
                <SimpleTooltip label="预览">
                <a
                  href={file.previewUrl}
                  target="_blank"
                  rel="noreferrer"
                  className="flex h-7 w-7 items-center justify-center rounded-md text-chat-text-muted transition-colors hover:bg-chat-surface-soft hover:text-chat-text"
                  aria-label="预览"
                >
                  <ExternalLink className="h-3.5 w-3.5" />
                </a>
                  </SimpleTooltip>
              )}
              {file.downloadUrl && (
                <SimpleTooltip label="下载">
                <button
                  type="button"
                  onClick={() => void downloadFile(file.downloadUrl, file.title)}
                  className="flex h-7 w-7 items-center justify-center rounded-md text-chat-text-muted transition-colors hover:bg-chat-surface-soft hover:text-chat-text"
                  aria-label="下载"
                >
                  <Download className="h-3.5 w-3.5" />
                </button>
                  </SimpleTooltip>
              )}
            </>
          )}
          <SimpleTooltip label="删除资料">
          <Button variant="ghost" size="icon-xs"
            type="button"
            onClick={() => onDelete(file.id)}
            className="flex h-7 w-7 items-center justify-center rounded-md text-chat-text-muted transition-colors hover:bg-danger-soft hover:text-danger"
            aria-label="删除资料"
          >
            <Trash2 className="h-3.5 w-3.5" />
          </Button>
          </SimpleTooltip>
        </div>
      </div>
      <div className="mt-2 flex flex-wrap items-center gap-2 pl-10 text-ui-sm text-chat-text-soft">
        <span className="font-normal text-chat-text-soft">
          原始资料
        </span>
        <ActionButton
          label="查看正文"
          icon={<BookOpenText className="h-3.5 w-3.5" />}
          onClick={() => onOpenFullContent(file.id)}
          loading={fullContentActive}
          variant="ghost"
        />
      </div>
    </div>
  );
}

function FullContentPanel(props: {
  file: KnowledgeBaseFile | null;
  open: boolean;
  loading: boolean;
  title: string;
  contentStatus: MRagFullContentStatus;
  errorMessage: string;
  markdown: string;
  onClose: () => void;
}) {
  const {
    file,
    open,
    loading,
    title,
    contentStatus,
    errorMessage,
    markdown,
    onClose,
  } = props;
  const panelRef = useRef<HTMLDivElement>(null);
  useDrawerFocusTrap({ active: open, containerRef: panelRef, onClose });

  if (!open) {
    return null;
  }

  const showUnavailable = !loading && contentStatus !== "READY";
  const unavailableTitle =
    contentStatus === "PROCESSING" ? "正文生成中" : "正文暂不可用";

  return (
    <div
      ref={panelRef}
      role="dialog"
      aria-modal="true"
      aria-label="整篇正文"
      tabIndex={-1}
      className="mrag-full-content-panel fixed inset-y-0 right-0 z-50 w-full max-w-[560px] outline-none"
    >
      <div className="flex h-full flex-col">
        <div className="mrag-drawer-header flex items-start justify-between gap-3">
          <div className="min-w-0">
            <div className="text-ui-sm font-semibold uppercase tracking-wider text-chat-text-soft">
              整篇正文
            </div>
            <div className="mt-1 truncate text-[length:var(--content-font-size)] font-semibold text-chat-text">
              {title || "未命名资料"}
            </div>
          </div>
          <ActionButton
            label="关闭"
            icon={<X className="h-3.5 w-3.5" />}
            onClick={onClose}
            variant="ghost"
          />
        </div>

        {file ? (
          <div className="mrag-drawer-section">
            <div className="text-ui-sm font-semibold text-chat-text-soft">
              原始资料
            </div>
            <div className="mt-2 flex flex-wrap gap-2">
              {file.sourceType === "url" ? (
                <ActionButton
                  label="打开原链接"
                  icon={<ExternalLink className="h-3.5 w-3.5" />}
                  href={file.sourceUrl}
                  variant="secondary"
                />
              ) : (
                <>
                  {file.previewUrl ? (
                    <ActionButton
                      label="预览"
                      icon={<ExternalLink className="h-3.5 w-3.5" />}
                      href={file.previewUrl}
                      variant="secondary"
                    />
                  ) : null}
                  {file.downloadUrl ? (
                    <ActionButton
                      label="下载"
                      icon={<Download className="h-3.5 w-3.5" />}
                      onClick={() =>
                        void downloadFile(file.downloadUrl, file.title)
                      }
                      variant="secondary"
                    />
                  ) : null}
                </>
              )}
            </div>
          </div>
        ) : null}

        <div className="mrag-drawer-body min-h-0 flex-1 overflow-auto px-5 py-4">
          {loading ? (
            <div className="flex items-center justify-center py-16 text-ui-caption text-chat-text-soft">
              <Spinner className="mr-2 h-4 w-4" />
              正在加载正文...
            </div>
          ) : null}

          {showUnavailable ? (
            <div className="mrag-inline-callout px-4 py-4">
              <div className="text-ui-base font-semibold">
                {unavailableTitle}
              </div>
              <div className="mt-2 text-ui-caption leading-6">
                {errorMessage || "当前文件暂时没有可回显的正文内容。"}
              </div>
            </div>
          ) : null}

          {!loading && contentStatus === "READY" ? (
            <div className="mrag-inline-callout px-4 py-4">
              <MarkdownRenderer
                markDownContent={markdown}
              />
            </div>
          ) : null}
        </div>
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------ */
/*  Side Drawer                                                       */
/* ------------------------------------------------------------------ */

function SideDrawer(props: {
  open: boolean;
  side: "left" | "right";
  title: string;
  subtitle?: string;
  onClose: () => void;
  headerExtra?: ReactNode;
  children: ReactNode;
  footer?: ReactNode;
}) {
  const {
    open,
    side,
    title,
    subtitle,
    onClose,
    headerExtra,
    children,
    footer,
  } = props;
  const drawerRef = useRef<HTMLElement>(null);
  useDrawerFocusTrap({ active: open, containerRef: drawerRef, onClose });

  return (
    <>
      <AnimatePresence>
        {open ? (
          <motion.button
            type="button"
            aria-label="关闭面板"
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0, transition: { duration: DURATION.panelClose, ease: EASE_SPRING } }}
            transition={DURATION_PANEL}
            className="mrag-drawer-scrim fixed inset-0 z-40"
            onClick={onClose}
          />
        ) : null}
      </AnimatePresence>
      <aside
        ref={drawerRef}
        role="dialog"
        aria-modal={open || undefined}
        aria-label={title}
        tabIndex={-1}
        aria-hidden={!open}
        inert={!open ? true : undefined}
        className={cn(
          "mrag-drawer fixed inset-y-0 z-50 flex w-full max-w-[360px] flex-col transition-[translate,opacity] ease-[var(--ease-drawer)]",
          open ? "duration-[var(--duration-slow)]" : "duration-[var(--duration-panel-close)]",
          side === "left" ? "left-0 border-r" : "right-0 border-l",
          open
            ? "translate-x-0 opacity-100"
            : side === "left"
              ? "pointer-events-none -translate-x-full opacity-0"
              : "pointer-events-none translate-x-full opacity-0",
        )}
      >
        <div className="mrag-drawer-header flex items-start justify-between gap-3">
          <div className="min-w-0">
            <div className="text-ui-caption font-semibold text-chat-text">
              {title}
            </div>
            {subtitle ? (
              <div className="mt-0.5 text-ui-sm text-chat-text-soft">
                {subtitle}
              </div>
            ) : null}
          </div>
          <div className="flex shrink-0 items-center gap-1">
            {headerExtra}
            <Button variant="ghost" size="icon-sm"
              type="button"
              onClick={onClose}
              className="flex h-8 w-8 items-center justify-center rounded-lg text-chat-text-muted transition hover:bg-chat-surface-soft hover:text-chat-text"
            >
              <X className="h-4 w-4" />
            </Button>
          </div>
        </div>
        <div className="mrag-drawer-body min-h-0 flex-1 overflow-y-auto">
          {children}
        </div>
        {footer ? (
          <div className="mrag-drawer-footer shrink-0 p-3">{footer}</div>
        ) : null}
      </aside>
    </>
  );
}

/* ------------------------------------------------------------------ */
/*  Main View                                                         */
/* ------------------------------------------------------------------ */

export function WorkspaceMRagView(props: WorkspaceMRagViewProps) {
  const panelEnterTransition = useEnterTransition(DURATION_PANEL);
  const messageEnterTransition = useEnterTransition();
  const listItem = useListItemMotion();
  const {
    embedded,
    knowledgeBases,
    knowledgeBasesLoading,
    knowledgeBasesError,
    selectedKnowledgeBaseId,
    onSelectKnowledgeBase,
    onRefreshKnowledgeBases,
    deletingKnowledgeBaseId,
    onDeleteKnowledgeBase,
    createKnowledgeBaseName,
    createKnowledgeBaseDesc,
    onCreateKnowledgeBaseNameChange,
    onCreateKnowledgeBaseDescChange,
    creatingKnowledgeBase,
    onCreateKnowledgeBase,
    selectedKnowledgeBase,
    files,
    filesLoading,
    filesError,
    uploadingFiles,
    addingWebUrl,
    webUrl,
    onWebUrlChange,
    onUploadFiles,
    onAddWebUrl,
    onRefreshFiles,
    activeFullContentFileId,
    fullContentLoading,
    fullContentDrawerOpen,
    fullContentTitle,
    fullContentStatus,
    fullContentError,
    fullContentMarkdown,
    onOpenFullContent,
    onCloseFullContent,
    onDeleteFile,
    sessions,
    sessionsLoading,
    sessionsError,
    activeSessionId,
    sessionTurns,
    onCreateSession,
    onSelectSession,
    question,
    onQuestionChange,
    querying,
    queryAnswer,
    queryError,
    queryRawChunks,
    onSubmitQuery,
    onStopQuery,
    onClearQueryResult,
  } = props;

  const [isCreateFormOpen, setIsCreateFormOpen] = useState(false);
  const [showDebug, setShowDebug] = useState(false);
  const [isHistoryOpen, setIsHistoryOpen] = useState(false);
  const [isLibraryOpen, setIsLibraryOpen] = useState(false);
  const [isEvidenceOpen, setIsEvidenceOpen] = useState(false);
  const [copied, setCopied] = useState(false);
  const activeFullContentFile =
    files.find((file) => file.id === activeFullContentFileId) || null;
  const hasQueryResult = Boolean(
    queryAnswer || queryError || queryRawChunks.length > 0,
  );
  const hasSessionTurns = sessionTurns.length > 0;

  const handleCopyAnswer = async () => {
    if (!queryAnswer) return;
    const ok = await copyToClipboard(queryAnswer);
    if (!ok) {
      toastErrorOnce("复制失败，请手动复制");
      return;
    }
    setCopied(true);
    window.setTimeout(() => setCopied(false), COPY_FEEDBACK_MS);
  };

  const handleSubmit = () => {
    // 查询入口只在知识源、问题和非运行态同时满足时放行；具体请求/流式状态由上层
    // hook 管理，本视图只负责把交互意图传递出去。
    if (!selectedKnowledgeBase || !question.trim() || querying) return;
    onSubmitQuery();
  };

  const handleKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (
      event.key === "Enter" &&
      !event.shiftKey &&
      !event.nativeEvent.isComposing
    ) {
      event.preventDefault();
      handleSubmit();
    }
  };

  return (
    <div className="workspace-admin-shell mrag-workspace-shell">
      <WorkspaceAdminHeader
        title="MRAG 智能问答工作台"
        description="在选定知识源中检索文件与网页资料，回答、证据和调试数据保持可追溯。"
        icon={DatabaseZap}
        embedded={embedded}
        actions={
          <div className="workspace-admin-toolbar mrag-header-controls">
            <button
              type="button"
              onClick={() => setIsHistoryOpen(true)}
              aria-pressed={isHistoryOpen}
              className={cn(
                "mrag-header-control",
                isHistoryOpen && "mrag-header-control-active",
              )}
            >
              <History className="h-3.5 w-3.5" />
              历史
              <span className="mrag-header-count">{sessions.length}</span>
            </button>
            <button
              type="button"
              onClick={() => setIsLibraryOpen(true)}
              aria-pressed={isLibraryOpen}
              className={cn(
                "mrag-header-control",
                isLibraryOpen && "mrag-header-control-active",
              )}
            >
              <DatabaseZap className="h-3.5 w-3.5" />
              知识源
            </button>
            <button
              type="button"
              onClick={() => setIsEvidenceOpen(true)}
              aria-pressed={isEvidenceOpen}
              className={cn(
                "mrag-header-control",
                isEvidenceOpen && "mrag-header-control-active",
              )}
            >
              <BookOpenText className="h-3.5 w-3.5" />
              证据
              {selectedKnowledgeBase && files.length > 0 ? (
                <span className="mrag-header-count">{files.length}</span>
              ) : null}
            </button>
            {hasQueryResult ? (
              <SimpleTooltip label="清空回答">
              <button
                type="button"
                onClick={onClearQueryResult}
                className="mrag-header-icon-button"
                aria-label="清空回答"
              >
                <Trash2 className="h-3.5 w-3.5" />
              </button>
              </SimpleTooltip>
            ) : null}
          </div>
        }
      />

      <div className="mrag-workspace-body">
        {/* 中央文档区只消费 queryAnswer/queryError/querying；MRAG 原始 chunk 留给调试/证据抽屉，
          避免流式过程文本和最终 Markdown 在主视图重复渲染。 */}
        <div className="relative min-h-0 flex-1 overflow-y-auto">
          <div className="mx-auto w-full max-w-[var(--container-reading)] px-5 pb-44 pt-8 sm:px-8 sm:pt-10">
            <ContentSwap
              stateKey={
                !selectedKnowledgeBase
                  ? knowledgeBasesLoading
                    ? "skeleton"
                    : "empty"
                  : queryAnswer || queryError || querying
                    ? "answer"
                    : hasSessionTurns
                      ? "turns"
                      : filesLoading && files.length === 0
                        ? "skeleton"
                        : files.length
                          ? "ready"
                          : "empty"
              }
            >
            {!selectedKnowledgeBase ? (
              knowledgeBasesLoading ? (
                <CenteredLoading label="正在加载知识源..." />
              ) : (
                <div className="flex min-h-[48vh] items-center justify-center">
                  <EmptyState
                    icon={DatabaseZap}
                    title="先选一个知识源"
                    description="知识源决定 MRAG 的检索范围，选中后再导入文件或网页链接。"
                    action={
                    <Button
                      type="button"
                      variant="action-outline"
                      size="sm"
                      onClick={() => setIsLibraryOpen(true)}
                    >
                      选择知识源
                    </Button>
                  }
                  />
                </div>
              )
            ) : queryAnswer || queryError || querying ? (
              <motion.div
                initial={{
                  opacity: 0,
                  y: 8,
                }}
                animate={{
                  opacity: 1,
                  y: 0,
                }}
                transition={panelEnterTransition}
              >
                {queryError ? (
                  <Alert variant="destructive" className="border-danger-soft bg-danger-soft px-4 py-3 text-ui-caption leading-6">
                    {queryError}
                  </Alert>
                ) : queryAnswer ? (
                  <article className="mrag-document">
                    <MarkdownRenderer
                      markDownContent={queryAnswer}
                      isStreaming={querying}
                    />
                    {!querying ? (
                      <div className="mt-8 flex items-center gap-1 text-chat-text-muted">
                        <SimpleTooltip label={copied ? "已复制" : "复制"}>
                        <Button variant="ghost" size="icon-sm"
                          type="button"
                          onClick={handleCopyAnswer}
                          className="flex h-8 w-8 items-center justify-center rounded-lg transition hover:bg-chat-surface-soft hover:text-chat-text"
                          aria-label={copied ? "已复制" : "复制回答"}
                        >
                          <CopyFeedbackIcon copied={copied} className="size-4" />
                        </Button>
                        </SimpleTooltip>
                      </div>
                    ) : null}
                  </article>
                ) : (
                  <div className="flex items-center justify-center py-20 text-ui-caption text-chat-text-soft">
                    <Spinner className="mr-2 h-4 w-4" />
                    正在检索资料并组织回答...
                  </div>
                )}

                {showDebug && queryRawChunks.length > 0 ? (
                  <motion.div
                    initial={{
                      opacity: 0,
                      y: 8,
                    }}
                    animate={{
                      opacity: 1,
                      y: 0,
                    }}
                    transition={messageEnterTransition}
                    className="mt-8 overflow-hidden rounded-xl border border-chat-border bg-chat-surface"
                  >
                    <div className="flex items-center justify-between border-b border-chat-border px-4 py-2.5">
                      <span className="inline-flex items-center gap-2 text-ui-sm font-normal text-chat-text-soft">
                        <DatabaseZap className="h-3.5 w-3.5" />
                        原始 SSE Chunk
                      </span>
                      <span className="rounded-md bg-chat-surface-soft px-2 py-0.5 text-ui-sm text-chat-text-soft">
                        {queryRawChunks.length} 条
                      </span>
                    </div>
                    <pre className="max-h-[220px] overflow-auto whitespace-pre-wrap px-4 py-3 font-mono text-ui-sm leading-5 text-chat-text-soft">
                      {toPrettyJson(queryRawChunks)}
                    </pre>
                  </motion.div>
                ) : null}
              </motion.div>
            ) : hasSessionTurns ? (
              <div className="space-y-6">
                {sessionTurns.map((turn, index) => (
                  <article
                    key={turn.turnId || `${turn.createdAt}-${index}`}
                    className="mrag-session-item border px-5 py-4"
                  >
                    <div className="mb-3 text-ui-caption font-semibold uppercase tracking-wider text-chat-text-soft">
                      第 {index + 1} 轮
                    </div>
                    <div className="rounded-xl bg-chat-surface-soft px-4 py-3 text-ui-base leading-7 text-chat-text">
                      {turn.question}
                    </div>
                    {turn.errorMessage ? (
                      <Alert variant="destructive" className="border-danger-soft bg-danger-soft mt-3 px-4 py-3 text-ui-caption leading-6">
                        {turn.errorMessage}
                      </Alert>
                    ) : (
                      <div className="mt-4">
                        <MarkdownRenderer
                          markDownContent={turn.answerMarkdown}
                          isStreaming={false}
                        />
                      </div>
                    )}
                  </article>
                ))}
              </div>
            ) : filesLoading && files.length === 0 ? (
              <CenteredLoading label="正在加载资料..." />
            ) : files.length ? (
              <div className="flex min-h-[48vh] flex-col items-center justify-center text-center">
                <div className="flex h-12 w-12 items-center justify-center rounded-lg bg-chat-surface-soft text-chat-text-muted">
                  <Search className="h-5 w-5" />
                </div>
                <h2 className="mt-5 text-display-sm font-semibold text-chat-text">
                  输入问题，开始检索
                </h2>
                <p className="mt-2 max-w-[42ch] text-ui-base leading-7 text-chat-text-muted">
                  回答会以文档形式居中展示，知识源与证据从顶部打开。
                </p>
              </div>
            ) : (
              <div className="flex min-h-[48vh] items-center justify-center">
                <EmptyState
                  icon={UploadCloud}
                  title="先导入资料"
                  description="上传文件或添加网页链接后再提问。"
                  action={
                    <Button
                      type="button"
                      variant="action-outline"
                      size="sm"
                      onClick={() => setIsEvidenceOpen(true)}
                    >
                      打开证据与资料
                    </Button>
                  }
                />
              </div>
            )}
            </ContentSwap>
          </div>
        </div>

        {/* ── Floating composer ── */}
        <div className="mrag-composer-dock pointer-events-none absolute inset-x-0 bottom-0 z-20 px-4 pb-5 pt-10 sm:px-6">
          <div className="pointer-events-auto mx-auto w-full max-w-[var(--container-reading)]">
            <div className="mrag-composer">
              <textarea
                value={question}
                onChange={(e) => onQuestionChange(e.target.value)}
                onKeyDown={handleKeyDown}
                rows={2}
                placeholder="输入你的问题..."
                className="w-full resize-none border-none bg-transparent px-2 py-1.5 text-[length:var(--content-font-size)] leading-7 text-chat-text outline-none placeholder:text-chat-text-soft"
              />
              <div className="mt-1 flex items-center justify-between gap-2 px-1">
                <div className="flex min-w-0 items-center gap-1.5">
                  <Button variant="ghost" size="sm"
                    type="button"
                    onClick={() => setIsEvidenceOpen(true)}
                    className="inline-flex h-8 max-w-[180px] items-center gap-1.5 truncate rounded-full bg-chat-surface-soft px-2.5 text-ui-sm text-chat-text-soft transition hover:text-chat-text"
                    aria-label={
                      selectedKnowledgeBase
                        ? `知识源：${selectedKnowledgeBase.name}`
                        : "选择知识源"
                    }
                  >
                    <DatabaseZap className="h-3.5 w-3.5 shrink-0" />
                    <span className="truncate">
                      {selectedKnowledgeBase
                        ? `${files.length} 份资料`
                        : "未选知识源"}
                    </span>
                  </Button>
                  {queryRawChunks.length > 0 ? (
                    <Button variant="ghost" size="sm"
                      type="button"
                      onClick={() => setShowDebug((value) => !value)}
                      className={cn(
                        "inline-flex h-8 items-center gap-1 rounded-full px-2.5 text-ui-sm font-normal transition",
                        showDebug
                          ? "bg-chat-accent-soft text-chat-accent"
                          : "text-chat-text-muted hover:bg-chat-surface-soft hover:text-chat-text",
                      )}
                    >
                      <DatabaseZap className="h-3 w-3" />
                      调试
                    </Button>
                  ) : null}
                </div>
                <div className="flex items-center gap-2">
                  {querying ? (
                    <Button variant="ghost" size="sm"
                      type="button"
                      onClick={onStopQuery}
                      className="inline-flex h-9 items-center gap-1.5 rounded-full border border-chat-border px-3.5 text-ui-caption font-normal text-chat-text-soft transition hover:bg-chat-surface-soft"
                    >
                      <Square className="h-3.5 w-3.5" />
                      停止
                    </Button>
                  ) : (
                    <SimpleTooltip label="开始提问">
                    <span className="inline-flex">
                    <Button variant="plain" size="icon"
                      type="button"
                      onClick={handleSubmit}
                      disabled={!selectedKnowledgeBase || !question.trim()}
                      className="mrag-send-button flex h-9 w-9 items-center justify-center rounded-full border-action bg-action text-text-on-accent transition hover:bg-action-hover disabled:cursor-not-allowed disabled:opacity-35"
                      aria-label="开始提问"
                    >
                      <SendHorizontal className="h-4 w-4" />
                    </Button>
                    </span>
                    </SimpleTooltip>
                  )}
                </div>
              </div>
            </div>
            {!selectedKnowledgeBase ? (
              <p className="mt-2 text-center text-ui-sm text-chat-text-soft">
                请先从顶部打开知识源，再开始提问
              </p>
            ) : null}
          </div>
        </div>
      </div>

      {/* ── Knowledge source drawer ── */}
      <SideDrawer
        open={isHistoryOpen}
        side="left"
        title="对话历史"
        subtitle="继续上一轮 MRAG 问答"
        onClose={() => setIsHistoryOpen(false)}
        headerExtra={
          <ActionButton
            label="新对话"
            icon={<History className="h-3.5 w-3.5" />}
            onClick={onCreateSession}
            variant="ghost"
          />
        }
      >
        {sessionsError ? (
          <Alert variant="destructive" className="border-danger-soft bg-danger-soft px-3 py-2 text-ui-sm">
            {sessionsError}
          </Alert>
        ) : null}
        {sessionsLoading ? (
          <DrawerSkeletonRows label="正在加载历史对话" />
        ) : sessions.length === 0 ? (
          <div className="py-6 text-center text-ui-sm text-chat-text-soft">
            暂无历史对话
          </div>
        ) : (
          <div className="space-y-2">
            <AnimatePresence initial={false} mode="popLayout">
            {sessions.map((session, index) => (
              <motion.button
                key={session.sessionId}
                {...listItem(index)}
                type="button"
                onClick={() => onSelectSession(session.sessionId)}
                className={cn(
                  "mrag-session-item w-full px-3 py-3 text-left",
                  session.sessionId === activeSessionId ? "font-normal" : "",
                )}
                data-active={session.sessionId === activeSessionId}
              >
                <div className="truncate text-ui-caption font-semibold text-chat-text">
                  {session.title}
                </div>
                <div className="mt-1 line-clamp-2 text-ui-sm leading-5 text-chat-text-soft">
                  {session.latestQuestion || "暂无问题"}
                </div>
              </motion.button>
            ))}
            </AnimatePresence>
          </div>
        )}
      </SideDrawer>

      <SideDrawer
        open={isLibraryOpen}
        side="left"
        title="知识源"
        subtitle="选择问答的上下文范围"
        onClose={() => setIsLibraryOpen(false)}
        headerExtra={
          <ActionButton
            label="刷新"
            icon={<RefreshCcw className="h-3.5 w-3.5" />}
            onClick={onRefreshKnowledgeBases}
            loading={knowledgeBasesLoading}
            variant="ghost"
          />
        }
        footer={
          !isCreateFormOpen ? (
            <button
              type="button"
              onClick={() => setIsCreateFormOpen(true)}
              className="flex w-full items-center justify-center gap-2 rounded-lg border border-dashed border-chat-border py-3 text-ui-caption font-normal text-chat-text-soft transition hover:border-chat-border-strong hover:bg-chat-surface-soft hover:text-chat-text"
            >
              <DatabaseZap className="h-4 w-4" />
              新建知识库
            </button>
          ) : (
            <div className="space-y-2 rounded-xl bg-chat-surface-soft p-3">
              <div className="text-ui-sm font-semibold text-chat-text-soft">
                新建知识库
              </div>
              <input
                value={createKnowledgeBaseName}
                onChange={(e) =>
                  onCreateKnowledgeBaseNameChange(e.target.value)
                }
                placeholder="名称，如：产品知识源"
                className="h-10 w-full rounded-md border border-chat-border bg-chat-surface px-3.5 text-ui-caption text-chat-text outline-none transition placeholder:text-chat-text-soft focus:border-chat-accent/30"
              />
              <textarea
                value={createKnowledgeBaseDesc}
                onChange={(e) =>
                  onCreateKnowledgeBaseDescChange(e.target.value)
                }
                rows={2}
                placeholder="用途描述，可选"
                className="w-full resize-none rounded-md border border-chat-border bg-chat-surface px-3.5 py-2 text-ui-caption text-chat-text outline-none transition placeholder:text-chat-text-soft focus:border-chat-accent/30"
              />
              <div className="flex gap-2">
                <ActionButton
                  label="创建"
                  icon={<DatabaseZap className="h-3.5 w-3.5" />}
                  onClick={onCreateKnowledgeBase}
                  loading={creatingKnowledgeBase}
                  disabled={!createKnowledgeBaseName.trim()}
                  variant="primary"
                />
                <ActionButton
                  label="取消"
                  icon={<X className="h-3.5 w-3.5" />}
                  onClick={() => setIsCreateFormOpen(false)}
                  variant="ghost"
                />
              </div>
            </div>
          )
        }
      >
        <div className="space-y-2 p-3">
          {knowledgeBasesError ? (
            <Alert variant="destructive" className="border-danger-soft bg-danger-soft px-3 py-2 text-ui-sm">
              {knowledgeBasesError}
            </Alert>
          ) : null}

          {knowledgeBases.length ? (
            // key 稳定（kb.id）：增删只动增删项，不整表重挂重播；
            // stagger 延迟经 listItem 封顶 0.24s。
            <div>
              <AnimatePresence initial={false} mode="popLayout">
              {knowledgeBases.map((kb, index) => (
                <motion.div key={kb.id} {...listItem(index)}>
                  <KnowledgeBaseItem
                    knowledgeBase={kb}
                    selected={kb.id === selectedKnowledgeBaseId}
                    onSelect={() => {
                      onSelectKnowledgeBase(kb.id);
                      setIsLibraryOpen(false);
                    }}
                  />
                </motion.div>
              ))}
              </AnimatePresence>
            </div>
          ) : knowledgeBasesLoading ? (
            <DrawerSkeletonRows label="正在加载知识源" />
          ) : (
            <EmptyState
              icon={DatabaseZap}
              title="还没有知识库"
              description="创建一个知识库来开始管理文件"
              action={
                <Button
                  type="button"
                  variant="action-outline"
                  size="sm"
                  onClick={() => setIsCreateFormOpen(true)}
                >
                  新建知识库
                </Button>
              }
            />
          )}
        </div>
      </SideDrawer>

      {/* ── Evidence drawer ── */}
      <SideDrawer
        open={isEvidenceOpen}
        side="right"
        title="证据与资料"
        subtitle={
          selectedKnowledgeBase ? `${files.length} 个资料源` : "先选择知识源"
        }
        onClose={() => setIsEvidenceOpen(false)}
        headerExtra={
          <div className="flex items-center gap-1">
            <ActionButton
              label="刷新"
              icon={<RefreshCcw className="h-3.5 w-3.5" />}
              onClick={onRefreshFiles}
              loading={filesLoading}
              disabled={!selectedKnowledgeBase}
              variant="ghost"
            />
            {selectedKnowledgeBase ? (
              <ActionButton
                label="删除库"
                icon={<Trash2 className="h-3.5 w-3.5" />}
                ariaLabel="删除当前知识库"
                onClick={() => onDeleteKnowledgeBase(selectedKnowledgeBase.id)}
                loading={deletingKnowledgeBaseId === selectedKnowledgeBase.id}
                variant="danger"
              />
            ) : null}
          </div>
        }
      >
        <div className="border-b border-chat-border px-4 py-3">
          <div className="space-y-2">
            <div className="flex flex-wrap gap-2">
              <ActionButton
                label="上传文件"
                icon={<UploadCloud className="h-3.5 w-3.5" />}
                onClick={onUploadFiles}
                loading={uploadingFiles}
                disabled={!selectedKnowledgeBase}
                variant="secondary"
              />
            </div>
            <div className="flex min-w-0 items-center gap-2 rounded-md border border-chat-border bg-chat-surface-soft px-3 py-2">
              <Globe className="h-3.5 w-3.5 shrink-0 text-chat-text-muted" />
              <input
                value={webUrl}
                onChange={(e) => onWebUrlChange(e.target.value)}
                placeholder="粘贴网页链接"
                className="min-w-0 flex-1 border-none bg-transparent text-ui-caption text-chat-text outline-none placeholder:text-chat-text-soft"
                disabled={!selectedKnowledgeBase}
              />
              <ActionButton
                label="添加"
                icon={<Link2 className="h-3.5 w-3.5" />}
                onClick={onAddWebUrl}
                loading={addingWebUrl}
                disabled={!selectedKnowledgeBase || !webUrl.trim()}
                variant="primary"
              />
            </div>
          </div>
        </div>

        <div className="px-3 py-3">
          {filesError ? (
            <Alert variant="destructive" className="border-danger-soft bg-danger-soft mb-3 px-3 py-2 text-ui-sm">
              {filesError}
            </Alert>
          ) : null}

          {!selectedKnowledgeBase ? (
            <div className="flex h-full items-center justify-center py-12">
              <EmptyState
                icon={DatabaseZap}
                title="等待知识源"
                description="选中知识源后，这里会显示可引用的文件和网页。"
                action={
                  <Button
                    type="button"
                    variant="action-outline"
                    size="sm"
                    onClick={() => {
                      setIsEvidenceOpen(false);
                      setIsLibraryOpen(true);
                    }}
                  >
                    选择知识源
                  </Button>
                }
              />
            </div>
          ) : files.length ? (
            <div>
              <AnimatePresence initial={false} mode="popLayout">
              {files.map((file, index) => (
                <motion.div key={file.id} {...listItem(index)}>
                  <FileRecordRow
                    file={file}
                    fullContentActive={
                      fullContentLoading && activeFullContentFileId === file.id
                    }
                    onOpenFullContent={onOpenFullContent}
                    onDelete={onDeleteFile}
                  />
                </motion.div>
              ))}
              </AnimatePresence>
            </div>
          ) : filesLoading ? (
            <DrawerSkeletonRows label="正在刷新文件" />
          ) : (
            <div className="flex h-full items-center justify-center py-12">
              <EmptyState
                icon={UploadCloud}
                title="还没有资料"
                description="上传文件或添加网页链接，回答才有依据。"
                action={
                  <Button
                    type="button"
                    variant="action-outline"
                    size="sm"
                    onClick={onUploadFiles}
                    disabled={uploadingFiles}
                    aria-busy={uploadingFiles || undefined}
                  >
                    上传文件
                  </Button>
                }
              />
            </div>
          )}
        </div>
      </SideDrawer>

      <FullContentPanel
        file={activeFullContentFile}
        open={fullContentDrawerOpen}
        loading={fullContentLoading}
        title={fullContentTitle}
        contentStatus={fullContentStatus}
        errorMessage={fullContentError}
        markdown={fullContentMarkdown}
        onClose={onCloseFullContent}
      />

    </div>
  );
}

export default WorkspaceMRagView;
