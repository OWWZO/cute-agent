import { memo, useState, useCallback, useEffect, useMemo, useRef } from "react";
import {
  defaultRangeExtractor,
  useVirtualizer,
} from "@tanstack/react-virtual";
import { motion } from "motion/react";
import { cn } from "@/lib/utils";
import { SPRING_SOFT, useMotionConfig } from "@/lib/motion";
import { prewarmSharedCompileWorker } from "@/lib/cuteui/compile-client";
import { loadCuteUiStyles } from "@/lib/cuteui/loadCuteUiStyles";
import { useDoneHold } from "@/hooks/useDoneHold";
import {
  Blocks,
  Bot,
  Cpu,
  Flame,
  SquarePen,
  Search,
  MoreHorizontal,
  DatabaseZap,
  MessageSquare,
  MessagesSquare,
  Star,
  WandSparkles,
  X,
  FolderOpen,
  LogOut,
  Wrench,
  ChevronRight,
  ChevronsUpDown,
  ClipboardCheck,
  Keyboard,
  Network,
  Monitor,
  Moon,
  PanelLeftClose,
  PanelLeftOpen,
  Pencil,
  Pin,
  Sun,
  Trash2,
} from "lucide-react";
import {
  setThemePreference,
  useThemePreference,
  type ThemePreference,
} from "@/lib/theme";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { SimpleTooltip, TooltipProvider } from "@/components/ui/tooltip";
import { Expandable } from "@/components/ui/expandable";
import { SessionRowSkeleton } from "@/components/ui/skeleton";
import {
  ContextMenu,
  ContextMenuContent,
  ContextMenuItem,
  ContextMenuTrigger,
} from "@/components/ui/context-menu";
import { Link } from "react-router-dom";
import type { ConversationSessionItem } from "@/services/agentConversation";
import type { SessionTreeNode } from "@/utils/sessionTree";
import type { AuthUser } from "@/stores/auth";
import { ROUTES } from "@/router/routes";
import { toast } from "sonner";
import { toastErrorWithRetry } from "@/lib/toastActions";
import TaskFileSidebar, { type WorkspaceFileItem } from "@/components/ActionView/TaskFileSidebar";

import ConversationSessionActionMenu from "./ConversationSessionActionMenu";
import { CommandPalette, type PaletteCommand } from "./CommandPalette";
import {
  KeyboardShortcutsDialog,
  resolveGlobalShortcut,
} from "./KeyboardShortcuts";
import { canFeatureConversationSession } from "./featuredConversationAdminModel";
import { SIDEBAR_NAV_GROUPS, type SidebarView } from "./sidebarViews";
import { useSessionTree, type SessionTreeApi } from "./useSessionTree";
import {
  estimateSidebarRowSize,
  groupSidebarSessions,
  mergePinnedIndexes,
  shouldVirtualizeSidebarList,
  SIDEBAR_GROUP_HEADER_HEIGHT_PX,
  SIDEBAR_ROW_GAP_PX,
  SIDEBAR_ROW_OVERSCAN,
  SIDEBAR_ROW_PITCH_PX,
  type SidebarListRow,
} from "./sidebarVirtualList";

type NavItem = {
  key: SidebarView;
  label: string;
  icon: React.ComponentType<{ className?: string }>;
};

function channelBadgeLabel(session: ConversationSessionItem) {
  switch ((session.channelChatType || "").toUpperCase()) {
    case "C2C":
      return "QQ · 私聊";
    case "GROUP":
      return "QQ · 群聊";
    default:
      return "QQ";
  }
}

/**
 * 会话状态圆点读真实 status（RUNNING/SUCCESS/FAILED…，本地运行态经
 * mergeRecentSessions 实时合并、跨标签页靠 index-changed 刷新列表）。
 * 选中态只靠行底色表达，圆点不再兼任选中指示。
 */
export function sessionStatusDot(session: ConversationSessionItem): {
  className: string;
  label: string;
} {
  switch ((session.status || "").toUpperCase()) {
    case "RUNNING":
      // 次声部（问题 3）：侧栏只留静态状态色，不脉冲——同屏持续运动
      // 只留轮次状态行主声部。计数变化同样不动画（tabular-nums 静更）。
      return {
        className:
          "border-transparent bg-chat-accent shadow-[0_0_0_3px_var(--apple-accent-soft)]",
        label: "运行中",
      };
    case "WAITING_INPUT":
    case "WAITING":
      // 待审批/待回答比运行中更需要人：橙点 + 行尾标签，不再落 default 透明点。
      return {
        className:
          "border-transparent bg-warning shadow-[0_0_0_3px_var(--apple-warning-soft)]",
        label: "待处理",
      };
    case "FAILED":
    case "ERROR":
      return { className: "border-transparent bg-danger", label: "运行失败" };
    case "SUCCESS":
    case "COMPLETED":
      // 已完成去噪：保留等宽槽位与 aria 标签，视觉上不再每行一个空心点。
      return { className: "border-transparent bg-transparent", label: "已完成" };
    case "CANCELLED":
    case "STOPPED":
      return { className: "border-transparent bg-transparent", label: "已停止" };
    default:
      return { className: "border-transparent bg-transparent", label: "空闲" };
  }
}

/**
 * 状态点渲染：颜色/shadow 走 base 档过渡不瞬灭；刚从运行/待处理
 * 落到已完成时绿停一拍再淡回透明（展开态）/灰（图标栏）。
 * 首屏直接是完成态不闪绿（useDoneHold 只认 true→false 跳变）。
 */
function SessionStatusDot({
  session,
  variant,
}: {
  session: ConversationSessionItem;
  variant: "row" | "rail";
}) {
  const status = (session.status || "").toUpperCase();
  const active =
    status === "RUNNING" || status === "WAITING_INPUT" || status === "WAITING";
  const doneHold = useDoneHold(active);
  const dot = sessionStatusDot(session);
  const showDone =
    doneHold && (status === "SUCCESS" || status === "COMPLETED");
  const className = cn(
    variant === "row"
      ? "size-2.5 shrink-0 rounded-full border-[1.5px]"
      : "size-2 rounded-full border",
    "transition-[background-color,border-color,box-shadow] duration-[var(--duration-base)] ease-out motion-reduce:transition-none",
    showDone
      ? "border-transparent bg-success shadow-[0_0_0_3px_var(--apple-success-soft)]"
      : dot.className,
    // 展开态已完成去噪成透明点；图标栏没有标题，状态点是唯一
    // 信息，空闲/完成也要看得见（绿停一拍期间不叠灰）。
    variant === "rail" &&
      !showDone &&
      dot.className.includes("bg-transparent") &&
      "bg-chat-text-muted/50"
  );
  if (variant === "rail") {
    return <span className={className} aria-hidden />;
  }
  return (
    <span
      role="img"
      aria-label={`会话状态：${dot.label}`}
      className={className}
    />
  );
}

/**
 * document.title 待处理角标：`(2) Cute`。先剥掉旧角标再拼，
 * 计数归零时恢复原标题；纯函数方便单测，effect 只负责落到 document。
 */
export function applyWaitingTitleBadge(title: string, count: number): string {
  const base = title.replace(/^\(\d+\)\s*/, "");
  return count > 0 ? `(${count}) ${base}` : base;
}

export function isWaitingSession(session: ConversationSessionItem): boolean {
  const status = (session.status || "").toUpperCase();
  return status === "WAITING_INPUT" || status === "WAITING";
}

const navItems: NavItem[] = [
  {
    key: "chat",
    label: "对话",
    icon: MessagesSquare,
  },
  {
    key: "mrag",
    label: "MRAG",
    icon: DatabaseZap,
  },
  {
    key: "image-generation",
    label: "生图",
    icon: WandSparkles,
  },
  {
    key: "sub-agents",
    label: "子 Agent",
    icon: Bot,
  },
  {
    key: "models",
    label: "模型",
    icon: Cpu,
  },
  {
    key: "capabilities",
    label: "能力库",
    icon: Blocks,
  },
  {
    key: "channels",
    label: "机器人",
    icon: MessageSquare,
  },
  {
    key: "tools",
    label: "工具",
    icon: Wrench,
  },
  {
    key: "featured",
    label: "精品对话",
    icon: Star,
  },
  {
    key: "task-review",
    label: "任务复盘",
    icon: ClipboardCheck,
  },
];

const navItemByKey = new Map(navItems.map((item) => [item.key, item]));

/**
 * 侧栏行 / 导航项的底色判定。
 *
 * Tailwind v4 的 `hover:` 变体被 `@media (hover: hover)` 门控，环境
 * 报告 hover:none 时 CSS :hover 整条不生效，但 JS mouseenter 照常
 * 触发 —— 于是出现「… 按钮出来了、行底色没变化」。所以底色改由
 * JS hover 状态驱动条件类，与 … 按钮同源；选中态层级最高，hover
 * 不覆盖选中底色。
 */
export function sidebarRowStateClassName(params: {
  isActive: boolean;
  isHovered: boolean;
  /** 选中底色是否由行本身承担；会话行由滑动的选中块承担时为 false。 */
  selectedOnRow?: boolean;
}): string {
  if (params.isActive) {
    return params.selectedOnRow === false
      ? "text-chat-text"
      : "bg-sidebar-selected text-chat-text";
  }
  return params.isHovered
    ? "bg-sidebar-hover text-chat-text"
    : "text-chat-text";
}

type SidebarPanel = "sessions" | "task-files";

type SessionTreeBranchProps = {
  node: SessionTreeNode;
  depth: number;
  selectedSessionId?: string;
  sessionTree: SessionTreeApi;
  onSelectSession: (session: ConversationSessionItem) => void;
};

function SessionTreeBranch({
  node,
  depth,
  selectedSessionId,
  sessionTree,
  onSelectSession,
}: SessionTreeBranchProps) {
  const [childHovered, setChildHovered] = useState(false);
  const child = node.session;
  const childActive = child.sessionId === selectedSessionId;
  const childOpen = sessionTree.isExpanded(child.sessionId);
  const childLoading = sessionTree.isLoading(child.sessionId);
  const children = sessionTree.childrenOf(child.sessionId);
  const canExpand = children.length > 0 || (child.subSessionCount ?? 0) > 0;

  return (
    <div className="relative">
      <span
        aria-hidden
        className="pointer-events-none absolute left-0 top-1/2 h-px w-2 bg-chat-border"
      />
      <div className="relative flex h-8 w-full items-center gap-1 rounded-sm pl-1 pr-0.5">
        {canExpand ? (
          <button
            type="button"
            aria-label={childOpen ? "收起子会话" : "展开子会话"}
            aria-expanded={childOpen}
            onClick={(event) => {
              event.stopPropagation();
              sessionTree.toggle(child.sessionId);
            }}
            // 视觉 16px，透明热区扩到 28px（桌面下限），不挤标题对齐。
            className="relative flex size-4 shrink-0 items-center justify-center rounded text-chat-text-muted transition-colors before:absolute before:-inset-[6px] before:content-[''] hover:text-chat-text"
          >
            <ChevronRight
              className={cn(
                "h-3.5 w-3.5 transition-transform duration-[var(--duration-feedback)]",
                childOpen && "rotate-90"
              )}
            />
          </button>
        ) : (
          <span className="size-4 shrink-0" aria-hidden />
        )}
        <button
          type="button"
          data-session-row-button
          aria-current={childActive ? "true" : undefined}
          onClick={() => onSelectSession(child)}
          onMouseEnter={() => setChildHovered(true)}
          onMouseLeave={() => setChildHovered(false)}
          className={cn(
            "flex h-8 min-w-0 flex-1 items-center gap-2 rounded-sm px-1 text-left transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.98] motion-reduce:transition-none motion-reduce:active:scale-100",
            childActive || childHovered
              ? sidebarRowStateClassName({
                  isActive: childActive,
                  isHovered: childHovered,
                })
              : "text-chat-text-soft"
          )}
        >
          <Bot className="h-3.5 w-3.5 shrink-0 opacity-70" />
          <SimpleTooltip label={child.title || child.sessionId} side="right">
            <span className="min-w-0 flex-1 truncate text-ui-sm">
              {child.title || "子会话"}
            </span>
          </SimpleTooltip>
          {child.subAgentType ? (
            <span className="shrink-0 text-ui-sm text-chat-text-soft">
              {child.subAgentType}
            </span>
          ) : null}
        </button>
      </div>

      <Expandable open={childOpen && canExpand}>
        <div
          className="relative border-l border-chat-border pl-2"
          style={{ marginLeft: 6 + depth * 2 }}
        >
          {childLoading ? (
            <div className="px-2 py-1.5 text-ui-sm text-chat-text-soft">
              加载子会话...
            </div>
          ) : children.length === 0 ? (
            <div className="px-2 py-1.5 text-ui-sm text-chat-text-soft">
              无子会话
            </div>
          ) : (
            children.map((descendant) => (
              <SessionTreeBranch
                key={descendant.session.sessionId}
                node={descendant}
                depth={depth + 1}
                selectedSessionId={selectedSessionId}
                sessionTree={sessionTree}
                onSelectSession={onSelectSession}
              />
            ))
          )}
        </div>
      </Expandable>
    </div>
  );
}

const THEME_OPTIONS: { value: ThemePreference; label: string; icon: typeof Sun }[] = [
  { value: "system", label: "跟随系统", icon: Monitor },
  { value: "light", label: "亮色", icon: Sun },
  { value: "dark", label: "暗色", icon: Moon },
];

/**
 * 主题三态菜单：点开直接选，跟随系统 / 亮色 / 暗色一目了然。
 * 旧的单按钮循环（system → light → dark）在系统为亮色时第一击无视觉变化，
 * 已废弃；选择经 lib/theme 显式落盘，刷新保持。
 */
function ThemeToggleButton() {
  const [hovered, setHovered] = useState(false);
  const pref = useThemePreference();
  const current =
    THEME_OPTIONS.find((option) => option.value === pref) ?? THEME_OPTIONS[0];
  const Icon = current.icon;
  return (
    <DropdownMenu>
      <SimpleTooltip label={`主题：${current.label}`} side="right">
        <span className="inline-flex">
          <DropdownMenuTrigger asChild>
            <button
              type="button"
              onMouseEnter={() => setHovered(true)}
              onMouseLeave={() => setHovered(false)}
              className={cn(
                "inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-sm transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.96] focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] motion-reduce:transition-none",
                hovered
                  ? "bg-sidebar-hover text-chat-text"
                  : "text-chat-text-muted"
              )}
              aria-label={`主题：${current.label}，点击选择`}
            >
              <Icon className="h-4 w-4" />
            </button>
          </DropdownMenuTrigger>
        </span>
      </SimpleTooltip>
      <DropdownMenuContent align="end" side="top" sideOffset={8} className="w-40 [transition-duration:var(--duration-quick)] [transition-timing-function:var(--ease-pop)]">
        <DropdownMenuLabel>主题</DropdownMenuLabel>
        <DropdownMenuRadioGroup
          value={pref}
          onValueChange={(value) =>
            setThemePreference(value as ThemePreference)
          }
        >
          {THEME_OPTIONS.map((option) => {
            const OptionIcon = option.icon;
            return (
              <DropdownMenuRadioItem key={option.value} value={option.value}>
                <OptionIcon className="h-4 w-4" />
                {option.label}
              </DropdownMenuRadioItem>
            );
          })}
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

function AccountSummary(props: {
  user: AuthUser | null;
  onLogout: () => void;
}) {
  const { user, onLogout } = props;
  const [rowHovered, setRowHovered] = useState(false);
  const themePref = useThemePreference();
  if (!user) {
    return (
      <div className="flex items-center justify-between px-0">
      <Link
        to={ROUTES.LOGIN}
        className="flex h-8 items-center rounded-sm px-2 text-ui-caption font-normal text-chat-text-soft transition-[color,transform] duration-[var(--duration-layer-exit)] hover:text-chat-text active:scale-[0.98] motion-reduce:transition-none"
      >
        登录 / 注册
      </Link>
      <ThemeToggleButton />
      </div>
    );
  }

  const account = user.account?.trim();
  const displayName =
    user.nickname?.trim() || user.username?.trim() || account || "用户";

  // 底部用户区收成一行：头像 + 名称 + chevron，主题与退出进同一菜单，
  // 不再两个图标按钮与名称平级抢层级。
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          onMouseEnter={() => setRowHovered(true)}
          onMouseLeave={() => setRowHovered(false)}
          aria-label={`账户：${displayName}，打开账户菜单`}
          className={cn(
            "flex w-full min-w-0 items-center gap-2 rounded-sm px-2 py-1 text-left transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.99] focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] motion-reduce:transition-none motion-reduce:active:scale-100",
            rowHovered ? "bg-sidebar-hover" : "bg-transparent"
          )}
        >
          <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-chat-accent text-ui-sm font-semibold text-text-on-accent">
            {displayName.slice(0, 1).toUpperCase()}
          </span>
          <span className="min-w-0 flex-1">
            <span className="block truncate text-ui-caption font-semibold text-chat-text">
              {displayName}
            </span>
            {account && account !== displayName ? (
              <span className="block truncate text-ui-sm text-chat-text-soft">
                {account}
              </span>
            ) : null}
          </span>
          <ChevronsUpDown
            className="h-4 w-4 shrink-0 text-chat-text-muted"
            aria-hidden
          />
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="start" side="top" sideOffset={8} className="w-52 [transition-duration:var(--duration-quick)] [transition-timing-function:var(--ease-pop)]">
        <DropdownMenuLabel className="truncate">{displayName}</DropdownMenuLabel>
        <DropdownMenuSeparator />
        <DropdownMenuLabel>主题</DropdownMenuLabel>
        <DropdownMenuRadioGroup
          value={themePref}
          onValueChange={(value) =>
            setThemePreference(value as ThemePreference)
          }
        >
          {THEME_OPTIONS.map((option) => {
            const OptionIcon = option.icon;
            return (
              <DropdownMenuRadioItem key={option.value} value={option.value}>
                <OptionIcon className="h-4 w-4" />
                {option.label}
              </DropdownMenuRadioItem>
            );
          })}
        </DropdownMenuRadioGroup>
        <DropdownMenuSeparator />
        <DropdownMenuItem variant="destructive" onSelect={onLogout}>
          <LogOut className="h-4 w-4" />
          退出登录
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

type SessionRowProps = {
  session: ConversationSessionItem;
  virtualized: boolean;
  isActive: boolean;
  isExpanded: boolean;
  treeOpen: boolean;
  treeLoading: boolean;
  treeChildren: SessionTreeNode[];
  /** 仅展开树时传选中 id：折叠行不因选中变化重渲染。 */
  selectedChildSessionId?: string;
  renamingDraft: string | null;
  renameSubmitting: boolean;
  reduceMotion: boolean;
  sessionTree: SessionTreeApi;
  onSelectSession: (session: ConversationSessionItem) => void;
  onToggleTree: (sessionId: string) => void;
  onOpenAgentTree?: (session: ConversationSessionItem) => void;
  onExpandedChange: (sessionId: string, open: boolean) => void;
  onManageFeatured: (session: ConversationSessionItem) => void;
  onRename: (session: ConversationSessionItem) => void;
  onPin: (session: ConversationSessionItem) => void;
  onDelete: (session: ConversationSessionItem) => void;
  onRenameDraftChange: (sessionId: string, draft: string) => void;
  onCommitRename: (source: "enter" | "blur") => void;
  onCancelRename: () => void;
};

const EMPTY_TREE_CHILDREN: SessionTreeNode[] = [];

/**
 * 行 memo 比较：会话对象每次列表刷新都是新引用（服务端整页替换、
 * 本地合并重建），按引用比较 memo 永远失效。改按行真正用到的
 * 字段比较，字段没变就跳过整行重渲染；回调要求父级保持引用稳定。
 * 树状态集合只在展开时比较：后代展开/加载要刷新本行，折叠行
 * 不被无关的树变化拖着重渲染。
 */
export function areSessionRowPropsEqual(
  previous: SessionRowProps,
  next: SessionRowProps
): boolean {
  const a = previous.session;
  const b = next.session;
  if (
    a.sessionId !== b.sessionId ||
    a.title !== b.title ||
    a.status !== b.status ||
    a.bindingId !== b.bindingId ||
    a.channelChatType !== b.channelChatType ||
    a.visitorLabel !== b.visitorLabel ||
    a.pinnedAt !== b.pinnedAt ||
    a.subSessionCount !== b.subSessionCount ||
    a.runCount !== b.runCount ||
    a.latestQueryText !== b.latestQueryText ||
    a.lastActiveAt !== b.lastActiveAt
  ) {
    return false;
  }
  if (
    previous.virtualized !== next.virtualized ||
    previous.isActive !== next.isActive ||
    previous.isExpanded !== next.isExpanded ||
    previous.treeOpen !== next.treeOpen ||
    previous.treeLoading !== next.treeLoading ||
    previous.treeChildren !== next.treeChildren ||
    previous.selectedChildSessionId !== next.selectedChildSessionId ||
    previous.renamingDraft !== next.renamingDraft ||
    previous.renameSubmitting !== next.renameSubmitting ||
    previous.reduceMotion !== next.reduceMotion
  ) {
    return false;
  }
  if (
    next.treeOpen &&
    (previous.sessionTree.expandedIds !== next.sessionTree.expandedIds ||
      previous.sessionTree.loadingIds !== next.sessionTree.loadingIds ||
      previous.sessionTree.treeByNode !== next.sessionTree.treeByNode)
  ) {
    return false;
  }
  return (
    previous.onSelectSession === next.onSelectSession &&
    previous.onToggleTree === next.onToggleTree &&
    previous.onOpenAgentTree === next.onOpenAgentTree &&
    previous.onExpandedChange === next.onExpandedChange &&
    previous.onManageFeatured === next.onManageFeatured &&
    previous.onRename === next.onRename &&
    previous.onPin === next.onPin &&
    previous.onDelete === next.onDelete &&
    previous.onRenameDraftChange === next.onRenameDraftChange &&
    previous.onCommitRename === next.onCommitRename &&
    previous.onCancelRename === next.onCancelRename
  );
}

/**
 * 会话行（memo）：hover 状态下沉行内，划过列表只重渲染进/出
 * 的两行，不再全侧栏重渲染。右键菜单与「…」菜单懒挂载：首次
 * 右键/点「…」才挂 Radix 菜单（挂载即打开），平时每行不背
 * 两套菜单的 Root/Trigger；悬停不挂，避免扫过列表逐行重挂。
 * 子会话 Expandable 同理，首次展开才挂。
 */
const SessionRow = memo(function SessionRow(props: SessionRowProps) {
  const {
    session,
    virtualized,
    isActive,
    isExpanded,
    treeOpen,
    treeLoading,
    treeChildren: children,
    selectedChildSessionId,
    renamingDraft,
    renameSubmitting,
    reduceMotion,
    sessionTree,
    onSelectSession,
    onToggleTree,
    onOpenAgentTree,
    onExpandedChange,
    onManageFeatured,
    onRename,
    onPin,
    onDelete,
    onRenameDraftChange,
    onCommitRename,
    onCancelRename,
  } = props;
  const [isHovered, setHovered] = useState(false);
  const [menusArmed, setMenusArmed] = useState(false);
  const menusArmedRef = useRef(false);
  const [treeEverOpened, setTreeEverOpened] = useState(treeOpen);
  const rowRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (treeOpen) {
      setTreeEverOpened(true);
    }
  }, [treeOpen]);
  const armMenus = useCallback(() => {
    menusArmedRef.current = true;
    setMenusArmed(true);
  }, []);
  const handleRowContextMenu = useCallback(
    (event: React.MouseEvent) => {
      if (menusArmedRef.current) {
        return;
      }
      // 首次右键：先挂菜单，再把右键事件重放到已挂载的触发器上
      // 打开菜单，用户不需要右键第二次。原生菜单必须先拦下。
      event.preventDefault();
      event.stopPropagation();
      const { clientX, clientY } = event;
      armMenus();
      requestAnimationFrame(() => {
        rowRef.current?.dispatchEvent(
          new MouseEvent("contextmenu", {
            bubbles: true,
            cancelable: true,
            clientX,
            clientY,
            button: 2,
          })
        );
      });
    },
    [armMenus]
  );
  // 只有明确知道有子会话时才展示箭头。本地新建但尚未落库的会话、
  // 以及旧接口没带计数时都不能让用户点进一个不存在的树。
  const canExpand = (session.subSessionCount ?? 0) > 0;
  const channelBadge = session.bindingId ? (
    <span className="shrink-0 rounded bg-chat-surface-muted px-1.5 py-0.5 text-ui-xs font-normal text-chat-text-soft">
      {channelBadgeLabel(session)}
    </span>
  ) : null;
  const statusDotNode = <SessionStatusDot session={session} variant="row" />;
  const canManageFeatured = canFeatureConversationSession(session);

  const actionButton = (
    <button
      type="button"
      aria-label="会话操作"
      // 开菜单不能冒泡成行选中；已挂菜单时开合由 Radix Trigger
      // 接管，未挂时首次点击挂菜单并直接打开（受控 open 随挂载
      // 生效，不需要用户再点第二次）。
      onClick={(e) => {
        e.stopPropagation();
        if (!menusArmed) {
          armMenus();
          onExpandedChange(session.sessionId, true);
        }
      }}
      className="relative rounded-sm bg-chat-surface-muted p-0.5 text-chat-text-muted transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] before:absolute before:-inset-[5px] before:content-[''] hover:text-chat-text active:scale-[0.96] motion-reduce:transition-none"
    >
      <MoreHorizontal className="h-3.5 w-3.5" />
    </button>
  );

  const rowContent = (
      <div
        ref={rowRef}
        data-session-id={session.sessionId}
        className="relative"
        onMouseEnter={() => setHovered(true)}
        onMouseLeave={() => setHovered(false)}
        onContextMenu={handleRowContextMenu}
      >
        {isActive && !virtualized ? (
          <motion.div
            layoutId={reduceMotion ? undefined : "sidebar-active"}
            className="pointer-events-none absolute inset-x-0 top-0 h-8 rounded-sm bg-sidebar-selected"
            // 选中块在列表间「滑」过去而不是淡入淡出：弹簧给位移一点
            // 轻微回弹，手感接近原生列表选择器。reduced 时仍渲染高亮，
            // 只是瞬时切换，不做可感知位移。虚拟化时改由虚拟容器内
            // 的单块承担（见 selectedVirtualItem），行内不再挂块。
            transition={reduceMotion ? { duration: 0 } : SPRING_SOFT}
          />
        ) : null}
        {/* 行容器只是排版与底色：选中会话是里面的真 button，展开/Agent 树/…
            是它的兄弟节点，不再出现 role=button 里嵌多个 Tab 停靠点。 */}
        <div
          className={cn(
            // 标题优先占满行宽：更多/Agent 树按钮是悬停覆盖层，不常驻占位，
            // 否则标题在 280px 侧栏里只剩一半宽度就开始截断。
            "group relative z-[1] flex h-8 w-full items-center gap-2 rounded-sm px-2 text-left transition-[width,background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.98] focus-within:bg-sidebar-hover motion-reduce:transition-none motion-reduce:active:scale-100",
            // 选中底色由上方滑动块承担，行本身只在非选中 hover 时上底色，
            // 与 … 按钮共用 isHovered，选中层级不被 hover 覆盖。
            // hover 底色由 Glide 滑块承担，行本身不再上底色，
            // 否则滑块与行底色叠加变深、滑动感消失。
            sidebarRowStateClassName({
              isActive,
              isHovered: false,
              selectedOnRow: false,
            })
          )}
        >
          {/* 展开箭头：点它拉子会话，点行本身仍是切换会话。
              没有子会话时只留等宽占位，保证标题左对齐不跳动。 */}
          {canExpand ? (
            <button
              type="button"
              aria-label={treeOpen ? "收起子会话" : "展开子会话"}
              aria-expanded={treeOpen}
              onClick={(e) => {
                e.stopPropagation();
                onToggleTree(session.sessionId);
              }}
              // 视觉 16px，透明热区扩到 28px（桌面下限），不挤标题对齐。
              className="relative flex size-4 shrink-0 items-center justify-center rounded text-chat-text-muted transition-colors before:absolute before:-inset-[6px] before:content-[''] hover:text-chat-text"
            >
              <ChevronRight
                className={cn(
                  "h-3.5 w-3.5 transition-transform duration-[var(--duration-feedback)]",
                  treeOpen && "rotate-90"
                )}
              />
            </button>
          ) : (
            <span className="size-4 shrink-0" aria-hidden />
          )}
          {renamingDraft !== null ? (
            <>
              {statusDotNode}
              {channelBadge}
              <input
              autoFocus
              value={renamingDraft ?? ""}
              disabled={renameSubmitting}
              maxLength={80}
              aria-label="重命名会话"
              onFocus={(e) => e.currentTarget.select()}
              onContextMenu={(e) => e.stopPropagation()}
              onClick={(e) => e.stopPropagation()}
              onMouseDown={(e) => e.stopPropagation()}
              onChange={(e) =>
                onRenameDraftChange(session.sessionId, e.target.value)
              }
              onBlur={() => {
                void onCommitRename("blur");
              }}
              onKeyDown={(e) => {
                e.stopPropagation();
                // 输入法选词的回车 / Esc 不提交、不取消重命名。
                if (e.nativeEvent.isComposing || e.keyCode === 229) {
                  return;
                }
                if (e.key === "Enter") {
                  e.preventDefault();
                  void onCommitRename("enter");
                }
                if (e.key === "Escape") {
                  e.preventDefault();
                  onCancelRename();
                }
              }}
              className="min-w-0 flex-1 rounded border border-chat-border bg-chat-surface px-1.5 py-0.5 text-ui-base font-normal text-chat-text outline-none focus:border-chat-accent"
            />
              {(renamingDraft?.length ?? 0) >= 72 ? (
                <span
                  aria-live="polite"
                  className="shrink-0 text-ui-sm tabular-nums text-chat-text-soft"
                >
                  {(renamingDraft?.length ?? 0)}/80
                </span>
              ) : null}
            </>
          ) : (
            <button
              type="button"
              data-session-row-button
              aria-current={isActive ? "true" : undefined}
              onClick={() => onSelectSession(session)}
              onDoubleClick={(e) => {
                e.stopPropagation();
                onRename(session);
              }}
              className={cn(
                "flex min-w-0 flex-1 cursor-pointer items-center gap-2 self-stretch text-left",
                // … / Agent 树是绝对定位覆盖层：标题预留其宽度再截断，
                // 不让文字钻到按钮底下重叠。
                // 操作图标预留固定槽位：hover 前后标题截断点不变，不跳动。
                canExpand ? "pr-[52px]" : "pr-7"
              )}
            >
              {statusDotNode}
              {channelBadge}
              <SimpleTooltip
                label={session.title || "未命名会话"}
                side="right"
              >
                <span className="min-w-0 flex-1 truncate text-ui-base font-medium">
                  {session.title || "未命名会话"}
                </span>
              </SimpleTooltip>
              {isWaitingSession(session) ? (
                <span className="shrink-0 rounded-full bg-warning-soft px-1.5 py-0.5 text-ui-xs font-normal text-warning">
                  待处理
                </span>
              ) : null}
              {session.pinnedAt ? (
                <Pin
                  className="h-3 w-3 shrink-0 text-chat-text-muted"
                  aria-label="已置顶"
                />
              ) : null}
            </button>
          )}
          {canExpand ? (
            <SimpleTooltip label="查看 Agent 树" side="right">
            <button
              type="button"
              aria-label="查看 Agent 树"
              onClick={(e) => {
                e.stopPropagation();
                onOpenAgentTree?.(session);
              }}
              // 视觉 20px，透明热区扩到 28px。
              className={cn(
                "absolute right-8 top-1/2 z-[2] flex size-5 -translate-y-1/2 items-center justify-center rounded-sm bg-chat-surface-muted text-chat-text-muted transition-[opacity,translate,transform,color] duration-[var(--duration-layer-exit)] before:absolute before:-inset-1 before:content-[''] hover:text-chat-text focus-visible:opacity-100 active:scale-[0.96] motion-reduce:transition-none",
                isHovered || isActive
                  ? "translate-x-0 opacity-100"
                  : "pointer-events-none translate-x-1 opacity-0 [@media(hover:none)]:pointer-events-auto [@media(hover:none)]:translate-x-0 [@media(hover:none)]:opacity-100"
              )}
            >
              <Network className="h-3.5 w-3.5" />
            </button>
            </SimpleTooltip>
          ) : null}
          {session.bindingId && session.visitorLabel ? (
            <span className="shrink-0 text-ui-sm text-chat-text-soft">
              {session.visitorLabel}
            </span>
          ) : null}
          <span
            className={cn(
              "absolute right-1 top-1/2 z-[2] -translate-y-1/2 transition-[opacity,translate,transform] duration-[var(--duration-feedback)] focus-within:pointer-events-auto focus-within:translate-x-0 focus-within:opacity-100 [@media(hover:none)]:pointer-events-auto [@media(hover:none)]:translate-x-0 [@media(hover:none)]:opacity-100",
              isHovered || isExpanded || isActive
                ? "translate-x-0 opacity-100"
                : "pointer-events-none translate-x-1 opacity-0"
            )}
          >
            {menusArmed ? (
            <ConversationSessionActionMenu
              session={session}
              canManageFeatured={canManageFeatured}
              open={isExpanded}
              onOpenChange={(nextOpen) =>
                onExpandedChange(session.sessionId, nextOpen)
              }
              onManageFeatured={onManageFeatured}
              onRename={onRename}
              onPin={onPin}
              onDelete={onDelete}
            >
              {actionButton}
            </ConversationSessionActionMenu>
            ) : (
              actionButton
            )}
          </span>
        </div>

        {/* 子会话分支：一条竖线 + 每个子节点一根横线连到父行，
            与「主会话延伸出子会话」的树形直觉一致。 */}
        {canExpand && (treeOpen || treeEverOpened) ? (
        <Expandable open={treeOpen}>
          <div className="relative ml-[18px] border-l border-chat-border pl-2">
            {treeLoading ? (
              <div className="px-2 py-1.5 text-ui-sm text-chat-text-soft">
                加载子会话...
              </div>
            ) : children.length === 0 ? (
              <div className="px-2 py-1.5 text-ui-sm text-chat-text-soft">
                无子会话
              </div>
            ) : (
              children.map((node) => (
                <SessionTreeBranch
                  key={node.session.sessionId}
                  node={node}
                  depth={0}
                  selectedSessionId={selectedChildSessionId}
                  sessionTree={sessionTree}
                  onSelectSession={onSelectSession}
                />
              ))
            )}
          </div>
        </Expandable>
        ) : null}

      </div>
  );
  if (!menusArmed) {
    return rowContent;
  }
  return (
    <ContextMenu>
      <ContextMenuTrigger asChild>{rowContent}</ContextMenuTrigger>
      <ContextMenuContent
        className="w-44 [transition-duration:var(--duration-quick)] [transition-timing-function:var(--ease-pop)]"
        onClick={(event) => event.stopPropagation()}
      >
        <ContextMenuItem
          disabled={!canManageFeatured}
          onSelect={() => onManageFeatured(session)}
        >
          <Star className="h-3.5 w-3.5" />
          <span className="flex min-w-0 flex-col">
            <span>设为精品</span>
            {!canManageFeatured ? (
              <span className="text-ui-sm leading-tight text-chat-text-soft">
                {session.bindingId
                  ? "QQ 会话不能设为精品"
                  : "请先让该会话至少产生一轮内容，再设为精品"}
              </span>
            ) : null}
          </span>
        </ContextMenuItem>
        <ContextMenuItem onSelect={() => onRename(session)}>
          <Pencil className="h-3.5 w-3.5" />
          <span>重命名</span>
        </ContextMenuItem>
        <ContextMenuItem onSelect={() => onPin(session)}>
          <Pin className="h-3.5 w-3.5" />
          <span>{session.pinnedAt ? "取消置顶" : "置顶"}</span>
        </ContextMenuItem>
        <ContextMenuItem
          variant="destructive"
          onSelect={() => onDelete(session)}
        >
          <Trash2 className="h-3.5 w-3.5" />
          <span>删除</span>
        </ContextMenuItem>
      </ContextMenuContent>
    </ContextMenu>
  );
}, areSessionRowPropsEqual);

type ConversationSidebarProps = {
  activeView: SidebarView;
  recentSessions: ConversationSessionItem[];
  recentSessionsLoading: boolean;
  recentSessionsLoadingMore: boolean;
  recentSessionsHasMore: boolean;
  searchResults: ConversationSessionItem[] | null;
  searchLoading: boolean;
  /** 列表/搜索加载失败文案；非空时显示错误+重试，不伪装成空态。 */
  recentSessionsError?: string | null;
  searchError?: string | null;
  onRetryRecentSessions?: () => void;
  onRetrySearch?: () => void;
  onSearchSessions: (query: string) => void;
  sessionTreeRevision?: number;
  selectedSessionId?: string;
  canOpenTaskFiles: boolean;
  user: AuthUser | null;
  sidebarPanel?: SidebarPanel;
  /** 会话文件清单：侧栏文件面板的唯一数据源。 */
  taskFiles?: CHAT.TFile[];
  selectedTaskFileKey?: string;
  onNewChat: () => void;
  onSelectSession: (session: ConversationSessionItem) => void;
  onLoadMoreRecentSessions: () => void;
  onChangeView: (view: SidebarView) => void;
  onManageFeaturedConversation: (session: ConversationSessionItem) => void;
  onOpenTaskFiles?: () => void;
  onCloseTaskFiles?: () => void;
  onSelectTaskFile?: (file: WorkspaceFileItem) => void;
  onRefreshTaskFiles?: () => void;
  onRequestClose?: () => void;
  /** 桌面图标栏模式（64px）：只留图标 + 真实状态点，移动抽屉不传。 */
  collapsed?: boolean;
  onToggleCollapsed?: () => void;
  onLogout: () => void;
  onOpenAgentTree?: (session: ConversationSessionItem) => void;
  onRenameSession?: (sessionId: string, title: string) => Promise<void> | void;
  onPinSession?: (session: ConversationSessionItem) => void;
  onDeleteSession?: (session: ConversationSessionItem) => void;
};

const ConversationSidebar = memo(function ConversationSidebar(
  props: ConversationSidebarProps
) {
  const {
    activeView,
    recentSessions,
    recentSessionsLoading,
    recentSessionsLoadingMore,
    recentSessionsHasMore,
    searchResults,
    searchLoading,
    recentSessionsError,
    searchError,
    onRetryRecentSessions,
    onRetrySearch,
    onSearchSessions,
    sessionTreeRevision = 0,
    selectedSessionId,
    canOpenTaskFiles,
    user,
    sidebarPanel = "sessions",
    taskFiles,
    selectedTaskFileKey,
    onNewChat,
    onSelectSession,
    onLoadMoreRecentSessions,
    onChangeView,
    onManageFeaturedConversation,
    onOpenTaskFiles,
    onCloseTaskFiles,
    onSelectTaskFile,
    onRefreshTaskFiles,
    onRequestClose,
    collapsed = false,
    onToggleCollapsed,
    onOpenAgentTree,
    onRenameSession,
    onPinSession,
    onDeleteSession,
    onLogout,
  } = props;

  // 会话搜索是居中模态（与命令面板同语言：背景变暗 + 毛玻璃），
  // 不再在侧栏里就地展开搜索栏顶动列表。
  const [searchPaletteOpen, setSearchPaletteOpen] = useState(false);
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [shortcutsOpen, setShortcutsOpen] = useState(false);
  // 导航 / 新建 / 搜索等侧栏 chrome 的 hover 与会话行同源走 JS 状态，
  // 不用被 @media (hover: hover) 门控的 CSS hover: 变体。
  const [hoveredChromeKey, setHoveredChromeKey] = useState<string | null>(
    null
  );
  const chromeHoverProps = (key: string) => ({
    onMouseEnter: () => setHoveredChromeKey(key),
    onMouseLeave: () =>
      setHoveredChromeKey((previous) => (previous === key ? null : previous)),
  });
  // Glide 高亮滑块：hover 底色不是每行各自亮起，而是单块在行间
  // 滑动（参考 SidebarNav 的 GlideMenu）。滑块位置经 DOM 直写
  // transform，不进 React state——划过列表零重渲染，不回退行
  // memo。虚拟/非虚拟共用内容坐标：滑块挂在列表内容层内随滚动
  // 一起走，行绝对定位时按行矩形相对内容层定位即可跟随。
  const glideRef = useRef<HTMLDivElement | null>(null);
  const glideVisibleRef = useRef(false);
  const glideRowIdRef = useRef<string | null>(null);
  const hideGlide = useCallback(() => {
    glideVisibleRef.current = false;
    glideRowIdRef.current = null;
    if (glideRef.current) {
      glideRef.current.style.opacity = "0";
    }
  }, []);
  const handleListGlideMove = useCallback(
    (event: React.MouseEvent<HTMLDivElement>) => {
      const glide = glideRef.current;
      if (!glide) return;
      const row = (event.target as HTMLElement).closest?.(
        "[data-session-id]"
      ) as HTMLElement | null;
      const content = glide.parentElement;
      if (!row || !content) {
        hideGlide();
        return;
      }
      const rowId = row.getAttribute("data-session-id");
      if (glideVisibleRef.current && glideRowIdRef.current === rowId) {
        return;
      }
      const y =
        row.getBoundingClientRect().top -
        content.getBoundingClientRect().top;
      if (!glideVisibleRef.current) {
        // 重新出现时先瞬时落位再淡入，不从上次位置横穿列表。
        glide.style.transition = "none";
        glide.style.transform = `translateY(${y}px)`;
        void glide.offsetHeight;
        glide.style.transition = "";
      } else {
        glide.style.transform = `translateY(${y}px)`;
      }
      glide.style.opacity = "1";
      glideVisibleRef.current = true;
      glideRowIdRef.current = rowId;
    },
    [hideGlide]
  );
  const [focusedSessionId, setFocusedSessionId] = useState<string | null>(null);
  const [, setScrollElement] = useState<HTMLDivElement | null>(null);
  const [expandedSessionId, setExpandedSessionId] = useState<string | null>(
    null
  );
  const [renaming, setRenaming] = useState<{
    sessionId: string;
    originalTitle: string;
    draft: string;
  } | null>(null);
  const [renameSubmitting, setRenameSubmitting] = useState(false);
  const renameSubmittingRef = useRef(false);
  const sessionTree = useSessionTree(sessionTreeRevision);
  const recentSessionsListRef = useRef<HTMLDivElement>(null);
  // 收缩/展开交叉淡入期间完整栏保持挂载（固定宽裁剪），scrollTop
  // 本就不会丢；仍显式保存/恢复，兜住任务文件面板切换等卸载路径，
  // 展开回来落在离开时的位置而不是列表顶部。
  const savedListScrollTopRef = useRef(0);
  const lastWheelLoadAtRef = useRef(0);
  const { reduce } = useMotionConfig();
  // 展开回来时把会话列表 scrollTop 恢复到收缩前的位置（双层常驻时
  // 本就未丢，这里兜住面板切换等卸载路径的显式恢复）。
  const previousCollapsedRef = useRef(collapsed);
  useEffect(() => {
    const wasCollapsed = previousCollapsedRef.current;
    previousCollapsedRef.current = collapsed;
    if (wasCollapsed && !collapsed) {
      const element = recentSessionsListRef.current;
      if (element && savedListScrollTopRef.current > 0) {
        element.scrollTop = savedListScrollTopRef.current;
      }
    }
  }, [collapsed]);

  // 搜索结果只进模态面板，侧栏列表永远是常态全集。
  const filteredSessions = recentSessions;
  // 只统计已加载的会话，分页未加载部分不在计数内。
  const runningSessionCount = useMemo(
    () =>
      recentSessions.filter(
        (session) => (session.status || "").toUpperCase() === "RUNNING"
      ).length,
    [recentSessions]
  );
  const waitingSessions = useMemo(
    () => recentSessions.filter(isWaitingSession),
    [recentSessions]
  );
  const waitingSessionCount = waitingSessions.length;
  useEffect(() => {
    if (typeof document === "undefined") {
      return;
    }
    document.title = applyWaitingTitleBadge(
      document.title,
      waitingSessionCount
    );
    return () => {
      document.title = applyWaitingTitleBadge(document.title, 0);
    };
  }, [waitingSessionCount]);
  // 常态按日期分组，组头作为普通行进虚拟列表，
  // 估高/钉住逻辑统一走 rows。分组含全量 Date.parse，
  // 列表引用不变时不重算（hover/选中等无关渲染直接复用）。
  const listRows: SidebarListRow<ConversationSessionItem>[] = useMemo(
    () => groupSidebarSessions(filteredSessions),
    [filteredSessions]
  );
  // sessionId → 行号 Map：钉住/高亮定位 O(1)，不再每次渲染
  // 多次 findIndex 全表扫。
  const rowIndexMap = useMemo(() => {
    const map = new Map<string, number>();
    listRows.forEach((row, index) => {
      if (row.kind === "session") {
        map.set(row.session.sessionId, index);
      }
    });
    return map;
  }, [listRows]);
  const rowIndexBySessionId = useCallback(
    (sessionId?: string | null) =>
      sessionId ? (rowIndexMap.get(sessionId) ?? null) : null,
    [rowIndexMap]
  );

  // 会话列表虚拟化：超过阈值才启用（见 sidebarVirtualList），
  // 阈值以下全量渲染，选中动画/Tab 顺序/滚动与改造前一致。
  // getScrollElement 必须引用稳定，否则 tanstack 反复重绑监听、
  // 虚拟化静默失效（VirtualizedTurnList 已踩过这个坑）。
  const virtualized = shouldVirtualizeSidebarList(filteredSessions.length);
  const getScrollElement = useCallback(
    () => recentSessionsListRef.current,
    []
  );
  const handleListRef = useCallback((element: HTMLDivElement | null) => {
    if (!element && recentSessionsListRef.current) {
      savedListScrollTopRef.current =
        recentSessionsListRef.current.scrollTop;
    }
    recentSessionsListRef.current = element;
    if (element && savedListScrollTopRef.current > 0) {
      element.scrollTop = savedListScrollTopRef.current;
    }
    // 触发一次重渲染，让 virtualizer 在容器挂载后拿到滚动元素
    setScrollElement(element);
  }, []);
  // 选中/开菜单/重命名中/聚焦的行滚出视口也不卸载：
  // 菜单与输入框不会随滚动消失，焦点不丢，选中态始终在 DOM 里。
  const pinnedIndexes = useMemo(
    () => [
      rowIndexBySessionId(selectedSessionId),
      rowIndexBySessionId(expandedSessionId),
      rowIndexBySessionId(renaming?.sessionId),
      rowIndexBySessionId(focusedSessionId),
    ],
    [
      expandedSessionId,
      focusedSessionId,
      renaming?.sessionId,
      rowIndexBySessionId,
      selectedSessionId,
    ]
  );
  // virtualizer 回调引用稳定：内联函数每次渲染新建会让 tanstack
  // 反复重算窗口。listRows/sessionTree 经 ref 读最新值。
  const listRowsRef = useRef(listRows);
  listRowsRef.current = listRows;
  const sessionTreeRef = useRef(sessionTree);
  sessionTreeRef.current = sessionTree;
  const estimateRowSize = useCallback((index: number) => {
    const row = listRowsRef.current[index];
    if (!row) {
      return SIDEBAR_ROW_PITCH_PX;
    }
    if (row.kind === "header") {
      return SIDEBAR_GROUP_HEADER_HEIGHT_PX + SIDEBAR_ROW_GAP_PX;
    }
    return estimateSidebarRowSize({
      treeOpen: sessionTreeRef.current.isExpanded(row.session.sessionId),
      childCount: sessionTreeRef.current.childrenOf(row.session.sessionId)
        .length,
    });
  }, []);
  const getRowItemKey = useCallback(
    (index: number) => listRowsRef.current[index]?.key ?? index,
    []
  );
  const rangeExtractor = useCallback(
    (range: Parameters<typeof defaultRangeExtractor>[0]) =>
      mergePinnedIndexes(
        defaultRangeExtractor(range),
        pinnedIndexes,
        listRowsRef.current.length
      ),
    [pinnedIndexes]
  );
  const sessionVirtualizer = useVirtualizer({
    count: virtualized ? listRows.length : 0,
    getScrollElement,
    estimateSize: estimateRowSize,
    overscan: SIDEBAR_ROW_OVERSCAN,
    getItemKey: getRowItemKey,
    rangeExtractor,
    // 首帧/静态渲染时滚动元素还没量到尺寸，先按一屏估窗口，
    // 挂载后由真实容器尺寸接管。
    initialRect: { width: 0, height: 600 },
  });

  // 虚拟容器内的选中高亮单块：选中行被 pin 进虚拟窗口（见
  // pinnedIndexes），据其 start 定位，选中切换时单块在容器内滑动，
  // 不再每行各挂一块静态底色。
  const virtualItems = virtualized
    ? sessionVirtualizer.getVirtualItems()
    : [];
  const selectedVirtualItem = virtualItems.find(
    (item) => item.index === rowIndexBySessionId(selectedSessionId)
  );
  // 选中高亮长距离切换瞬时落位：跨屏弹簧飞掠像屏闪，
  // 只有相邻切换才滑。阈值约一屏。
  const previousSelectedStartRef = useRef<number | null>(null);
  const selectedStart = selectedVirtualItem?.start ?? null;
  const highlightInstant =
    previousSelectedStartRef.current === null ||
    selectedStart === null ||
    Math.abs(selectedStart - previousSelectedStartRef.current) > 600;
  useEffect(() => {
    previousSelectedStartRef.current = selectedStart;
  }, [selectedStart]);

  const handleListFocusCapture = useCallback(
    (event: React.FocusEvent<HTMLDivElement>) => {
      const row = (event.target as HTMLElement).closest?.("[data-session-id]");
      setFocusedSessionId(row?.getAttribute("data-session-id") ?? null);
    },
    []
  );

  const handleListBlurCapture = useCallback(
    (event: React.FocusEvent<HTMLDivElement>) => {
      if (!event.currentTarget.contains(event.relatedTarget as Node | null)) {
        setFocusedSessionId(null);
      }
    },
    []
  );

  const openSearchPalette = useCallback(() => {
    setSearchPaletteOpen(true);
  }, []);
  const handleSearchPaletteOpenChange = useCallback(
    (next: boolean) => {
      setSearchPaletteOpen(next);
      if (!next) {
        // 关模态即清搜索词，搜索结果不泄漏到下次打开。
        onSearchSessions("");
      }
    },
    [onSearchSessions]
  );

  const handleChangeView = useCallback(
    (view: SidebarView) => {
      onChangeView(view);
    },
    [onChangeView]
  );
  const handleNewChat = useCallback(() => {
    onNewChat();
  }, [onNewChat]);
  const handleSelectSession = useCallback(
    (targetSession: ConversationSessionItem) => {
      // 选中瞬间预热编译 Worker 与样式：历史内容到达后首屏块
      // 立刻进编译，不等挂载才冷启动。
      prewarmSharedCompileWorker();
      void loadCuteUiStyles().catch(() => undefined);
      onSelectSession(targetSession);
    },
    [onSelectSession]
  );

  // 全局快捷键最小集：⌘K 命令面板 / ⌘⇧O 新建 / ⌘/ 与 ? 说明。
  // 命令面板与会话搜索模态共用 onSearchSessions，关闭时清空搜索词。
  // 其他弹窗打开时不抢键。
  const handlePaletteOpenChange = useCallback(
    (next: boolean) => {
      setPaletteOpen(next);
      if (!next) {
        onSearchSessions("");
      }
    },
    [onSearchSessions]
  );
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      const action = resolveGlobalShortcut(event);
      if (!action) return;
      const otherDialogOpen =
        !paletteOpen &&
        !searchPaletteOpen &&
        !shortcutsOpen &&
        Boolean(
          document.querySelector(
            '[role="dialog"]:not([data-state="closed"]), [role="alertdialog"]:not([data-state="closed"])'
          )
        );
      if (otherDialogOpen) return;
      if (action === "palette") {
        event.preventDefault();
        handlePaletteOpenChange(!paletteOpen);
      } else if (action === "new-chat") {
        if (paletteOpen || searchPaletteOpen || shortcutsOpen) return;
        event.preventDefault();
        handleNewChat();
      } else {
        event.preventDefault();
        setShortcutsOpen((previous) => !previous);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [
    handleNewChat,
    handlePaletteOpenChange,
    paletteOpen,
    searchPaletteOpen,
    shortcutsOpen,
  ]);

  // 命令数组 memo：保活的命令面板列表项靠引用稳定跳过重渲染，
  // 侧栏其它状态变化不重建整份命令列表（问题 9）。
  const paletteCommands: PaletteCommand[] = useMemo(
    () => [
      {
        id: "new-chat",
        label: "新建任务",
        keywords: "new chat 新建会话",
        shortcut: "⌘⇧O",
        icon: <SquarePen />,
        run: handleNewChat,
      },
      {
        id: "keyboard-shortcuts",
        label: "键盘快捷键",
        keywords: "shortcuts 快捷键 help",
        shortcut: "⌘/",
        icon: <Keyboard />,
        run: () => setShortcutsOpen(true),
      },
      ...navItems.map((item) => {
        const Icon = item.icon;
        return {
          id: `view:${item.key}`,
          label: `切换到${item.label}`,
          keywords: item.key,
          icon: <Icon />,
          run: () => handleChangeView(item.key),
        };
      }),
      {
        id: "sidebar-search",
        label: "搜索会话",
        keywords: "search 搜索",
        icon: <Search />,
        run: openSearchPalette,
      },
      ...THEME_OPTIONS.map((option) => {
        const Icon = option.icon;
        return {
          id: `theme:${option.value}`,
          label: `主题：${option.label}`,
          keywords: "theme 主题",
          icon: <Icon />,
          run: () => setThemePreference(option.value),
        };
      }),
    ],
    [handleChangeView, handleNewChat, openSearchPalette]
  );

  const handleRecentSessionsScroll = useCallback(() => {
    const element = recentSessionsListRef.current;
    if (element) {
      savedListScrollTopRef.current = element.scrollTop;
    }
    if (
      !element ||
      !recentSessionsHasMore ||
      recentSessionsLoadingMore
    ) {
      return;
    }
    if (element.scrollHeight - element.scrollTop - element.clientHeight <= 80) {
      onLoadMoreRecentSessions();
    }
  }, [
    filteredSessions.length,
    onLoadMoreRecentSessions,
    recentSessionsHasMore,
    recentSessionsLoadingMore,
  ]);

  const handleRecentSessionsWheel = useCallback(
    (event: React.WheelEvent<HTMLDivElement>) => {
      const element = event.currentTarget;
      if (
        event.deltaY <= 0 ||
        !recentSessionsHasMore ||
        recentSessionsLoadingMore ||
        element.scrollHeight - element.scrollTop - element.clientHeight > 80
      ) {
        return;
      }
      const now = Date.now();
      if (now - lastWheelLoadAtRef.current < 500) {
        return;
      }
      lastWheelLoadAtRef.current = now;
      onLoadMoreRecentSessions();
    },
    [onLoadMoreRecentSessions, recentSessionsHasMore, recentSessionsLoadingMore]
  );

  const handlePinSession = useCallback(
    (session: ConversationSessionItem) => {
      setExpandedSessionId(null);
      onPinSession?.(session);
    },
    [onPinSession]
  );

  const handleDeleteSession = useCallback(
    (session: ConversationSessionItem) => {
      setExpandedSessionId(null);
      onDeleteSession?.(session);
    },
    [onDeleteSession]
  );

  const handleManageFeatured = useCallback(
    (session: ConversationSessionItem) => {
      setExpandedSessionId(null);
      onManageFeaturedConversation(session);
    },
    [onManageFeaturedConversation]
  );

  const startRename = useCallback((session: ConversationSessionItem) => {
    setExpandedSessionId(null);
    if (renameSubmittingRef.current) {
      return;
    }
    if (!onRenameSession) {
      toast.warning("当前会话不支持重命名");
      return;
    }
    setRenaming({
      sessionId: session.sessionId,
      originalTitle: session.title || "",
      draft: session.title || "",
    });
  }, [onRenameSession]);

  const restoreRenameFocus = useCallback((sessionId: string) => {
    requestAnimationFrame(() => {
      recentSessionsListRef.current
        ?.querySelector<HTMLElement>(
          `[data-session-id="${CSS.escape(sessionId)}"] [data-session-row-button]`
        )
        ?.focus();
    });
  }, []);

  const cancelRename = useCallback(() => {
    if (renameSubmittingRef.current) {
      return;
    }
    const sessionId = renaming?.sessionId;
    setRenaming(null);
    if (sessionId) restoreRenameFocus(sessionId);
  }, [renaming, restoreRenameFocus]);

  const commitRename = useCallback(
    async (source: "enter" | "blur" = "enter") => {
      if (!renaming || renameSubmittingRef.current) {
        return;
      }
      const { sessionId, originalTitle, draft } = renaming;
      const nextTitle = draft.trim();
      if (!nextTitle) {
        // 空标题不静默吞掉：回车时留在编辑态改，失焦时取消并说明。
        toast.warning("标题不能为空");
        if (source === "blur") {
          setRenaming(null);
        }
        return;
      }
      if (nextTitle === originalTitle.trim()) {
        // 无操作不训人：直接退出编辑态，焦点归还该行。
        setRenaming(null);
        if (source === "enter") restoreRenameFocus(sessionId);
        return;
      }
      if (!onRenameSession) {
        toast.warning("当前会话不支持重命名");
        setRenaming(null);
        return;
      }
      renameSubmittingRef.current = true;
      setRenameSubmitting(true);
      // 先关编辑框，让乐观标题直接上行；失败再带着草稿重新打开。
      // 标题变化本身可见，不再弹成功 toast。
      setRenaming(null);
      if (source === "enter") restoreRenameFocus(sessionId);
      try {
        await onRenameSession(sessionId, nextTitle);
      } catch (error) {
        console.error("重命名会话失败", error);
        toastErrorWithRetry(
          error instanceof Error ? error.message : "重命名失败，请稍后重试",
          () => void commitRename("enter")
        );
        setRenaming({ sessionId, originalTitle, draft: nextTitle });
      } finally {
        renameSubmittingRef.current = false;
        setRenameSubmitting(false);
      }
    },
    [onRenameSession, renaming, restoreRenameFocus]
  );


  // 行回调引用稳定化：commit/cancel 依赖 renaming 状态，经 ref
  // 转发后给行的是恒定引用，行 memo 不被重命名状态变化击穿。
  const commitRenameRef = useRef(commitRename);
  commitRenameRef.current = commitRename;
  const cancelRenameRef = useRef(cancelRename);
  cancelRenameRef.current = cancelRename;
  const handleRowCommitRename = useCallback(
    (source: "enter" | "blur") => {
      void commitRenameRef.current(source);
    },
    []
  );
  const handleRowCancelRename = useCallback(() => {
    cancelRenameRef.current();
  }, []);
  const handleRowRenameDraftChange = useCallback(
    (sessionId: string, draft: string) => {
      setRenaming((current) =>
        current?.sessionId === sessionId ? { ...current, draft } : current
      );
    },
    []
  );
  const handleRowExpandedChange = useCallback(
    (sessionId: string, open: boolean) => {
      setExpandedSessionId(open ? sessionId : null);
    },
    []
  );

  const buildSessionRow = (
    session: ConversationSessionItem,
    rowVirtualized: boolean
  ) => {
    const treeOpen = sessionTree.isExpanded(session.sessionId);
    return (
      <SessionRow
        key={session.sessionId}
        session={session}
        virtualized={rowVirtualized}
        isActive={session.sessionId === selectedSessionId}
        isExpanded={session.sessionId === expandedSessionId}
        treeOpen={treeOpen}
        treeLoading={treeOpen && sessionTree.isLoading(session.sessionId)}
        treeChildren={
          treeOpen
            ? sessionTree.childrenOf(session.sessionId)
            : EMPTY_TREE_CHILDREN
        }
        selectedChildSessionId={treeOpen ? selectedSessionId : undefined}
        renamingDraft={
          renaming?.sessionId === session.sessionId ? renaming.draft : null
        }
        renameSubmitting={
          renaming?.sessionId === session.sessionId && renameSubmitting
        }
        reduceMotion={reduce}
        sessionTree={sessionTree}
        onSelectSession={handleSelectSession}
        onToggleTree={sessionTree.toggle}
        onOpenAgentTree={onOpenAgentTree}
        onExpandedChange={handleRowExpandedChange}
        onManageFeatured={handleManageFeatured}
        onRename={startRename}
        onPin={handlePinSession}
        onDelete={handleDeleteSession}
        onRenameDraftChange={handleRowRenameDraftChange}
        onCommitRename={handleRowCommitRename}
        onCancelRename={handleRowCancelRename}
      />
    );
  };

  const isTaskFilesPanel =
    canOpenTaskFiles && sidebarPanel === "task-files";
  // 图标栏（P2）：双栏工作区时把侧栏收成 64px，只留高频入口与
  // 会话真实状态点；灰底与展开态同源（bg-chat-nav 实色结构面）。
  // 搜索/命令面板仍可达：放大镜直接开居中搜索模态，不必先展开侧栏。
  const effectiveCollapsed =
    collapsed && !!onToggleCollapsed && !isTaskFilesPanel;
  // 收缩/展开：图标栏与完整栏双层常驻交叉淡入（见下方 return），
  // 这里只备好图标栏内容，不再提前 return 换树——换树会让列表卸载、
  // scrollTop 归零，宽度动画期间内容还会被挤压重排。
  const railContent = onToggleCollapsed ? (() => {
    const railBtn = (key: string, active: boolean) =>
      cn(
        "relative inline-flex size-10 items-center justify-center rounded-sm transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.98] motion-reduce:transition-none motion-reduce:active:scale-100",
        sidebarRowStateClassName({
          isActive: active,
          isHovered: hoveredChromeKey === key,
        })
      );
    return (
      <div
        className="flex h-full w-16 min-w-0 flex-col items-center overflow-x-hidden overflow-y-auto bg-chat-nav py-2 scrollbar-thin"
        data-sidebar-collapsed="true"
      >
        <SimpleTooltip label="展开侧栏" side="right">
          <button
            type="button"
            onClick={onToggleCollapsed}
            {...chromeHoverProps("expand-sidebar")}
            className={railBtn("expand-sidebar", false)}
            aria-label="展开侧栏"
            aria-expanded={false}
          >
            <PanelLeftOpen className="h-[18px] w-[18px]" />
          </button>
        </SimpleTooltip>
        <SimpleTooltip label="新建任务" side="right">
          <button
            type="button"
            onClick={handleNewChat}
            {...chromeHoverProps("rail-new-chat")}
            className={railBtn("rail-new-chat", false)}
            aria-label="新建任务"
          >
            <SquarePen className="h-[18px] w-[18px]" />
          </button>
        </SimpleTooltip>
        <SimpleTooltip label="搜索会话" side="right">
          <button
            type="button"
            onClick={openSearchPalette}
            {...chromeHoverProps("rail-search")}
            className={railBtn("rail-search", false)}
            aria-label="搜索会话"
          >
            <Search className="h-[18px] w-[18px]" />
          </button>
        </SimpleTooltip>
        <div className="my-2 h-px w-6 bg-chat-border" aria-hidden />
        <nav aria-label="主导航" className="flex flex-col items-center gap-1">
          {SIDEBAR_NAV_GROUPS.map((group) => (
            <div
              key={group.key}
              role="group"
              aria-label={group.label}
              className="flex flex-col items-center gap-1"
            >
              {group.views.map((view) => {
                const item = navItemByKey.get(view);
                if (!item) return null;
                const Icon = item.icon;
                return (
                  <SimpleTooltip key={view} label={item.label} side="right">
                    <button
                      type="button"
                      onClick={() => handleChangeView(view)}
                      {...chromeHoverProps(`rail-nav:${view}`)}
                      className={railBtn(
                        `rail-nav:${view}`,
                        activeView === view
                      )}
                      aria-label={item.label}
                      aria-current={activeView === view ? "page" : undefined}
                    >
                      <Icon className="h-[18px] w-[18px]" />
                    </button>
                  </SimpleTooltip>
                );
              })}
            </div>
          ))}
          <SimpleTooltip label="AI热点" side="right">
            <Link
              to={ROUTES.HOTSPOT}
              {...chromeHoverProps("rail-nav:hotspot")}
              className={railBtn("rail-nav:hotspot", false)}
              aria-label="AI热点"
            >
              <Flame className="h-[18px] w-[18px]" />
            </Link>
          </SimpleTooltip>
        </nav>
        <div className="my-2 h-px w-6 bg-chat-border" aria-hidden />
        <div
          className="flex min-h-0 flex-1 flex-col items-center gap-1 overflow-y-auto scrollbar-thin"
          aria-label="最近会话状态"
        >
          {recentSessions.slice(0, 12).map((session) => {
            const dot = sessionStatusDot(session);
            const title = session.title?.trim() || "未命名会话";
            return (
              <SimpleTooltip
                key={session.sessionId}
                label={`${title} · ${dot.label}`}
                side="right"
              >
                <button
                  type="button"
                  onClick={() => handleSelectSession(session)}
                  {...chromeHoverProps(`rail-session:${session.sessionId}`)}
                  className={cn(
                    "inline-flex size-8 shrink-0 items-center justify-center rounded-sm transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.96] motion-reduce:transition-none motion-reduce:active:scale-100",
                    sidebarRowStateClassName({
                      isActive: session.sessionId === selectedSessionId,
                      isHovered:
                        hoveredChromeKey ===
                        `rail-session:${session.sessionId}`,
                    })
                  )}
                  aria-label={`${title}，${dot.label}`}
                >
                  <SessionStatusDot session={session} variant="rail" />
                </button>
              </SimpleTooltip>
            );
          })}
        </div>
        <SimpleTooltip label="退出登录" side="right">
          <button
            type="button"
            onClick={onLogout}
            {...chromeHoverProps("rail-logout")}
            className={railBtn("rail-logout", false)}
            aria-label="退出登录"
          >
            <LogOut className="h-[18px] w-[18px]" />
          </button>
        </SimpleTooltip>
      </div>
    );
  })() : null;

  const fullContent = (
    // 侧栏用 --chat-nav 实色：它是与内容区并列的结构面，不是浮层。
    // 半透明 + 模糊只在真正浮起的层（移动端抽屉遮罩）上才有意义；
    // 侧栏套材质会因 --page-gradient 是纯白而糊成一片，丢掉与主区的层次。
    <div
      className={cn(
        "flex h-full min-w-0 flex-col overflow-x-hidden bg-chat-nav",
        // 内层固定宽：外层宽度动画只裁剪不挤压，标题/行宽不重排。
        onToggleCollapsed
          ? "w-[var(--apple-sidebar-width)] shrink-0"
          : "w-full border-r-[0.5px] border-chat-border"
      )}
    >
      {/* 顶部操作区 — Manus 侧栏风格 */}
      <div className="flex h-14 shrink-0 items-center justify-between px-4">
        <div className="text-ui-xl font-semibold tracking-[-0.02em] text-chat-text">
          Cute
        </div>
        <div className="flex items-center gap-0.5">
          {onToggleCollapsed ? (
            <SimpleTooltip label="收起侧栏">
              <button
                type="button"
                onClick={onToggleCollapsed}
                {...chromeHoverProps("collapse-sidebar")}
                className={cn(
                  "inline-flex h-8 w-8 items-center justify-center rounded-sm transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.96] motion-reduce:transition-none motion-reduce:active:scale-100",
                  hoveredChromeKey === "collapse-sidebar"
                    ? "bg-sidebar-hover text-chat-text"
                    : "text-chat-text-soft"
                )}
                aria-label="收起侧栏"
                aria-expanded={true}
              >
                <PanelLeftClose className="h-[18px] w-[18px]" />
              </button>
            </SimpleTooltip>
          ) : null}
          {!isTaskFilesPanel ? (
            <>
              <SimpleTooltip label="搜索会话">
              <button
                type="button"
                onClick={openSearchPalette}
                {...chromeHoverProps("search")}
                className={cn(
                  "inline-flex h-8 w-8 items-center justify-center rounded-sm transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.96] motion-reduce:transition-none motion-reduce:active:scale-100",
                  hoveredChromeKey === "search"
                    ? "bg-sidebar-hover text-chat-text"
                    : "text-chat-text-soft"
                )}
                aria-label="搜索会话"
              >
                <Search className="h-[18px] w-[18px]" />
              </button>
              </SimpleTooltip>
              <SimpleTooltip label="命令面板 ⌘K">
              <button
                type="button"
                onClick={() => setPaletteOpen(true)}
                {...chromeHoverProps("command-palette")}
                className={cn(
                  "inline-flex h-8 w-8 items-center justify-center rounded-sm transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.96] motion-reduce:transition-none motion-reduce:active:scale-100",
                  hoveredChromeKey === "command-palette"
                    ? "bg-sidebar-hover text-chat-text"
                    : "text-chat-text-soft"
                )}
                aria-label="命令面板（⌘K）"
                aria-keyshortcuts="Meta+K Control+K"
              >
                <Keyboard className="h-[18px] w-[18px]" />
              </button>
              </SimpleTooltip>
            </>
          ) : null}
          {onRequestClose ? (
            <button
              type="button"
              onClick={onRequestClose}
              {...chromeHoverProps("close-sidebar")}
              className={cn(
                "inline-flex h-8 w-8 items-center justify-center rounded-sm transition-[background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.96] motion-reduce:transition-none lg:hidden",
                hoveredChromeKey === "close-sidebar"
                  ? "bg-sidebar-hover text-chat-text"
                  : "text-chat-text-soft"
              )}
              aria-label="关闭侧边栏"
            >
              <X className="h-[18px] w-[18px]" />
            </button>
          ) : null}
        </div>
      </div>

      {!isTaskFilesPanel ? (
        <div className="shrink-0 px-2 pb-1">
          <button
            type="button"
            onClick={handleNewChat}
            aria-keyshortcuts="Meta+Shift+O Control+Shift+O"
            {...chromeHoverProps("new-chat")}
            className={cn(
              "flex h-8 w-full items-center gap-2.5 rounded-sm px-2 text-ui-base font-medium transition-[width,background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.98] motion-reduce:transition-none motion-reduce:active:scale-100",
              sidebarRowStateClassName({
                isActive: false,
                isHovered: hoveredChromeKey === "new-chat",
              })
            )}
          >
            <SquarePen className="h-[18px] w-[18px]" />
            <span>新建任务</span>
          </button>

        </div>
      ) : null}

      {isTaskFilesPanel ? (
        <div className="flex min-h-0 flex-1 flex-col">
          <TaskFileSidebar
            files={taskFiles}
            selectedFileKey={selectedTaskFileKey}
            sessionId={selectedSessionId}
            onSelectFile={onSelectTaskFile}
            onBack={() => onCloseTaskFiles?.()}
            onRefresh={onRefreshTaskFiles}
          />
          <div className="shrink-0 px-2 py-2.5">
            <AccountSummary user={user} onLogout={onLogout} />
          </div>
        </div>
      ) : (
        <>
          {/* 导航区（P2）：按频率分组（工作空间/智能体/会话），
              组内仍两列网格省纵向空间还给会话列表；组头只做
              扫读锚点，不可点、不折叠。 */}
          <nav aria-label="主导航" className="shrink-0 px-2 py-1">
            {SIDEBAR_NAV_GROUPS.map((group) => (
              <div key={group.key} role="group" aria-label={group.label}>
                <div className="px-2 pb-1 pt-2 text-ui-sm font-normal text-chat-text-soft">
                  {group.label}
                </div>
                <div className="grid grid-cols-2 gap-0.5">
                  {group.views.map((view) => {
                    const item = navItemByKey.get(view);
                    if (!item) return null;
                    const Icon = item.icon;
                    const isActive = activeView === view;
                    return (
                      <button
                        key={view}
                        type="button"
                        onClick={() => handleChangeView(view)}
                        {...chromeHoverProps(`nav:${view}`)}
                        className={cn(
                          "flex h-8 w-full min-w-0 items-center gap-2 rounded-sm px-2 text-ui-caption font-medium transition-[width,background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.98] motion-reduce:transition-none motion-reduce:active:scale-100",
                          sidebarRowStateClassName({
                            isActive,
                            isHovered: hoveredChromeKey === `nav:${view}`,
                          })
                        )}
                        aria-current={isActive ? "page" : undefined}
                      >
                        <Icon className="h-4 w-4 shrink-0" />
                        <span className="min-w-0 truncate">{item.label}</span>
                      </button>
                    );
                  })}
                  {group.key === "workspace" ? (
                    <Link
                      to={ROUTES.HOTSPOT}
                      {...chromeHoverProps("nav:hotspot")}
                      className={cn(
                        "flex h-8 w-full min-w-0 items-center gap-2 rounded-sm px-2 text-ui-caption font-medium transition-[width,background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.98] motion-reduce:transition-none motion-reduce:active:scale-100",
                        sidebarRowStateClassName({
                          isActive: false,
                          isHovered: hoveredChromeKey === "nav:hotspot",
                        })
                      )}
                    >
                      <Flame className="h-4 w-4 shrink-0" />
                      <span className="min-w-0 truncate">AI热点</span>
                    </Link>
                  ) : null}
                </div>
              </div>
            ))}
          </nav>

          {/* 最近会话 */}
          <div className="flex min-h-0 flex-1 flex-col px-2 pt-3">
            <div className="mb-1.5 flex items-center justify-between px-2">
              <span className="flex items-center gap-2 text-ui-sm font-normal text-chat-text-soft">
                会话
                {runningSessionCount > 0 ? (
                  <span
                    role="status"
                    className="inline-flex items-center gap-1 rounded-full bg-chat-accent-soft px-2 py-1 text-ui-xs text-chat-accent tabular-nums"
                  >
                    <span className="size-1.5 rounded-full bg-chat-accent" aria-hidden />
                    {runningSessionCount} 运行中
                  </span>
                ) : null}
                {waitingSessionCount > 0 ? (
                  <button
                    type="button"
                    onClick={() => {
                      const first = waitingSessions[0];
                      if (first) {
                        handleSelectSession(first);
                      }
                    }}
                    className="inline-flex items-center gap-1 rounded-full bg-warning-soft px-2 py-1 text-ui-xs text-warning tabular-nums transition-colors hover:bg-warning-soft/80"
                    aria-label={`${waitingSessionCount} 个会话待处理，点击打开第一个`}
                  >
                    <span className="size-1.5 rounded-full bg-warning" aria-hidden />
                    {waitingSessionCount} 待处理
                  </button>
                ) : null}
              </span>
              {recentSessionsLoading && filteredSessions.length > 0 ? (
                <span role="status" className="text-ui-sm text-chat-text-soft">
                  加载中...
                </span>
              ) : null}
            </div>

            {recentSessionsError && filteredSessions.length > 0 ? (
              <div className="mb-1.5 flex items-center justify-between gap-2 rounded-md bg-fill-2 px-2 py-1.5 text-ui-sm text-chat-text-soft">
                <span className="min-w-0 truncate">列表刷新失败，显示的是上次结果</span>
                <button
                  type="button"
                  onClick={() => onRetryRecentSessions?.()}
                  className="shrink-0 font-normal text-chat-accent"
                >
                  重试
                </button>
              </div>
            ) : null}
            <div
              ref={handleListRef}
              onScroll={() => {
                // 滚动时指针下的行已换，滑块先收起，mousemove 再落位。
                hideGlide();
                handleRecentSessionsScroll();
              }}
              onMouseMove={handleListGlideMove}
              onMouseLeave={hideGlide}
              onWheel={handleRecentSessionsWheel}
              onFocusCapture={handleListFocusCapture}
              onBlurCapture={handleListBlurCapture}
              aria-busy={recentSessionsLoading || undefined}
              className="cute-overlay-scrollbar min-w-0 flex-1 overflow-x-hidden overflow-y-auto scrollbar-thin"
            >
              {recentSessionsError && filteredSessions.length === 0 && !recentSessionsLoading ? (
                <div className="px-2 py-4 text-center text-ui-sm text-chat-text-soft">
                  <p>会话列表加载失败：{recentSessionsError}</p>
                  <button
                    type="button"
                    onClick={() => onRetryRecentSessions?.()}
                    className="mt-2 rounded-md px-2 py-1 font-normal text-chat-accent transition-colors hover:bg-fill-2"
                  >
                    重试
                  </button>
                </div>
              ) : filteredSessions.length === 0 && recentSessionsLoading ? (
                <SessionRowSkeleton />
              ) : filteredSessions.length === 0 && !recentSessionsLoading ? (
                <div className="px-2 py-4 text-center text-ui-sm text-chat-text-soft">
                  <p>暂无会话</p>
                  <button
                    type="button"
                    onClick={handleNewChat}
                    className="mt-2 rounded-md px-2 py-1 font-normal text-chat-accent transition-colors hover:bg-fill-2"
                  >
                    新建任务
                  </button>
                </div>
              ) : filteredSessions.length ? (
                virtualized ? (
                  <div
                    className="relative w-full"
                    style={{ height: sessionVirtualizer.getTotalSize() }}
                  >
<div
                        ref={glideRef}
                        data-sidebar-glide="true"
                        aria-hidden
                        className={cn(
                          "pointer-events-none absolute inset-x-0 top-0 z-0 h-8 rounded-[7px] bg-sidebar-hover opacity-0 will-change-transform",
                          reduce
                            ? "transition-none"
                            : "transition-[transform,opacity] duration-[var(--duration-base)] ease-[var(--ease-sidebar)]"
                        )}
                      />
                    {selectedVirtualItem ? (
                      <motion.div
                        data-sidebar-virtual-active="true"
                        aria-hidden
                        className="pointer-events-none absolute inset-x-0 top-0 h-8 rounded-sm bg-sidebar-selected"
                        initial={false}
                        animate={{ y: selectedVirtualItem.start }}
                        transition={
                          reduce || highlightInstant
                            ? { duration: 0 }
                            : SPRING_SOFT
                        }
                      />
                    ) : null}
                    {virtualItems.map((virtualRow) => {
                      const row = listRows[virtualRow.index];
                      if (!row) {
                        return null;
                      }
                      return (
                        // 虚拟行直接 transform 定位，不走弹簧：
                        // 滚动挂载/测量修正时行必须与滚动位置严格
                        // 同步，弹簧追赶会拖出成串虚影。置顶/删除
                        // 重排瞬时落位，选中高亮块保留滑动。
                        <div
                          key={virtualRow.key}
                          data-index={virtualRow.index}
                          ref={(element) => {
                            // 固定行高行不测量：估高即真实高，
                            // 动态修正只会让后续行整体偏移跳动。
                            // 只有展开子会话树的行高度可变才测。
                            if (
                              element &&
                              row.kind === "session" &&
                              sessionTree.isExpanded(row.session.sessionId)
                            ) {
                              sessionVirtualizer.measureElement(element);
                            }
                          }}
                          className="absolute left-0 top-0 w-full"
                          style={{
                            transform: `translateY(${virtualRow.start}px)`,
                            paddingBottom: SIDEBAR_ROW_GAP_PX,
                            zIndex:
                              row.kind === "session" &&
                              row.session.sessionId === expandedSessionId
                                ? 20
                                : undefined,
                          }}
                        >
                          {row.kind === "header" ? (
                            <div
                              className="flex items-end gap-2 px-2 pb-2 text-ui-sm font-normal text-chat-text-soft"
                              style={{
                                height: SIDEBAR_GROUP_HEADER_HEIGHT_PX,
                              }}
                            >
                              <span>{row.label}</span>
                              <span className="tabular-nums text-chat-text-muted">{row.count}</span>
                            </div>
                          ) : (
                            buildSessionRow(row.session, true)
                          )}
                        </div>
                      );
                    })}
                  </div>
                ) : (
                  <div className="relative flex flex-col gap-px">
                    <div
                      ref={glideRef}
                      data-sidebar-glide="true"
                      aria-hidden
                      className={cn(
                        "pointer-events-none absolute inset-x-0 top-0 z-0 h-8 rounded-[7px] bg-sidebar-hover opacity-0 will-change-transform",
                        reduce
                          ? "transition-none"
                          : "transition-[transform,opacity] duration-[var(--duration-base)] ease-[var(--ease-sidebar)]"
                      )}
                    />
                    {listRows.map((row) =>
                      row.kind === "header" ? (
                        <div
                          key={row.key}
                          className="flex items-end gap-2 px-2 pb-2 text-ui-sm font-normal text-chat-text-soft"
                          style={{
                            height: SIDEBAR_GROUP_HEADER_HEIGHT_PX,
                          }}
                        >
                          <span>{row.label}</span>
                          <span className="tabular-nums text-chat-text-muted">{row.count}</span>
                        </div>
                      ) : (
                        <div key={row.key}>
                          {buildSessionRow(row.session, false)}
                        </div>
                      )
                    )}
                  </div>
                )
              ) : null}
              {recentSessionsLoadingMore ? (
                <div
                  role="status"
                  aria-label="正在加载更多会话"
                  className="flex flex-col px-2" style={{ gap: SIDEBAR_ROW_GAP_PX }}
                >
                  {[0, 1].map((index) => (
                    <div
                      key={index}
                      aria-hidden="true"
                      className="flex h-8 items-center rounded-sm px-2"
                    >
                      <div className="h-3.5 w-3/5 animate-pulse rounded bg-fill-2" />
                    </div>
                  ))}
                </div>
              ) : null}
            </div>
          </div>

          <div className="shrink-0 px-2 py-2">
            {canOpenTaskFiles ? (
              <SimpleTooltip
                label={
                  activeView !== "chat"
                    ? "切回对话视图后可查看当前会话的文件"
                    : "查看当前会话的文件"
                }
                side="right"
              >
              <span className="block">
              <button
                type="button"
                onClick={() => onOpenTaskFiles?.()}
                disabled={activeView !== "chat"}
                {...chromeHoverProps("task-files")}
                className={cn(
                  "flex h-8 w-full items-center gap-2.5 rounded-sm px-2 text-ui-base font-medium transition-[width,background-color,color,transform] duration-[var(--duration-layer-exit)] active:scale-[0.98] motion-reduce:transition-none motion-reduce:active:scale-100",
                  activeView === "chat"
                    ? sidebarRowStateClassName({
                        isActive: false,
                        isHovered: hoveredChromeKey === "task-files",
                      })
                    : "cursor-not-allowed text-chat-text-muted opacity-50"
                )}
              >
                <FolderOpen className="h-[18px] w-[18px] shrink-0 text-chat-text-muted" />
                <span>查看当前会话的文件</span>
              </button>
              </span>
              </SimpleTooltip>
            ) : null}
            <AccountSummary user={user} onLogout={onLogout} />
          </div>
        </>
      )}
    </div>
  );

  // 搜索/命令面板与快捷键说明只挂一份，在双层之外：交叉淡入不复制
  // 模态，图标栏与完整栏的入口都打开同一份。
  const overlays = (
    <>
      <CommandPalette
        preload
        open={paletteOpen}
        onOpenChange={handlePaletteOpenChange}
        commands={paletteCommands}
        recentSessions={recentSessions}
        searchResults={searchResults}
        searchLoading={searchLoading}
        searchError={searchError}
        onSearchSessions={onSearchSessions}
        onSelectSession={handleSelectSession}
      />
      <CommandPalette
        mode="sessions"
        open={searchPaletteOpen}
        onOpenChange={handleSearchPaletteOpenChange}
        commands={paletteCommands}
        recentSessions={recentSessions}
        searchResults={searchResults}
        searchLoading={searchLoading}
        searchError={searchError}
        onSearchSessions={onSearchSessions}
        onRetrySearch={onRetrySearch}
        onSelectSession={handleSelectSession}
      />
      <KeyboardShortcutsDialog
        open={shortcutsOpen}
        onOpenChange={setShortcutsOpen}
      />
    </>
  );

  if (!onToggleCollapsed) {
    // 移动抽屉没有图标栏：单层完整栏，与改造前一致。
    // 全侧栏共用一个 TooltipProvider：每行 SimpleTooltip 不再
    // 各自挂 Provider（见 ui/tooltip 的作用域探测）。
    return (
      <TooltipProvider>
        {fullContent}
        {overlays}
      </TooltipProvider>
    );
  }

  // 双层交叉淡入：完整栏固定宽靠左裁剪、图标栏固定 64px，两层
  // opacity 互换；关（收缩）走 panelClose 一档、开走 slow 一档，
  // 曲线统一 ease-drawer。动效批次 D 后 Home 外层宽度瞬时到位
  // （主区不逐帧重排），过渡感只由这层交叉淡入承担；reduced
  // 下淡入也停，瞬时切换。非激活层 inert + aria-hidden +
  // pointer-events-none，不抢焦点与点击。
  const layerClassName = (active: boolean, inactiveOffset: string) =>
    cn(
      // 折叠手感对齐参考 SidebarNav：280ms
      // cubic-bezier(0.16,1,0.3,1)，文案层淡出并偏移 8px，
      // 图标层反向滑入，图标对齐不跳。
      "absolute inset-y-0 left-0 transition-[opacity,transform] duration-[var(--duration-sidebar)] ease-[var(--ease-sidebar)] motion-reduce:transition-none",
      active
        ? "translate-x-0 opacity-100"
        : cn("pointer-events-none opacity-0", inactiveOffset)
    );
  return (
    <TooltipProvider>
    <div className="relative h-full w-full min-w-0 overflow-hidden border-r-[0.5px] border-chat-border bg-chat-nav">
      <div
        className={layerClassName(!effectiveCollapsed, "-translate-x-2")}
        inert={effectiveCollapsed ? true : undefined}
        aria-hidden={effectiveCollapsed || undefined}
        data-sidebar-layer="full"
      >
        {fullContent}
      </div>
      <div
        className={layerClassName(effectiveCollapsed, "translate-x-2")}
        inert={!effectiveCollapsed ? true : undefined}
        aria-hidden={!effectiveCollapsed || undefined}
        data-sidebar-layer="rail"
      >
        {railContent}
      </div>
      {overlays}
    </div>
    </TooltipProvider>
  );
});

ConversationSidebar.displayName = "ConversationSidebar";

export default ConversationSidebar;
