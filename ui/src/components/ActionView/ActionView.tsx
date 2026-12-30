import React, {
  Fragment,
  forwardRef,
  memo,
  useEffect,
  useImperativeHandle,
  useId,
  useMemo,
  useRef,
  useState,
} from "react";
import { cn } from "@/lib/utils";
import { SimpleTooltip } from "@/components/ui/tooltip";
import {
  ContextMenu,
  ContextMenuContent,
  ContextMenuItem,
  ContextMenuSeparator,
  ContextMenuTrigger,
} from "@/components/ui/context-menu";
import { AnimatePresence, motion } from "motion/react";
import {
  DURATION,
  EASE_OUT,
  SPRING_SOFT,
  useMotionConfig,
} from "@/lib/motion";
import { useActiveTabScrollIntoView } from "@/hooks/useActiveTabScroll";
import {
  ArrowLeft,
  ChevronRightIcon,
  Download,
  ExternalLink,
  Link2,
  Maximize2,
  Minimize2,
  RefreshCw,
  X,
} from "lucide-react";
import { useMemoizedFn } from "ahooks";
import FileList from "./FileList";
import { PlanView, PlanViewAction } from "../PlanView";
import { copyToClipboard, downloadFile } from "@/utils";
import { toFilePreviewUrl } from "@/utils/fileUrl";
import { toast } from "sonner";
import { toastErrorOnce } from "@/lib/toastActions";
import { iconType } from "@/utils/constants";
import type { AgentToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";
import {
  SESSION_TREE_TAB_KEY,
  WORKSPACE_HOME_TAB_KEY,
  agentTabKey,
  collectWorkspaceFiles,
  createWorkspaceHomeTab,
  desktopTabKey,
  findWorkspaceFileByPath,
  isAgentTab,
  isDesktopTab,
  isSessionTab,
  isSessionTreeTab,
  isSourceTab,
  isTaskTab,
  isWorkspaceHomeTab,
  mergeRestoredWorkspaceTabs,
  removeWorkspaceTab,
  resolveWorkspaceFileByPathWithStat,
  resolveWorkspacePaneMode,
  sessionTabKey,
  taskTabKey,
  upsertWorkspaceTab,
  workspaceFileKey,
  workspaceRelativePath,
  workspaceTabKey,
  workspaceTabOpenedAt,
  type WorkspaceAgentTab,
  type WorkspaceDesktopTab,
  type WorkspaceSessionTab,
  type WorkspaceTaskTab,
  type AgentPreviewIdentity,
  type WorkspaceFileItem,
  type WorkspaceSourceTab,
  type WorkspaceTab,
} from "./workspaceFiles";
import {
  pathBreadcrumb,
  sourceTabKey,
  type CodeViewerSource,
} from "@/lib/codeViewerSource";
import { ToolPreviewPanel } from "../Dialogue/ToolPreviewPanel";
import { FilePreviewHeaderSlotContext } from "../ActionPanel/filePreviewHeaderSlot";
import { SubAgentDirectoryPanel } from "../Dialogue/SubAgentDirectoryPanel";
import DesktopPreviewPanel from "./DesktopPreviewPanel";
import WorkspaceHomePanel from "./WorkspaceHomePanel";
import { WorkspaceTabOverview } from "./WorkspaceTabOverview";
import { WorkspaceTabIcon } from "./WorkspaceTabIcon";
import { TabTitleTooltip } from "./TabTitleTooltip";
import {
  disambiguateWorkspaceTabDisplays,
  resolveWorkspaceTabDisplay,
  splitWorkspaceTabTitle,
} from "./workspaceTabDisplay";
import { resolveWorkspaceTabKeyboardIndex } from "./workspaceTabKeyboard";
import {
  pruneTabHistory,
  pushTabHistory,
  takeTabBack,
} from "./workspaceTabHistory";
import { clearWorkspaceTabScroll } from "./workspaceTabScrollCache";
import type { ConversationSessionItem } from "@/services/agentConversation";
import {
  resolveFilePreviewKind,
  shouldShowPreviewHeaderDivider,
} from "@/lib/filePreview/kinds";
import {
  FILE_KIND_TONE,
  fileKindBadge,
  resolveFileKind,
} from "@/utils/fileKind";
import { isTextCopyableFileLike } from "@/utils/taskArtifacts";
import {
  statWorkspaceFileWithLegacyPrefix,
  toChatWorkspaceFile,
} from "@/services/agentWorkspace";
import { isTicketlessContentUrl } from "@/utils/homePreviewUrl";
import {
  readWorkspaceTabState,
  rememberWorkspaceTabState,
  type WorkspaceTabViewMode,
} from "./workspaceTabStateCache";
import {
  readWorkspacePanelState,
  updateWorkspacePanelState,
} from "./workspacePanelStateStorage";
import {
  bumpReloadGeneration,
  claimPreviewFailureRetry,
  claimPreviewRequest,
  clearPreviewFailureRetries,
  isHealthyCatalogHit,
  isLatestPreviewRequest,
  mergeFileTabWithCatalog,
  previewContentKey,
  previewEntranceKey,
  reloadGenerationFor,
} from "./fileTabFreshness";
import {
  filterWorkspaceTabsByCategory,
  presentWorkspaceTabCategories,
  workspaceTabCategory,
  type WorkspaceTabCategory,
} from "./workspaceTabsModel";
import { useWorkspaceFilePreviewProbe } from "./useWorkspaceFilePreviewProbe";

// ZCode PreviewPane.tsx:1596-1605 —— 头部操作一律 ghost 图标按钮：rounded-lg、
// 三级前景、hover 才升到主前景；不用实心底色，保持头部安静。
const iconBtnClass =
  "cute-action-icon flex h-7 w-7 items-center justify-center rounded-lg text-foreground-subtle transition-colors hover:bg-surface-hover hover:text-foreground";

function appendPreviewRevision(url: string, generation: number): string {
  if (!url || generation <= 0) {
    return url;
  }
  try {
    const base =
      typeof window !== "undefined" && window.location?.origin
        ? window.location.origin
        : "http://localhost";
    const parsed = new URL(url, base);
    parsed.searchParams.set("rev", String(generation));
    return /^https?:/i.test(url)
      ? parsed.toString()
      : `${parsed.pathname}${parsed.search}${parsed.hash}`;
  } catch {
    return `${url}${url.includes("?") ? "&" : "?"}rev=${generation}`;
  }
}

/**
 * 新 tab 的打开时刻。
 *
 * 命中已有 tab 时**沿用原值** —— 时间语义是「什么时候开的」，
 * 反复点同一个文件不应该把「标签页列表」里的时间一直刷成「刚刚」。
 */
function openedAtFor(prev: WorkspaceTab[], key: string): number {
  const existing = prev.find((item) => workspaceTabKey(item) === key);
  return (existing && workspaceTabOpenedAt(existing)) || Date.now();
}

/** tab 条边缘渐隐遮罩：左右两侧都可滚时同时挂两边的 mask。 */
function tabsMaskClass(mask: { left: boolean; right: boolean }): string {
  if (mask.left && mask.right) {
    return "mask-both";
  }
  if (mask.left) {
    return "mask-left";
  }
  if (mask.right) {
    return "mask-right";
  }
  return "";
}

/**
 * 打开一个子智能体 tab 的入参。
 *
 * `toolCallId` 是身份键（`agentTabKey`）；`tool/chat` 只是**打开瞬间的兜底快照**，
 * 真正的渲染数据由宿主在渲染时按 `toolCallId` 重新解析（流式父卡每秒在变）。
 */
export type OpenAgentTabPayload = {
  toolCallId: string;
  title: string;
  subagentType?: string;
  runInBackground?: boolean;
  previewIdentity?: AgentPreviewIdentity;
  previewRef: ToolPreviewRef;
  fallbackModel: AgentToolCardModel;
};

export type OpenSessionTabPayload = {
  sessionId: string;
  title: string;
};

export type ActionViewRef = PlanViewAction & {
  setFilePreview: (file?: CHAT.TFile) => void;
  /** 打开（或激活）工作区首页 tab */
  openWorkspaceHome: () => void;
  /**
   * 打开一个 `CodeViewerSource` tab（Stage 4）。
   * 会话产物文件仍走 `setFilePreview`；patch / 内联文本 / 无 URL 的 file 走这里。
   */
  openSourceTab: (tab: {
    source: CodeViewerSource;
    fileUrl?: string;
    unavailableReason?: string;
    output?: string[];
    status?: "running" | "approval" | "ok" | "error" | "suspended";
    startLine?: number;
    fallbackContent?: string;
  }) => void;
  /** 打开（或激活）一个子智能体详情 tab —— 与文件预览同一套挂载机制 */
  openAgentTab: (payload: OpenAgentTabPayload) => void;
  /** 打开（或激活）子智能体目录 tab（单例） */
  openAgentDirectoryTab: () => void;
  /** 打开（或激活）会话轨迹 tab */
  openSessionTab: (payload: OpenSessionTabPayload) => void;
  /** 打开（或激活）一个任务预览 tab（原「动态」跟随） */
  openTaskTab: (payload: OpenTaskTabPayload) => void;
  /** 打开（或激活）桌面控制实时预览 tab */
  openDesktopTab: (payload: OpenDesktopTabPayload) => void;
  /** 按身份键关闭一个 tab（子智能体详情面板自己的关闭按钮走这条） */
  closeWorkspaceTab: (key: string) => void;
};

/**
 * 打开一个任务预览 tab 的入参。
 *
 * `taskKey` 是身份键（任务的稳定身份），`task` 只是**打开瞬间的兜底快照** ——
 * 流式过程中任务字段不断补全，真正的渲染数据由宿主在渲染时按 `taskKey` 回找。
 */
export type OpenTaskTabPayload = {
  taskKey: string;
  title: string;
  /** canonical 展示模型；流式补全由宿主按 `taskKey` 回找。 */
  item: import("@/conversation/render/workspaceItem").WorkspaceItem;
  /** 该任务预览的主产物身份；用于与文件 tab 去重。 */
  primaryFileKey?: string;
  /** DeepSearch 章节定位；同一任务的不同章节各自一个 tab。 */
  chapterId?: string;
  /** 自动跟随的后续数据面板只新增 tab，不抢焦点。默认 true。 */
  activate?: boolean;
};

export type OpenDesktopTabPayload = {
  taskKey: string;
  title: string;
  streamUrl: string;
};

const useActionView = () => {
  const ref = useRef<ActionViewRef>(null);
  return ref;
};

type ActionViewProps = {
  title?: React.ReactNode;
  className?: string;
  /** 会话级文件清单：侧栏文件 catalog 的唯一来源。 */
  files?: CHAT.TFile[];
  /**
   * 父级当前 pending 意图的序号（无 pending 时 0）。tab 数上报回带
   * pending / 已消费序号，宿主据此只采信消费后的上报，不被消费前
   * 的旧 count 误导收起刚打开的面板。
   */
  pendingIntentSeq?: number;
  /** 父级待打开文件（ActionView 未挂载时 changeFile 会先写入这里） */
  pendingPreviewFile?: CHAT.TFile;
  onPendingPreviewFileConsumed?: () => void;
  /** 父级待打开的 source tab（工具卡 chip 推来，ActionView 未挂载时先暂存） */
  pendingSourceTab?: {
    source: CodeViewerSource;
    fileUrl?: string;
    unavailableReason?: string;
    output?: string[];
    status?: "running" | "approval" | "ok" | "error" | "suspended";
    startLine?: number;
    fallbackContent?: string;
  } | null;
  onPendingSourceTabConsumed?: () => void;
  /** 父级待打开的子智能体 tab（时间线 / 智能体面板点来的） */
  pendingAgentTab?: OpenAgentTabPayload | null;
  onPendingAgentTabConsumed?: () => void;
  /** 父级待打开的子智能体目录 tab（右上角面板页脚点来的） */
  pendingAgentDirectoryTab?: boolean;
  onPendingAgentDirectoryTabConsumed?: () => void;
  /** 父级待打开的会话轨迹 tab（会话树节点点来的） */
  pendingSessionTab?: OpenSessionTabPayload | null;
  onPendingSessionTabConsumed?: () => void;
  /** 父级待打开的工作区首页 tab（头部展开按钮推来） */
  pendingWorkspaceHome?: boolean;
  onPendingWorkspaceHomeConsumed?: () => void;
  /** 父级待打开的任务预览 tab（点工具卡推来，代替旧的「动态」跟随） */
  pendingTaskTab?: OpenTaskTabPayload | null;
  onPendingTaskTabConsumed?: () => void;
  /** 父级待打开的桌面控制预览 tab */
  pendingDesktopTab?: OpenDesktopTabPayload | null;
  onPendingDesktopTabConsumed?: () => void;
  /** 会话级 key：工作区收起后重新展开时恢复已打开的 tab。 */
  workspaceStateKey?: string;
  /** 右侧面板持久化的账号 scope（与左侧文件面板同口径，Home 下发）。 */
  workspacePanelScope?: string;
  /** 当前工作区所属会话：工作区首页按这个会话按目录懒加载。 */
  workspaceSessionId?: string;
  /** 保活工作区是否处于当前前台会话且实际展开；隐藏实例不主动加载文件目录。 */
  active?: boolean;
  /** 当前工作区所属会话：目录 tab 以它为焦点展示完整会话树 */
  agentTreeSessionId?: string;
  /** 目录节点点击：打开对应会话的时间线预览 */
  onOpenAgentSession?: (session: ConversationSessionItem) => void;
  /**
   * 子智能体详情 tab 的内容。
   *
   * 用 render prop 而不是把 tool/chat 塞进 tab：详情面板要跟着流式父卡实时刷新，
   * 而宿主（ChatView）才持有最新的 canonical 行与回调集合。ActionView 只负责
   * 「哪个 tab 在前台」，内容由宿主给。
   */
  renderAgentTab?: (tab: WorkspaceAgentTab) => React.ReactNode;
  /** 会话轨迹 tab 的内容（按 sessionId 加载时间线，可继续发消息） */
  renderSessionTab?: (tab: WorkspaceSessionTab) => React.ReactNode;
  /** 任务预览 tab 的内容（原「动态」），同样由宿主按 taskKey 回找最新任务 */
  renderTaskTab?: (tab: WorkspaceTaskTab) => React.ReactNode;
  /**
   * tab 数量变化（含初始挂载与 pending 意图被消费后）。宿主据此在 intent
   * 消费后确认真实 tab 数：为 0 或只剩首页时清粘性打开标志并收起。
   */
  onTabsChange?: (
    count: number,
    onlyHomeTab: boolean,
    report: { pendingIntentSeq: number; consumedIntentSeq: number }
  ) => void;
  /**
   * 自动跟随打开的工作区不自动补工作区首页：关掉最后一个内容 tab 就归零，
   * 由宿主收起面板，而不是留一张首页占着右侧。
   */
  suppressAutoHomeTab?: boolean;
  workspaceCaption?: string;
  plan?: CHAT.Plan;
  isFocusMode?: boolean;
  onToggleFocusMode?: () => void;
  onClose?: () => void;
  ref?: React.Ref<ActionViewRef>;
};

const ActionViewInner = forwardRef<ActionViewRef, ActionViewProps>((props, ref) => {
  const {
    className,
    onClose,
    files: catalogFiles,
    plan,
    isFocusMode,
    onToggleFocusMode,
    pendingIntentSeq = 0,
    pendingPreviewFile,
    onPendingPreviewFileConsumed,
    pendingSourceTab,
    onPendingSourceTabConsumed,
    pendingAgentTab,
    onPendingAgentTabConsumed,
    pendingAgentDirectoryTab,
    onPendingAgentDirectoryTabConsumed,
    pendingSessionTab,
    onPendingSessionTabConsumed,
    pendingWorkspaceHome,
    onPendingWorkspaceHomeConsumed,
    pendingTaskTab,
    onPendingTaskTabConsumed,
    pendingDesktopTab,
    onPendingDesktopTabConsumed,
    workspaceStateKey,
    workspacePanelScope = "",
    workspaceSessionId,
    active = true,
    agentTreeSessionId,
    onOpenAgentSession,
    renderAgentTab,
    renderSessionTab,
    renderTaskTab,
    onTabsChange,
    suppressAutoHomeTab = false,
  } = props;

  const planRef = useRef<PlanViewAction>(null);
  const tabsRef = useRef<HTMLDivElement>(null);
  const { reduce } = useMotionConfig();
  // 指示器 layoutId 按实例隔离：多个工作区面板并存时不串飞。
  const tabIndicatorLayoutId = `workspace-tab-indicator-${useId().replace(
    /[^a-zA-Z0-9_-]/g,
    ""
  )}`;
  const [openTabs, setOpenTabs] = useState<WorkspaceTab[]>(
    () => readWorkspaceTabState(workspaceStateKey).tabs
  );
  const [selectedKey, setSelectedKey] = useState<string>(
    () => readWorkspaceTabState(workspaceStateKey).selectedKey
  );
  // 标签存档恢复是否已落定：落定前不持久化当前标签集、不自动补
  // 首页标签，否则刷新首帧的空标签/自动首页会覆盖存档，刷新后
  // 只剩一个文件。内存缓存已有标签（保活切回）视为已落定。
  const [tabsRestoreSettled, setTabsRestoreSettled] = useState(
    () => readWorkspaceTabState(workspaceStateKey).tabs.length > 0
  );
  const openTabsRef = useRef(openTabs);
  useEffect(() => {
    openTabsRef.current = openTabs;
  }, [openTabs]);
  const selectedKeyRef = useRef(selectedKey);
  useEffect(() => {
    selectedKeyRef.current = selectedKey;
  }, [selectedKey]);
  // 面包屑下钻目标（P2）：点父级目录 → 打开文件总览并展开到该目录。
  const [homeFocusPath, setHomeFocusPath] = useState<{
    path: string;
    nonce: number;
  } | null>(null);
  // 重载代次按文件隔离：A 的慢刷新完成不能重挂正在看的 B。
  const [reloadGenerations, setReloadGenerations] = useState<
    Map<string, number>
  >(new Map());
  const bumpReloadFor = useMemoizedFn((fileKey: string) => {
    if (fileKey) {
      setReloadGenerations((prev) => bumpReloadGeneration(prev, fileKey));
    }
  });
  // 同文件刷新 / 重验请求门：后发淘汰先发，慢旧结果丢弃。
  const previewRequestsRef = useRef(new Map<string, number>());
  /** 已自动重验过的文件键：预览失败只自动 stat 重试一次，显式重开清掉。 */
  const previewFailureRetriesRef = useRef<Set<string>>(new Set());
  /**
   * 手动 stat 得到的版本覆盖。
   *
   * workspace 事件和手动刷新可能先后到达；stat 结果比当前渲染用的 catalog 新，
   * 必须暂时覆盖 catalog，等下一次 catalog 变更后再释放。
   */
  const [fileOverrides, setFileOverrides] = useState<
    Map<string, WorkspaceFileItem>
  >(new Map());
  const [viewMode, setViewMode] = useState<WorkspaceTabViewMode>(
    () => readWorkspaceTabState(workspaceStateKey).viewMode
  );
  // 右侧面板刷新恢复：ActionView 按会话 key 挂载，首帧同步读该会话
  // 存档的展开集与当前预览；展开变化与预览切换写回存档。开关由
  // ChatView 持有并持久化（同一存档的 open 字段）。
  const panelSessionId = workspaceSessionId || workspaceStateKey || "";
  const [initialPanelState, setInitialPanelState] = useState(() =>
    readWorkspacePanelState(workspacePanelScope, panelSessionId)
  );
  // 首帧账号 scope 可能还是 anonymous（auth 未恢复），存档读空；scope
  // 或会话变化后重读存档，否则展开集与当前预览永远恢复不了。
  const panelStateKeyRef = useRef(`${workspacePanelScope}:${panelSessionId}`);
  useEffect(() => {
    const key = `${workspacePanelScope}:${panelSessionId}`;
    if (panelStateKeyRef.current === key) {
      return;
    }
    panelStateKeyRef.current = key;
    const stored = readWorkspacePanelState(workspacePanelScope, panelSessionId);
    setInitialPanelState(stored);
    setPanelExpandedPaths(stored.expandedPaths);
    // scope 变化后按新 scope 存档重新恢复合并，哪怕匿名期已先开标签。
    setTabsRestoreSettled(false);
  }, [workspacePanelScope, panelSessionId]);
  const [panelExpandedPaths, setPanelExpandedPaths] = useState<string[]>(
    initialPanelState.expandedPaths
  );
  const handlePanelExpandedPathsChange = useMemoizedFn((paths: string[]) => {
    setPanelExpandedPaths(paths);
    updateWorkspacePanelState(workspacePanelScope, panelSessionId, {
      expandedPaths: paths,
    });
  });
  const persistSelectedFilePath = useMemoizedFn((path: string) => {
    updateWorkspacePanelState(workspacePanelScope, panelSessionId, {
      selectedFilePath: path,
    });
  });
  // 全部文件标签 + 首页标签 + 选中标签随开/关/切换写回存档，
  // 刷新后原样恢复（此前只存当前预览文件，其余标签必丢）。
  // 非文件标签（任务/智能体等）不进存档，选中它们时不改
  // selectedTabKey，刷新落回上次文件/首页标签。
  useEffect(() => {
    if (!tabsRestoreSettled || !panelSessionId) {
      return;
    }
    const fileTabs = openTabs.filter(
      (tab): tab is WorkspaceFileItem =>
        !isWorkspaceHomeTab(tab) &&
        !isSourceTab(tab) &&
        !isAgentTab(tab) &&
        !isSessionTreeTab(tab) &&
        !isSessionTab(tab) &&
        !isTaskTab(tab) &&
        !isDesktopTab(tab)
    );
    const openFilePaths = [
      ...new Set(
        fileTabs.map((tab) => workspaceRelativePath(tab)).filter(Boolean)
      ),
    ];
    const selectedTab = openTabs.find(
      (tab) => workspaceTabKey(tab) === selectedKey
    );
    const patch: Parameters<typeof updateWorkspacePanelState>[2] = {
      openFilePaths,
      homeTabOpen: openTabs.some((tab) => isWorkspaceHomeTab(tab)),
    };
    const selectedFileTab = selectedTab
      ? fileTabs.find((tab) => tab === selectedTab)
      : undefined;
    if (selectedTab && isWorkspaceHomeTab(selectedTab)) {
      patch.selectedTabKey = "workspace-home";
    } else if (selectedFileTab) {
      const path = workspaceRelativePath(selectedFileTab);
      patch.selectedTabKey = path;
      patch.selectedFilePath = path;
    }
    updateWorkspacePanelState(workspacePanelScope, panelSessionId, patch);
  }, [
    openTabs,
    panelSessionId,
    selectedKey,
    tabsRestoreSettled,
    workspacePanelScope,
  ]);
  /**
   * tab 条左右是否还有可滚动内容 —— 决定边缘渐隐遮罩挂哪一侧。
   * 对齐 ZCode `AnimatedSidePanePanel.tsx:968-984` 的 `tabsScrollMaskEdges`。
   */
  const [tabsMask, setTabsMask] = useState({
    left: false,
    right: false,
  });
  /** 当前 tab 的前台切换历史；返回按钮只消费这一份。 */
  const [backStack, setBackStack] = useState<string[]>([]);
  /**
   * 分类筛选（全部 / 集群 / 文件 / 浏览器）：真筛选 tab 条，
   * 不是旧版「点段跳到该类最近 tab」。null = 全部。
   * 筛选只决定 tab 条露哪些，内容区仍由选中 tab 决定；
   * 选中 tab 被筛掉时自动落到该类最近打开的 tab（见下方 effect）。
   */
  const [tabCategoryFilter, setTabCategoryFilter] =
    useState<WorkspaceTabCategory | null>(null);

  /**
   * 文件预览头部的插槽节点（给 renderer 用 portal 挂「预览专属」按钮）。
   *
   * 典型是 HTML 预览的「选择网页元素」：picker 要挂 iframe 内部，逻辑只能在
   * `HTMLRenderer` 里；但按钮要和「预览 / 源码 / 复制链接 / 刷新 / 下载」同列，
   * 所以由这里出一个空节点 + Context（见 `filePreviewHeaderSlot.tsx`）。
   * 用 state 而不是 ref：节点挂上/卸载要让消费方重渲染一次。
   */
  const [headerSlotNode, setHeaderSlotNode] = useState<HTMLElement | null>(null);
  const fileHeaderSlot = useMemo(() => ({ node: headerSlotNode }), [headerSlotNode]);

  // 全量产物仅作数据源；tab 只展示用户点开过的文件。动态流持续增加文件时
  // 不强行改变用户当前预览，用户选择才是 openTabs 的生命周期入口。
  const catalog = useMemo(
    () => collectWorkspaceFiles(catalogFiles),
    [catalogFiles]
  );
  const catalogMap = useMemo(() => {
    const map = new Map<string, WorkspaceFileItem>();
    catalog.forEach((file) => {
      const key = workspaceFileKey(file);
      if (key) map.set(key, file);
    });
    fileOverrides.forEach((file, key) => {
      const existing = map.get(key);
      map.set(key, existing ? { ...existing, ...file } : file);
    });
    return map;
  }, [catalog, fileOverrides]);

  useEffect(() => {
    // catalog 已经重新取到新事实，旧的 stat 覆盖不再优先。
    setFileOverrides(new Map());
  }, [catalog]);

  const files = useMemo(() => {
    // workspace catalog 是文件当前事实：命中时用 catalog 的 URL/版本覆盖 tab；
    // tab 只保留身份和 catalog 缺失时的兜底，工具卡旧快照不能复活。
    // source / agent / task / desktop / directory tab 不参与 catalog 合并（它们没有产物身份），原样透传。
    return openTabs.map((tab) => {
      if (
        isSourceTab(tab) ||
        isAgentTab(tab) ||
        isSessionTreeTab(tab) ||
        isSessionTab(tab) ||
        isTaskTab(tab) ||
        isDesktopTab(tab) ||
        isWorkspaceHomeTab(tab)
      ) {
        return tab;
      }
      const key = workspaceFileKey(tab);
      const catalogHit = catalogMap.get(key);
      if (!catalogHit) return tab;
      // workspace catalog 是文件当前事实；tab 只保留身份和 catalog 缺失时的兜底。
      return mergeFileTabWithCatalog(tab, catalogHit);
    });
  }, [openTabs, catalogMap]);

  /** 筛选后 tab 条实际露出的 tab；键盘导航与渲染都以它为准。 */
  const visibleFiles = useMemo(
    () =>
      filterWorkspaceTabsByCategory(
        files as (WorkspaceTab & { kind?: string })[],
        tabCategoryFilter
      ) as WorkspaceTab[],
    [files, tabCategoryFilter]
  );

  const openTabKeys = useMemo(
    () => new Set(openTabs.map((tab) => workspaceTabKey(tab))),
    [openTabs]
  );
  // 同名文件标签带目录后缀区分（report.md · docs / · out），
  // 按全部打开标签消歧，分类筛选后也不改名。
  const tabDisplays = useMemo(() => {
    const displays = disambiguateWorkspaceTabDisplays(
      files.map((tab) => resolveWorkspaceTabDisplay(tab))
    );
    const map = new Map<string, (typeof displays)[number]>();
    files.forEach((tab, index) => {
      map.set(workspaceTabKey(tab), displays[index]);
    });
    return map;
  }, [files]);
  const currentTabKey = useMemo(() => {
    if (selectedKey && openTabKeys.has(selectedKey)) {
      return selectedKey;
    }
    return openTabs.length
      ? workspaceTabKey(openTabs[openTabs.length - 1])
      : "";
  }, [selectedKey, openTabKeys, openTabs]);
  const backTarget = useMemo(
    () => takeTabBack(backStack, openTabKeys, currentTabKey).target,
    [backStack, openTabKeys, currentTabKey]
  );

  /**
   * 用户切换前台 tab 的唯一入口。
   *
   * 打开新 tab、点击 tab、从标签页列表激活都走这里，所以都会留下返回历史；
   * 关闭 tab 后的相邻兜底和返回本身直接调用 setSelectedKey，不会污染历史。
   */
  const selectTab = useMemoizedFn((key: string) => {
    setBackStack((prev) => pushTabHistory(prev, currentTabKey, key));
    setSelectedKey(key);
    // 当前预览文件持久化：文件 tab 存 homePath，回到文件树（首页 tab）
    // 清掉，刷新后恢复到用户离开时的那一面。其他 tab 不动存档。
    const target = openTabs.find((tab) => workspaceTabKey(tab) === key);
    if (target && isWorkspaceHomeTab(target)) {
      persistSelectedFilePath("");
    } else if (
      target &&
      !isSourceTab(target) &&
      !isAgentTab(target) &&
      !isSessionTreeTab(target) &&
      !isSessionTab(target) &&
      !isTaskTab(target) &&
      !isDesktopTab(target)
    ) {
      persistSelectedFilePath(workspaceRelativePath(target));
    }
    // 从筛选外打开/激活一个 tab（点工具卡、标签页列表）时，
    // 若它不在当前筛选类里，筛选自动回到「全部」——
    // 不能出现内容已切换、tab 条里却找不到当前 tab 的状态。
    if (tabCategoryFilter) {
      const target = openTabs.find((tab) => workspaceTabKey(tab) === key);
      if (
        target &&
        workspaceTabCategory((target as { kind?: string }).kind) !==
          tabCategoryFilter
      ) {
        setTabCategoryFilter(null);
      }
    }
  });

  /**
   * 打开一个 `CodeViewerSource` tab（Stage 4）。
   *
   * 与 `openFileInTab` 平行：source tab 没有产物 URL，`workspaceFileKey` 会返回空串
   * 导致早退，因此必须走独立分支。幂等键用 `sourceTabKey`（patch 带内容哈希）。
   */
  const openSourceInTab = useMemoizedFn((tab: Omit<WorkspaceSourceTab, "kind" | "key">) => {
    const key = sourceTabKey(tab.source);
    setOpenTabs((prev) => {
      const existing = prev.findIndex((item) => workspaceTabKey(item) === key);
      const next: WorkspaceSourceTab = {
        ...tab,
        kind: "source",
        key,
        openedAt: openedAtFor(prev, key),
      };
      if (existing >= 0) {
        const copy = [...prev];
        copy[existing] = next;
        return copy;
      }
      return [...prev, next];
    });
    selectTab(key);
    setViewMode("preview");
  });

  /**
   * 打开 / 激活一个子智能体详情 tab。
   *
   * 与 `openFileInTab` 平行：身份键是 `agentTabKey(toolCallId)`，同一子智能体
   * 重复点开只切前台、不新增 tab（ZCode `openSubagentSessionSidePane` 同款幂等）。
   * 命中已有 tab 时**刷新兜底快照**，避免历史裁剪后旧快照一直生效。
   */
  const openAgentInTab = useMemoizedFn((payload: OpenAgentTabPayload) => {
    if (!payload.toolCallId) {
      return;
    }
    const key = agentTabKey(payload.toolCallId);
    setOpenTabs((prev) => {
      const existing = prev.findIndex((item) => workspaceTabKey(item) === key);
      const next: WorkspaceAgentTab = {
        kind: "agent",
        key,
        toolCallId: payload.toolCallId,
        title: payload.title || "子智能体",
        subagentType: payload.subagentType,
        runInBackground: payload.runInBackground,
        previewIdentity: payload.previewIdentity,
        previewRef: payload.previewRef,
        fallbackModel: payload.fallbackModel,
        openedAt: openedAtFor(prev, key),
      };
      if (existing >= 0) {
        const copy = [...prev];
        copy[existing] = next;
        return copy;
      }
      return [...prev, next];
    });
    selectTab(key);
  });

  /** 打开 / 激活会话树 tab（单例） */
  const openAgentDirectoryInTab = useMemoizedFn(() => {
    setOpenTabs((prev) => {
      const existing = prev.findIndex(
        (item) => workspaceTabKey(item) === SESSION_TREE_TAB_KEY
      );
      if (existing >= 0) {
        return prev;
      }
      return [
        ...prev,
        {
          kind: "session-tree",
          key: SESSION_TREE_TAB_KEY,
          openedAt: Date.now(),
        },
      ];
    });
    selectTab(SESSION_TREE_TAB_KEY);
  });

  /** 打开 / 激活一个会话轨迹 tab（每个 sessionId 一个，可并存） */
  const openSessionInTab = useMemoizedFn((payload: OpenSessionTabPayload) => {
    if (!payload.sessionId) {
      return;
    }
    const key = sessionTabKey(payload.sessionId);
    setOpenTabs((prev) => {
      const next: WorkspaceSessionTab = {
        kind: "session",
        key,
        sessionId: payload.sessionId,
        title: payload.title || "会话预览",
        openedAt: openedAtFor(prev, key),
      };
      return upsertWorkspaceTab(prev, next);
    });
    selectTab(key);
  });

  /** 打开 / 激活工作区首页（单例，固定在最左侧）。 */
  const openWorkspaceHomeInTab = useMemoizedFn(() => {
    setOpenTabs((prev) => {
      const existing = prev.findIndex(isWorkspaceHomeTab);
      if (existing >= 0) {
        return prev;
      }
      return [createWorkspaceHomeTab(), ...prev];
    });
    selectTab(WORKSPACE_HOME_TAB_KEY);
  });

  /**
   * 打开 / 激活一个任务预览 tab（原「动态」跟随）。
   *
   * 身份键是 `taskTabKey(taskKey)`：同一个任务重复点开只切前台、不新增 tab。
   * tab **只存身份**，实时任务由宿主在渲染时回找 —— 流式过程中任务字段不断补全，
   * 存快照会让预览停在打开那一刻。
   *
   * 另外会顶替「已经以文件 tab 打开着的同一主产物」：两者渲染的是同一份内容
   * （见 `upsertWorkspaceTab`），留着就是两个一模一样的预览 tab。
   */
  const openTaskInTab = useMemoizedFn((payload: OpenTaskTabPayload) => {
    if (!payload.taskKey) {
      return;
    }
    const key = taskTabKey(
      payload.chapterId
        ? `${payload.taskKey}:chapter:${payload.chapterId}`
        : payload.taskKey
    );
    setOpenTabs((prev) => {
      const next: WorkspaceTaskTab = {
        kind: "task",
        key,
        taskKey: payload.taskKey,
        title: payload.title || "任务",
        fallbackItem: payload.item,
        primaryFileKey: payload.primaryFileKey,
        chapterId: payload.chapterId,
        openedAt: openedAtFor(prev, key),
      };
      return upsertWorkspaceTab(prev, next);
    });
    if (payload.activate !== false) {
      selectTab(key);
    }
  });

  /** 打开 / 激活桌面控制预览 tab。同一个任务只保留一个桌面 tab。 */
  const openDesktopInTab = useMemoizedFn((payload: OpenDesktopTabPayload) => {
    if (!payload.taskKey) {
      return;
    }
    const key = desktopTabKey(payload.taskKey);
    setOpenTabs((prev) => {
      const existing = prev.findIndex((item) => workspaceTabKey(item) === key);
      const next: WorkspaceDesktopTab = {
        kind: "desktop",
        key,
        title: payload.title || "桌面预览",
        streamUrl: payload.streamUrl,
        openedAt: openedAtFor(prev, key),
      };
      if (existing >= 0) {
        const copy = [...prev];
        copy[existing] = next;
        return copy;
      }
      return [...prev, next];
    });
    selectTab(key);
  });

  const closeTab = useMemoizedFn((key: string) => {
    if (key === WORKSPACE_HOME_TAB_KEY && openTabs.length === 1) {
      onClose?.();
      return;
    }
    // 自动跟随打开：关掉最后一个内容 tab 直接归零，不补首页。
    if (
      suppressAutoHomeTab &&
      openTabs.length === 1 &&
      workspaceTabKey(openTabs[0]) === key
    ) {
      setOpenTabs([]);
      setSelectedKey("");
      clearWorkspaceTabScroll(workspaceStateKey, key);
      return;
    }
    const result = removeWorkspaceTab(
      openTabs,
      currentTabKey || selectedKey,
      key
    );
    if (!result) return;
    setOpenTabs(result.tabs);
    setSelectedKey(result.selectedKey);
    clearWorkspaceTabScroll(workspaceStateKey, key);
  });

  // tab / tabpanel 的 aria 关联 id：useId 保证多实例不撞，冒号去掉免得
  // querySelector 转义麻烦。
  const tabIdPrefix = useId().replace(/:/g, "");
  const workspaceTabId = (index: number) => `${tabIdPrefix}-tab-${index}`;
  const workspaceTabPanelId = `${tabIdPrefix}-tabpanel`;

  /**
   * tab 条键盘导航（roving tabindex）：整条 tab 只占一个 Tab 位，
   * 左右方向键/Home/End 切换并移动焦点，Delete 关闭当前 tab
   * （关闭按钮本身退出 Tab 顺序，避免每 tab 两个停靠点）。
   */
  const handleTabListKeyDown = (event: React.KeyboardEvent<HTMLDivElement>) => {
    const tabEl = (event.target as HTMLElement).closest<HTMLElement>(
      '[role="tab"][data-workspace-tab-index]'
    );
    if (!tabEl) return;
    const currentIndex = Number(tabEl.dataset.workspaceTabIndex);
    if (event.key === "Delete" || event.key === "Backspace") {
      event.preventDefault();
      const closingKey = workspaceTabKey(visibleFiles[currentIndex]);
      const neighbor =
        visibleFiles[currentIndex + 1] || visibleFiles[currentIndex - 1];
      closeTab(closingKey);
      if (neighbor) {
        const neighborKey = workspaceTabKey(neighbor);
        requestAnimationFrame(() => {
          tabsRef.current
            ?.querySelector<HTMLElement>(
              `[role="tab"][data-workspace-tab-key="${CSS.escape(neighborKey)}"]`
            )
            ?.focus();
        });
      }
      return;
    }
    const nextIndex = resolveWorkspaceTabKeyboardIndex(
      event.key,
      currentIndex,
      visibleFiles.length
    );
    if (nextIndex === null) return;
    event.preventDefault();
    selectTab(workspaceTabKey(visibleFiles[nextIndex]));
    tabsRef.current
      ?.querySelector<HTMLElement>(
        `[role="tab"][data-workspace-tab-index="${nextIndex}"]`
      )
      ?.focus();
  };

  /**
   * 关闭除 `keepKey` 外的所有 tab（右键菜单「关闭其他标签」）。
   *
   * 关完一定把选中项钉回 `keepKey` —— 被保留的那个 tab 如果在列表尾部，
   * `closeTab` 的「右邻优先」落点会把它自己顶掉，出现「关了其他的，结果当前这个也没选中」。
   */
  const closeOtherTabs = useMemoizedFn((keepKey: string) => {
    setOpenTabs((prev) =>
      prev.filter((item) => workspaceTabKey(item) === keepKey)
    );
    if (workspaceStateKey) {
      const keys = new Set(openTabs.map((tab) => workspaceTabKey(tab)));
      keys.delete(keepKey);
      keys.forEach((key) => clearWorkspaceTabScroll(workspaceStateKey, key));
    }
    setSelectedKey(keepKey);
    setBackStack([]);
  });

  /** 关闭全部标签后保留工作区首页；自动跟随打开的则直接收起整个工作区。 */
  const closeAllTabs = useMemoizedFn(() => {
    if (openTabs.length === 0) return;
    if (suppressAutoHomeTab) {
      setOpenTabs([]);
      setSelectedKey("");
      setBackStack([]);
      clearWorkspaceTabScroll(workspaceStateKey);
      onClose?.();
      return;
    }
    if (openTabs.length === 1 && isWorkspaceHomeTab(openTabs[0])) {
      onClose?.();
      return;
    }
    setOpenTabs([createWorkspaceHomeTab()]);
    setSelectedKey(WORKSPACE_HOME_TAB_KEY);
    setBackStack([]);
    clearWorkspaceTabScroll(workspaceStateKey);
  });

  const goBack = useMemoizedFn(() => {
    const result = takeTabBack(backStack, openTabKeys, currentTabKey);
    setBackStack(result.stack);
    if (result.target) {
      setSelectedKey(result.target);
    }
  });

  /**
   * 静默重验一个文件：stat 拿当前事实（新票 URL / 版本 / 可读态）
   * 覆盖 tab 与 catalog 覆盖层并重挂预览。打开时已是 missing 态、
   * 或预览取数失败时走这里自动重试，不等用户点「刷新」；stat
   * 失败不改现状、不弹提示，错误卡本身就是反馈，手动刷新仍可用。
   */
  const revalidateFileSilently = useMemoizedFn(
    async (file: WorkspaceFileItem) => {
      const relativePath =
        file.homePath || file.relativePath || file.originFileName;
      if (!relativePath || !workspaceStateKey) {
        return;
      }
      const requestKey = workspaceFileKey(file);
      const token = claimPreviewRequest(
        previewRequestsRef.current,
        requestKey
      );
      try {
        const entry = await statWorkspaceFileWithLegacyPrefix(
          workspaceStateKey,
          relativePath
        );
        if (
          !isLatestPreviewRequest(previewRequestsRef.current, requestKey, token)
        ) {
          return;
        }
        const latest: WorkspaceFileItem = {
          ...(toChatWorkspaceFile(entry) as WorkspaceFileItem),
          missing: false,
          missingReason: "",
        };
        const key = workspaceFileKey(latest);
        setFileOverrides((prev) => {
          const next = new Map(prev);
          next.set(key, latest);
          return next;
        });
        setOpenTabs((prev) =>
          prev.map((tab) =>
            workspaceTabKey(tab) === key && !isTaskTab(tab)
              ? mergeFileTabWithCatalog(tab as WorkspaceFileItem, latest)
              : tab
          )
        );
        bumpReloadFor(requestKey);
      } catch {
        // 静默：保持当前错误卡 / 缺失卡，手动刷新仍可重试。
      }
    }
  );

  const openFileInTab = useMemoizedFn((file: CHAT.TFile) => {
    // 打开文件是幂等操作：按稳定资源 key 更新已有 tab，否则追加新 tab；同时
    // 切到 file/preview 模式，让父级 pending 文件和用户点击走同一条路径。
    const key = workspaceFileKey(file);
    if (!key) return;

    const catalogHit =
      catalogMap.get(key) ||
      findWorkspaceFileByPath(
        catalog,
        file.relativePath || file.originFileName || file.name
      );
    const catalogFile = catalogHit as WorkspaceFileItem | undefined;
    // workspace catalog 是当前事实；工具卡 URL 只是该文件历史快照的兜底。
    const preferred =
      catalogHit && !catalogHit.missing ? catalogHit : file;
    // catalog 健康命中是当前事实：旧快照的 missing 失败态不许再盖回来。
    const catalogHealthy = isHealthyCatalogHit(
      catalogHit as WorkspaceFileItem | undefined
    );
    const resolved: WorkspaceFileItem = {
      name: preferred.name || file.name || "未命名文件",
      url: preferred.url || file.url || "",
      type: preferred.type || file.type || "",
      size: preferred.size ?? file.size ?? 0,
      version: preferred.version ?? file.version,
      modifiedAt: preferred.modifiedAt ?? file.modifiedAt,
      previewUrl:
        preferred.previewUrl ||
        preferred.url ||
        file.previewUrl ||
        file.url,
      downloadUrl:
        preferred.downloadUrl ||
        preferred.url ||
        file.downloadUrl ||
        file.url,
      missing: catalogHealthy
        ? false
        : (preferred.missing ?? file.missing),
      missingReason: catalogHealthy
        ? undefined
        : preferred.missingReason || file.missingReason,
      resourceKey: preferred.resourceKey || file.resourceKey,
      mimeType: preferred.mimeType ?? file.mimeType,
      originFileName: preferred.originFileName || file.originFileName,
      relativePath: preferred.relativePath || file.relativePath,
      messageTime:
        catalogFile?.messageTime ||
        (preferred as WorkspaceFileItem).messageTime,
    };

    setOpenTabs((prev) => {
      const nextKey = workspaceFileKey(resolved);
      const next = {
        ...resolved,
        openedAt: openedAtFor(prev, nextKey),
      };
      // 同一个文件只留一个预览 tab（详见 `upsertWorkspaceTab` 的注释）：
      // 任务 tab 与文件 tab 身份键不同，但渲染的是同一份内容。
      return upsertWorkspaceTab(prev, next);
    });
    selectTab(workspaceFileKey(resolved));
    persistSelectedFilePath(workspaceRelativePath(resolved));
    setViewMode("preview");
    // 显式打开即清掉该文件的失败重试记录：失败结果不跨打开长期缓存。
    clearPreviewFailureRetries(
      previewFailureRetriesRef.current,
      workspaceFileKey(resolved)
    );
    if (
      resolved.missing ||
      isTicketlessContentUrl(resolved.previewUrl || resolved.url) ||
      /\/v1\/file_tool\//.test(resolved.previewUrl || resolved.url || "")
    ) {
      // 打开时已是缺失态或挂着无票/旧 file_tool 地址（旧快照 /
      // catalog 未追上）：自动 stat 重验拿新票，不等用户点刷新；
      // stat 失败保持现状卡。
      void revalidateFileSilently(resolved);
    } else if (
      openTabs.some(
        (tab) => workspaceTabKey(tab) === workspaceFileKey(resolved)
      )
    ) {
      // 重开已打开的 tab：预览组件可能还挂着旧失败态，URL 没变时
      // refreshDeps 不触发重取，强制重挂重取；再失败走自动重验。
      bumpReloadFor(key);
    }
  });

  // 刷新恢复全部标签：存档是 homePath 列表，按存档顺序逐个命中
  // catalog 或 stat 一次拿新票，首页标签与选中标签一并恢复；
  // 文件已删/stat 失败只跳过该标签。只在前台会话恢复，后台
  // 保活实例不抢 stat；恢复落定前持久化与自动首页都等着。
  const tabsRestoreInFlightRef = useRef("");
  useEffect(() => {
    if (!active || tabsRestoreSettled) {
      return;
    }
    const stored = initialPanelState;
    if (!panelSessionId || (!stored.openFilePaths.length && !stored.homeTabOpen)) {
      setTabsRestoreSettled(true);
      return;
    }
    const restoreKey = `${workspacePanelScope}:${panelSessionId}:${stored.openFilePaths.join("|")}:${stored.homeTabOpen}:${stored.selectedTabKey}`;
    if (tabsRestoreInFlightRef.current === restoreKey) {
      return;
    }
    tabsRestoreInFlightRef.current = restoreKey;
    let cancelled = false;
    void (async () => {
      const resolved = await Promise.all(
        stored.openFilePaths.map((path) =>
          resolveWorkspaceFileByPathWithStat(
            catalog,
            path,
            (homePath) =>
              statWorkspaceFileWithLegacyPrefix(panelSessionId, homePath).catch(
                () => null
              ),
            // 硬刷新恢复必须 stat 拿新票：catalog 命中旧票时
            // 预览必失败、只能手动刷新，正是旧会话失效根因。
            { preferFreshStat: true }
          ).catch(() => undefined)
        )
      );
      if (cancelled) {
        if (tabsRestoreInFlightRef.current === restoreKey) {
          tabsRestoreInFlightRef.current = "";
        }
        return;
      }
      const restoredFileTabs = resolved
        .filter((file): file is WorkspaceFileItem => Boolean(file))
        .map((file) => ({ ...file, openedAt: Date.now() }));
      const restoredTabs: WorkspaceTab[] = [
        ...(stored.homeTabOpen ? [createWorkspaceHomeTab()] : []),
        ...restoredFileTabs,
      ];
      if (restoredTabs.length) {
        // 恢复期间自动定位交付 / 用户点击先开的标签不丢：与存档
        // 合并去重，选中项保持当前（交付定位优先于存档旧选中）；
        // 没有当前标签时才落回存档选中。落定后持久化合并结果，
        // stat 失败的失效存档标签随之清掉、不再每次刷新复活。
        const currentTabs = openTabsRef.current;
        const merged = mergeRestoredWorkspaceTabs(currentTabs, restoredTabs);
        setOpenTabs(merged);
        const currentSelected = selectedKeyRef.current;
        const keepCurrentSelection =
          currentTabs.length > 0 &&
          currentSelected &&
          merged.some((tab) => workspaceTabKey(tab) === currentSelected);
        if (!keepCurrentSelection) {
          const selectedFileTab = restoredFileTabs.find(
            (tab) => workspaceRelativePath(tab) === stored.selectedTabKey
          );
          if (stored.selectedTabKey === "workspace-home" && stored.homeTabOpen) {
            setSelectedKey(WORKSPACE_HOME_TAB_KEY);
          } else if (selectedFileTab) {
            setSelectedKey(workspaceTabKey(selectedFileTab));
          } else {
            setSelectedKey(
              workspaceTabKey(restoredTabs[restoredTabs.length - 1])
            );
          }
          setViewMode("preview");
        }
      }
      setTabsRestoreSettled(true);
    })();
    return () => {
      cancelled = true;
    };
    // 只认存档快照与首次激活；catalog 后到不重复恢复。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, workspacePanelScope, panelSessionId, initialPanelState, tabsRestoreSettled]);

  // ChatView 可能先收到文件点击、后挂载 ActionView，因此 pending 文件必须在
  // 子视图挂载后消费一次，消费完成由父级清空，避免重复打开。
  useEffect(() => {
    if (!pendingPreviewFile) return;
    openFileInTab(pendingPreviewFile);
    onPendingPreviewFileConsumed?.();
  }, [pendingPreviewFile, openFileInTab, onPendingPreviewFileConsumed]);

  // 工具卡 chip 推来的 source tab。同样需要「挂载后消费一次」。
  // 特例：`file` source 若命中会话产物 catalog，就并进同 key 的文件 tab ——
  // 那条链路有完整的文件工具条（下载 / 外开 / 源码切换），比 source tab 更完整。
  // 命中不了则显式带上降级原因，让面板同步渲染提示而不是先闪一个 spinner
  // （TASKS.md §5 决策点 B：前端没有按绝对路径读文件的接口）。
  useEffect(() => {
    if (!pendingSourceTab) return;
    const { source, ...rest } = pendingSourceTab;
    if (source.type === "file") {
      const hit = findWorkspaceFileByPath(catalog, source.path);
      // catalog 里可能残留 missing 项（产物已删除 / 未上传完）。合并进去只会
      // 打开一个打不开的文件 tab，把手里已有的 fallbackContent 丢掉。
      if (hit && !hit.missing) {
        openFileInTab(hit as CHAT.TFile);
      } else {
        openSourceInTab({
          ...rest,
          source,
          // 有兜底正文（read 的已读片段 / write 的写入内容）就不算「不可预览」，
          // 否则面板会先弹降级提示、把手里已有的内容丢掉。
          unavailableReason:
            rest.fallbackContent !== undefined
              ? rest.unavailableReason
              : rest.unavailableReason ||
                `该文件不在会话产物中，无法预览：${source.path}`,
        });
      }
    } else {
      openSourceInTab({
        ...rest,
        source
      });
    }
    onPendingSourceTabConsumed?.();
  }, [pendingSourceTab, catalog, openFileInTab, openSourceInTab, onPendingSourceTabConsumed]);

  // 时间线 / 右上角「智能体」面板推来的子智能体 tab。同样「挂载后消费一次」。
  useEffect(() => {
    if (!pendingAgentTab) return;
    openAgentInTab(pendingAgentTab);
    onPendingAgentTabConsumed?.();
  }, [pendingAgentTab, openAgentInTab, onPendingAgentTabConsumed]);

  useEffect(() => {
    if (!pendingAgentDirectoryTab) return;
    openAgentDirectoryInTab();
    onPendingAgentDirectoryTabConsumed?.();
  }, [
    pendingAgentDirectoryTab,
    openAgentDirectoryInTab,
    onPendingAgentDirectoryTabConsumed,
  ]);

  useEffect(() => {
    if (!pendingSessionTab) return;
    openSessionInTab(pendingSessionTab);
    onPendingSessionTabConsumed?.();
  }, [pendingSessionTab, openSessionInTab, onPendingSessionTabConsumed]);

  useEffect(() => {
    if (!pendingWorkspaceHome) return;
    openWorkspaceHomeInTab();
    onPendingWorkspaceHomeConsumed?.();
  }, [
    openWorkspaceHomeInTab,
    onPendingWorkspaceHomeConsumed,
    pendingWorkspaceHome,
  ]);

  useEffect(() => {
    if (!pendingTaskTab) return;
    openTaskInTab(pendingTaskTab);
    onPendingTaskTabConsumed?.();
  }, [pendingTaskTab, openTaskInTab, onPendingTaskTabConsumed]);

  useEffect(() => {
    if (!pendingDesktopTab) return;
    openDesktopInTab(pendingDesktopTab);
    onPendingDesktopTabConsumed?.();
  }, [pendingDesktopTab, openDesktopInTab, onPendingDesktopTabConsumed]);

  const hasPendingWorkspaceTab = Boolean(
    pendingPreviewFile ||
      pendingSourceTab ||
      pendingAgentTab ||
      pendingAgentDirectoryTab ||
      pendingSessionTab ||
      pendingWorkspaceHome ||
      pendingTaskTab ||
      pendingDesktopTab
  );
  useEffect(() => {
    // 自动跟随打开不补首页：没有内容 tab 就保持 0，由宿主收起面板。
    if (
      !active ||
      !tabsRestoreSettled ||
      suppressAutoHomeTab ||
      openTabs.length > 0 ||
      hasPendingWorkspaceTab
    ) {
      return;
    }
    openWorkspaceHomeInTab();
  }, [
    active,
    hasPendingWorkspaceTab,
    openTabs.length,
    openWorkspaceHomeInTab,
    suppressAutoHomeTab,
    tabsRestoreSettled,
  ]);

  // tab 数量上报宿主：数量变化、只剩首页状态变化、pending 意图被消费后都上报，
  // 宿主等这份确认再决定是否收起（防 intent 刚消费、tab 未上报的竞态误收）。
  //
  // 上报必须带 intent 序号：消费 effect 与上报 effect 在同一次提交里
  // 先后运行，上报闭包里的 openTabs 还是消费前的旧值（通常 0）。把
  // 「这份 count 生成时 pending 序号是多少 / 最近消费了哪个序号」
  // 一起报给宿主，宿主才能只采信消费后的 count；否则旧 0 会把刚
  // 打开的面板收起，表现为工具卡点两下才打开。
  //
  // 宿主可能每轮渲染都传新的回调，所以用 ref 固定住，避免每次父级重渲染
  // 都重复上报同一个数字。
  const onTabsChangeRef = useRef(onTabsChange);
  useEffect(() => {
    onTabsChangeRef.current = onTabsChange;
  }, [onTabsChange]);
  const lastPendingIntentSeqRef = useRef(0);
  useEffect(() => {
    if (pendingIntentSeq > 0) {
      lastPendingIntentSeqRef.current = pendingIntentSeq;
    }
  }, [pendingIntentSeq]);
  const onlyHomeTab =
    openTabs.length === 1 && isWorkspaceHomeTab(openTabs[0]);
  useEffect(() => {
    onTabsChangeRef.current?.(openTabs.length, onlyHomeTab, {
      pendingIntentSeq: hasPendingWorkspaceTab ? pendingIntentSeq : 0,
      consumedIntentSeq: hasPendingWorkspaceTab
        ? 0
        : lastPendingIntentSeqRef.current,
    });
  }, [
    hasPendingWorkspaceTab,
    onlyHomeTab,
    openTabs.length,
    pendingIntentSeq,
  ]);

  useEffect(() => {
    rememberWorkspaceTabState(workspaceStateKey, {
      tabs: openTabs,
      selectedKey,
      viewMode,
    });
  }, [openTabs, selectedKey, viewMode, workspaceStateKey]);

  useEffect(() => {
    setBackStack((prev) => pruneTabHistory(prev, openTabKeys));
  }, [openTabKeys]);

  // 筛选不变量：所选类已无 tab（关光了）→ 回到全部；
  // 选中 tab 不在筛选内（关闭落点/返回落到了别类）→ 落到该类最近 tab。
  // 外部打开新 tab 走 selectTab，会先把筛选清掉，不会被这里弹回。
  useEffect(() => {
    if (!tabCategoryFilter) return;
    const inCategory = files.filter(
      (tab) =>
        workspaceTabCategory((tab as { kind?: string }).kind) ===
        tabCategoryFilter
    );
    if (!inCategory.length) {
      setTabCategoryFilter(null);
      return;
    }
    const selected = files.find(
      (tab) => workspaceTabKey(tab) === currentTabKey
    );
    if (
      selected &&
      workspaceTabCategory((selected as { kind?: string }).kind) !==
        tabCategoryFilter
    ) {
      setSelectedKey(workspaceTabKey(inCategory[inCategory.length - 1]));
    }
  }, [tabCategoryFilter, files, currentTabKey]);

  useEffect(() => {
    setViewMode("preview");
  }, [selectedKey]);

  /**
   * tab 条溢出探测：滚动 / 容器尺寸变化时更新左右遮罩。
   *
   * 对齐 ZCode `AnimatedSidePanePanel.tsx:968-984` —— 只在真的有溢出的一侧做
   * `mask-image` 渐隐，所以滚动条可以隐藏（遮罩本身就是「还能滚」的提示）。
   * `files.length` 进依赖是因为容器只在有 tab 时才挂载。
   */
  useEffect(() => {
    const el = tabsRef.current;
    if (!el) return;
    const update = () => {
      const left = el.scrollLeft > 1;
      const right = el.scrollLeft + el.clientWidth < el.scrollWidth - 1;
      setTabsMask((prev) => {
        if (prev.left === left && prev.right === right) {
          return prev;
        }
        return {
          left,
          right,
        };
      });
    };
    update();
    el.addEventListener("scroll", update, { passive: true });
    const observer = new ResizeObserver(update);
    observer.observe(el);
    return () => {
      el.removeEventListener("scroll", update);
      observer.disconnect();
    };
  }, [files.length]);

  /**
   * 激活的 tab 滚入视野。
   *
   * tab 采用 ZCode 的等宽收缩（156px → 60px）后，tab 多起来时新打开的 tab 可能
   * 直接落在视野外 —— ZCode 侧栏 tab 少、没遇到这个问题，这里必须补上。
   * smooth 滚入（reduced 瞬时）、落定校正见 useActiveTabScrollIntoView。
   */
  useActiveTabScrollIntoView(
    tabsRef,
    `${currentTabKey}:${files.length}`,
    reduce,
    '[data-active="true"]'
  );

  useImperativeHandle(ref, () => {
    // 暴露给 ChatView 的命令只改变 ActionView 自己的视图状态，不把文件目录
    // 逻辑泄漏到父组件。工作区没有「模式」之分：旧的 `changeActionView(follow)`
    // 已随「动态」伪模式一起删掉，内容区完全由选中的 tab 决定。
    return {
      ...planRef.current!,
      setFilePreview: (file) => {
        if (!file) {
          return;
        }
        openFileInTab(file);
      },
      openWorkspaceHome: openWorkspaceHomeInTab,
      openSourceTab: (tab) => {
        // parent 的 chat 轮次尚未挂载时，tab 也得先落盘，因此复用 pending 通道：
        // 这里直接写 state（ActionView 已挂载才会被调用），无需父级缓存。
        openSourceInTab(tab);
      },
      openAgentTab: (payload) => {
        openAgentInTab(payload);
      },
      openAgentDirectoryTab: () => {
        openAgentDirectoryInTab();
      },
      openSessionTab: (payload) => {
        openSessionInTab(payload);
      },
      openTaskTab: (payload) => {
        openTaskInTab(payload);
      },
      openDesktopTab: (payload) => {
        openDesktopInTab(payload);
      },
      closeWorkspaceTab: (key) => {
        closeTab(key);
      },
    };
  });

  const selectedTab: WorkspaceTab | undefined = useMemo(() => {
    // selectedKey 失效时回退到最新 tab，保证目录更新或删除后仍有稳定的可视内容。
    if (!files.length) return undefined;
    if (!selectedKey) return files[files.length - 1];
    return files.find((f) => workspaceTabKey(f) === selectedKey) || files[files.length - 1];
  }, [files, selectedKey]);

  // 八种 tab 分流：产物文件 / source / 任务 / 桌面 / Agent / 会话轨迹 / 会话树 / 工作区首页。
  const isFileTabSelected = Boolean(
    selectedTab &&
      !isSourceTab(selectedTab) &&
      !isTaskTab(selectedTab) &&
      !isDesktopTab(selectedTab) &&
      !isAgentTab(selectedTab) &&
      !isSessionTreeTab(selectedTab) &&
      !isSessionTab(selectedTab) &&
      !isWorkspaceHomeTab(selectedTab)
  );
  const selectedFile: WorkspaceFileItem | undefined = isFileTabSelected
    ? (selectedTab as WorkspaceFileItem)
    : undefined;
  const selectedSource: WorkspaceSourceTab | undefined =
    selectedTab && isSourceTab(selectedTab) ? selectedTab : undefined;
  const selectedTask: WorkspaceTaskTab | undefined =
    selectedTab && isTaskTab(selectedTab) ? selectedTab : undefined;
  const selectedDesktop: WorkspaceDesktopTab | undefined =
    selectedTab && isDesktopTab(selectedTab) ? selectedTab : undefined;
  const selectedAgent: WorkspaceAgentTab | undefined =
    selectedTab && isAgentTab(selectedTab) ? selectedTab : undefined;
  const selectedSession: WorkspaceSessionTab | undefined =
    selectedTab && isSessionTab(selectedTab) ? selectedTab : undefined;

  const showFileBrowser = files.length > 0;
  /**
   * 内容区分派：**只看选中的 tab**。
   *
   * 没有第二套「模式」了 —— 旧的 `panelMode: "follow"`（动态跟随）已删掉；
   * 没有 tab 时由工作区首页兜底，不再产生空白面板。
   */
  const paneMode = resolveWorkspacePaneMode(selectedTab);
  // 分类筛选：只有同时开着两类以上 tab 时才出现分段控件；
  // 点段真筛选下方 tab 条（旧版只跳转、不筛选，用户预期落空）。
  const tabCategories = presentWorkspaceTabCategories(
    files.map((tab) => (tab as { kind?: string }).kind)
  );
  const applyTabCategoryFilter = (
    category: WorkspaceTabCategory | null
  ) => {
    setTabCategoryFilter(category);
    if (!category) return;
    // 当前选中不在该类时，落到该类最近打开的 tab，
    // 让内容区与筛出的 tab 条始终对得上。
    const selectedCategory = selectedTab
      ? workspaceTabCategory((selectedTab as { kind?: string }).kind)
      : null;
    if (selectedCategory !== category) {
      const target = [...files]
        .reverse()
        .find(
          (tab) =>
            workspaceTabCategory((tab as { kind?: string }).kind) ===
            category
        );
      if (target) {
        setBackStack((prev) =>
          pushTabHistory(prev, currentTabKey, workspaceTabKey(target))
        );
        setSelectedKey(workspaceTabKey(target));
      }
    }
  };
  const reloadGeneration = selectedFile
    ? reloadGenerationFor(reloadGenerations, workspaceFileKey(selectedFile))
    : 0;
  const rawPreviewUrl = toFilePreviewUrl(
    selectedFile?.previewUrl || selectedFile?.url || ""
  );
  const previewUrl = appendPreviewRevision(rawPreviewUrl, reloadGeneration);
  const downloadUrl =
    selectedFile?.downloadUrl || selectedFile?.url || "";
  const previewFile = useMemo(() => {
    if (!selectedFile) {
      return undefined;
    }
    return {
      ...selectedFile,
      url: appendPreviewRevision(
        toFilePreviewUrl(selectedFile.url || selectedFile.previewUrl || ""),
        reloadGeneration
      ),
      previewUrl,
    };
  }, [previewUrl, reloadGeneration, selectedFile]);
  const selectedExt = (
    selectedFile?.type ||
    selectedFile?.name?.split(".").pop() ||
    ""
  ).toLowerCase();
  // HTML 默认直接渲染；源码模式仍可看源码
  const canSourceMode = Boolean(
    selectedFile &&
      (isTextCopyableFileLike(selectedFile) || selectedExt === "code")
  );
  const forceSource = viewMode === "source" && canSourceMode;

  const handleDownload = useMemoizedFn(() => {
    if (!downloadUrl || !selectedFile) return;
    downloadFile(downloadUrl, selectedFile.name);
  });

  /**
   * 预览取数失败（旧 URL / CORS 形态过期；预览票不过期）自动重验一次：
   * stat 拿新 URL 重挂重试，不等用户点刷新。同一文件一次打开
   * 周期只自动重试一次，持续失败停在错误卡，防新票 URL 循环。
   */
  const handlePreviewLoadError = useMemoizedFn(
    (failedFile?: WorkspaceFileItem) => {
      // 身份由渲染时捕获：A 的迟到失败不能替正在看的 B 申领重试。
      const target = failedFile || selectedFile;
      if (!target) {
        return;
      }
      if (
        !claimPreviewFailureRetry(
          previewFailureRetriesRef.current,
          workspaceFileKey(target)
        )
      ) {
        return;
      }
      void revalidateFileSilently(target);
    }
  );

  /**
   * 刷新不是盲目 remount，而是先向 workspace 对账版本。
   *
   * 版本没变时保留当前 URL，让浏览器命中缓存；版本变化时更新 URL，renderer 自然
   * 重新读取。这样既不会出现 60 秒陈旧，也不会每次刷新都重下整份大文件。
   */
  const refreshActiveFile = useMemoizedFn(
    async (source: "manual" | "probe" = "manual", invalidated = false) => {
    const targetFile = selectedFile;
    const targetKey = targetFile ? workspaceFileKey(targetFile) : "";
    const relativePath =
      targetFile?.homePath ||
      targetFile?.relativePath ||
      targetFile?.originFileName;
    if (!relativePath || !workspaceStateKey) {
      bumpReloadFor(targetKey);
      return;
    }
    const token = claimPreviewRequest(previewRequestsRef.current, targetKey);
    const isStale = () =>
      !isLatestPreviewRequest(previewRequestsRef.current, targetKey, token);
    try {
      const entry = await statWorkspaceFileWithLegacyPrefix(
        workspaceStateKey,
        relativePath
      );
      if (isStale()) {
        return;
      }
      const latest = {
        ...(toChatWorkspaceFile(entry) as WorkspaceFileItem),
        missing: false,
        missingReason: "",
      };
      const latestFile = latest;
      setFileOverrides((prev) => {
        const next = new Map(prev);
        next.set(workspaceFileKey(latestFile), latestFile);
        return next;
      });
      setOpenTabs((prev) =>
        prev.map((tab) => {
          if (workspaceTabKey(tab) !== targetKey || isTaskTab(tab)) {
            return tab;
          }
          return mergeFileTabWithCatalog(
            tab as WorkspaceFileItem,
            latestFile
          );
        })
      );
      if (source === "probe") {
        bumpReloadFor(targetKey);
      } else if (
        targetFile?.version &&
        latest.version === targetFile.version &&
        selectedKeyRef.current === targetKey
      ) {
        toast.success("文件未变化");
      }
    } catch (error) {
      if (isStale()) {
        return;
      }
      const message =
        error instanceof Error && error.message
          ? error.message
          : "刷新文件失败";
      if (source === "probe") {
        if (invalidated || /不存在|not found|404/i.test(message)) {
          const missingFile: WorkspaceFileItem = {
            ...(targetFile as WorkspaceFileItem),
            missing: true,
            missingReason: message || "文件不存在",
          };
          setFileOverrides((prev) => {
            const next = new Map(prev);
            next.set(targetKey, missingFile);
            return next;
          });
          setOpenTabs((prev) =>
            prev.map((tab) =>
              workspaceTabKey(tab) === targetKey && !isTaskTab(tab)
                ? missingFile
                : tab
            )
          );
          bumpReloadFor(targetKey);
        }
        return;
      }
      // 手动刷新失败给重试；探针路径已在上方 return，不打扰。
      // 已切到别的文件时旧失败不弹到新文件头上，旧版仍可用。
      if (selectedKeyRef.current !== targetKey) {
        return;
      }
      toast.error(message, {
        duration: 8000,
        action: {
          label: "重试",
          onClick: () => void refreshActiveFile("manual"),
        },
      });
    }
  });

  useWorkspaceFilePreviewProbe({
    sessionId: workspaceSessionId || workspaceStateKey,
    relativePath: selectedFile
      ? selectedFile.relativePath || selectedFile.originFileName
      : undefined,
    enabled: active && paneMode === "file" && Boolean(selectedFile),
    onFileChanged: ({ invalidated }) => {
      void refreshActiveFile("probe", invalidated);
    },
  });

  const handleOpenExternal = useMemoizedFn(() => {
    if (!previewUrl) return;
    window.open(previewUrl, "_blank", "noopener,noreferrer");
  });

  const handleCopyLink = useMemoizedFn(async () => {
    if (!downloadUrl) {
      toast.warning("暂无可复制链接");
      return;
    }
    // 等剪贴板真结果再报成功：被拒时如实提示，不让用户粘到旧内容。
    const ok = await copyToClipboard(downloadUrl);
    if (ok) toast.success("链接已复制");
    else toastErrorOnce("复制失败，请手动复制链接");
  });

  const selectedKind = resolveFileKind(selectedFile?.type, selectedFile?.name);

  /**
   * 单行面包屑（对齐 ZCode `PreviewPane.tsx:1546-1568`）。
   *
   * 旧版这里是「badge + 两行文本」：title 去掉扩展名、subtitle 是类型标签
   * （如 `Python · PY`）。两行加起来的信息量不抵一行完整文件名，且非 PDF 时
   * title 丢掉了扩展名，反而更难辨认。
   */
  const fileCrumb = useMemo(() => {
    const raw = selectedFile?.relativePath || selectedFile?.name || "";
    const parsed = pathBreadcrumb(raw);
    return {
      parents: parsed.parents,
      file: selectedFile?.name || parsed.file,
    };
  }, [selectedFile]);

  // 头部底部分隔线条件渲染：只有 pdf / Office / 音视频才画（见
  // shouldShowPreviewHeaderDivider）。代码 / 文本 / 图片的头部与内容同属一个平面。
  const showFileHeaderDivider = useMemo(
    () =>
      shouldShowPreviewHeaderDivider(
        resolveFilePreviewKind({
          name: selectedFile?.name,
          mimeType: selectedFile?.mimeType ?? undefined,
        })
      ),
    [selectedFile?.name, selectedFile?.mimeType]
  );

  const selectedPdfIcon =
    selectedKind === "pdf" ? iconType.pdf : undefined;
  const activeTabIndex = Math.max(
    0,
    visibleFiles.findIndex(
      (tab) => workspaceTabKey(tab) === workspaceTabKey(selectedTab || files[0])
    )
  );

  return (
    <motion.div
      className={cn(
        "cute-workspace-content flex h-full w-full flex-col overflow-hidden bg-background",
        className
      )}
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      // 面板入场是纯透明度变化，弹簧对 opacity 没有意义（无位移可回弹），
      // 这里继续用短 ease-out；真正需要物理感的是 tab 高亮与卡片浮起。
      transition={{
        duration: reduce ? DURATION.reduced : DURATION.message,
        ease: EASE_OUT,
      }}
    >
      {/* 顶栏：最左「返回上一个标签页」+ 已打开 tab；右侧是标签页列表与关闭操作。
          内容区完全由选中的 tab 决定。
          ZCode `AnimatedSidePanePanel.tsx:946` 的 TabsList 是
          `border-b border-border/50 bg-transparent` —— **半透明分隔线 + 无底色**。
          全量 `border-border` 配 `bg-surface/30` 会把这一行画成一条明显的横杠。 */}
      {tabCategories.length > 1 ? (
        <div className="flex shrink-0 items-center px-3 pt-2.5">
          {/* Apple segmented control：灰轨道 + 滑动白块，一眼是「筛选」。
              段：全部 + 真有 tab 的类（带计数）；点段真筛选下方 tab 条。 */}
          <div
            role="group"
            aria-label="筛选工作区标签"
            data-testid="workspace-tab-categories"
            className="inline-flex items-center gap-0.5 rounded-md bg-surface-hover p-0.5"
          >
            {[
              { key: null as WorkspaceTabCategory | null, label: "全部", count: files.length },
              ...tabCategories,
            ].map((category) => {
              const selected = tabCategoryFilter === category.key;
              return (
                <button
                  key={category.key ?? "all"}
                  type="button"
                  aria-pressed={selected}
                  data-testid={`workspace-tab-filter-${category.key ?? "all"}`}
                  onClick={() => applyTabCategoryFilter(category.key)}
                  className={cn(
                    "relative inline-flex h-6 items-center gap-1 rounded-lg px-2.5 text-ui-sm transition-colors",
                    selected
                      ? "text-foreground"
                      : "text-foreground-subtle hover:text-foreground"
                  )}
                >
                  {selected ? (
                    <motion.span
                      aria-hidden
                      layoutId={
                        reduce
                          ? undefined
                          : `workspace-tab-filter-${tabIdPrefix}`
                      }
                      transition={{
                        layout: reduce ? { duration: 0 } : SPRING_SOFT,
                      }}
                      className="absolute inset-0 rounded-lg bg-surface-raised shadow-sm"
                    />
                  ) : null}
                  <span className="relative z-[1]">{category.label}</span>
                  <span className="relative z-[1] tabular-nums text-foreground-subtle">
                    {category.count}
                  </span>
                </button>
              );
            })}
          </div>
        </div>
      ) : null}
      <div className="cute-workspace-toolbar flex h-10 shrink-0 items-center px-3">
        <div className="flex min-w-0 flex-1 items-center gap-2">
          {/* 最左固定位：返回上一个标签页。关闭标签后的相邻落点不会写入历史。 */}
          {files.length > 0 ? (
            <div className="flex shrink-0 items-center">
              <SimpleTooltip
                label={backTarget ? "返回上一个标签页" : "没有可返回的标签页"}
                side="bottom"
              >
                <span className="inline-flex">
                  <button
                    type="button"
                    onClick={goBack}
                    disabled={!backTarget}
                    className={cn(iconBtnClass, "disabled:opacity-40")}
                    aria-label="返回上一个标签页"
                    data-testid="workspace-tab-back"
                  >
                    <ArrowLeft className="size-4" />
                  </button>
                </span>
              </SimpleTooltip>
            </div>
          ) : null}
          {files.length > 0 ? (
            <div
              ref={tabsRef}
              role="tablist"
              aria-label="工作区标签页"
              aria-orientation="horizontal"
              onKeyDown={handleTabListKeyDown}
              className={cn(
                // 滚动条隐藏走全局 `.no-scrollbar`（未分层、特异性高于
                // `* { scrollbar-width: auto }`）：Tailwind 任意工具类在
                // utilities 层，桌面端会被未分层全局规则覆盖出横条。
                // h-7 + overflow-y-hidden 固定条高，2/4/12 个标签都不跳。
                "cute-workspace-tabs no-scrollbar flex h-7 min-w-0 flex-1 items-center gap-1 overflow-x-auto overflow-y-hidden",
                tabsMaskClass(tabsMask)
              )}
            >
              {/* 没有「动态」按钮了：旧的动态跟随模式（`panelMode: "follow"`）已删掉，
                  点工具卡现在开一个真实的「任务预览 tab」，和文件 tab 同一条 tab 栏。 */}
              <AnimatePresence initial={false} mode="popLayout">
              {visibleFiles.map((tab, tabIndex) => {
                const key = workspaceTabKey(tab);
                const active = key === workspaceTabKey(selectedTab || files[0]);
                // 图标 / 标题 / diff 徽章统一由 workspaceTabDisplay 解析 —— 与
                // 「标签页列表」浮层共用同一份，加 tab 类型时不会漏改一处。
                const display =
                  tabDisplays.get(key) ?? resolveWorkspaceTabDisplay(tab);
                const titleParts = splitWorkspaceTabTitle(display.title);
                return (
                  // 分组容器：tab 主体与关闭按钮是两个动作，不能嵌套在同一个 button 里。
                  // 对齐 ZCode `SidePaneTabTrigger.tsx:147-162`：
                  // - `border border-transparent` 预留边框位，active 只换底色 → 不跳变
                  // - 基准宽 9.75rem（156px），**不增长**、可收缩 → tab 少时等宽整齐，
                  //   多时收缩后滚动；ZCode 的 `min-w-15`（60px）在 Cute 的宽面板下
                  //   会把「徽章 + 标题 + 关闭按钮」挤到看不见标题，故下限抬到 110px。
                  // - 关闭按钮 `absolute right-1`，**不占 flex 流** → 标题宽度恒定
                  // - 中键关闭（ZCode 同款 auxclick 处理，避免浏览器自动滚动）
                  <ContextMenu key={key}>
                  <ContextMenuTrigger asChild>
                  <motion.span
                    layout={!reduce}
                    initial={{ opacity: 0, scale: 0.96 }}
                    animate={{ opacity: 1, scale: 1 }}
                    exit={{ opacity: 0, scale: 0.96 }}
                    transition={{
                      // layout（开/关 tab 时其余 tab 让位）走弹簧；
                      // 进出场的 opacity/scale 仍是短 ease。
                      layout: reduce ? { duration: 0 } : SPRING_SOFT,
                      opacity: {
                        duration: reduce
                          ? DURATION.reduced
                          : DURATION.quick,
                        ease: EASE_OUT,
                      },
                      scale: {
                        duration: reduce
                          ? DURATION.reduced
                          : DURATION.quick,
                        ease: EASE_OUT,
                      },
                    }}
                    data-active={active ? "true" : undefined}
                    onAuxClick={(event) => {
                      if (event.button !== 1) return;
                      event.preventDefault();
                      event.stopPropagation();
                      closeTab(key);
                    }}
                    className={cn(
                      // `pr-5` 给右侧关闭按钮**固定**留位（X 是 absolute，size-4 @ right-1）：
                      // 标题用 `text-overflow: ellipsis` 截断，留位固定，省略号不会压到 X 上，
                      // 也不会因为 hover 时 X 浮出而重新截断。
                      "cute-workspace-tab group relative flex h-7 items-center overflow-hidden rounded-sm border border-transparent pl-2 pr-5 transition-colors",
                      // 同名标签带目录段：目录已按尾部预算截断（见
                      // workspaceTabDisplay），再抬高最小宽给文件名主干
                      // 与扩展名留位，不足时标签条局部横滚。
                      display.directory
                        ? "max-w-[240px] min-w-[168px] flex-[0_1_15rem]"
                        : "max-w-[156px] min-w-[110px] flex-[0_1_9.75rem]",
                      active
                        ? "text-foreground"
                        : "text-foreground-subtle hover:bg-surface-hover hover:text-foreground"
                    )}
                  >
                    {active ? (
                      // 滑动指示器：选中底色是单块 layoutId 滑块，
                      // 在 tab 间滑过去而不是各 tab 底色瞬切。
                      <motion.span
                        aria-hidden
                        data-workspace-tab-indicator="true"
                        layoutId={
                          reduce ? undefined : tabIndicatorLayoutId
                        }
                        transition={{
                          layout: reduce
                            ? { duration: 0 }
                            : SPRING_SOFT,
                        }}
                        className="absolute inset-0 rounded-sm bg-selected"
                      />
                    ) : null}
                    <TabTitleTooltip
                      className="relative z-[1]"
                      label={display.hint || display.title}
                      role="tab"
                      id={workspaceTabId(tabIndex)}
                      aria-selected={active}
                      aria-controls={workspaceTabPanelId}
                      aria-keyshortcuts="Delete"
                      data-workspace-tab-index={tabIndex}
                      data-workspace-tab-key={key}
                      tabIndex={active ? 0 : -1}
                      onActivate={() => {
                        selectTab(key);
                      }}
                    >
                      <WorkspaceTabIcon spec={display.icon} />
                      <span className="flex min-w-0 items-center">
                        {display.directory ? (
                          <span className="shrink-0 text-ui-sm font-normal text-foreground-subtle">
                            {display.directory}/
                          </span>
                        ) : null}
                        <span className="cute-workspace-tab-title min-w-0 text-ui-sm font-medium">
                          {titleParts.stem}
                        </span>
                        {titleParts.extension ? (
                          <span className="shrink-0 text-ui-sm font-medium">
                            {titleParts.extension}
                          </span>
                        ) : null}
                      </span>
                    </TabTitleTooltip>
                    {display.diffBadge ? (
                      <span className="relative z-[1] shrink-0 pl-1 text-ui-sm tabular-nums text-foreground-subtle">
                        {display.diffBadge}
                      </span>
                    ) : null}
                    <SimpleTooltip label="关闭标签页">
                    <button
                      type="button"
                      onPointerDown={(event) => event.stopPropagation()}
                      onClick={(event) => {
                        event.preventDefault();
                        event.stopPropagation();
                        closeTab(key);
                      }}
                      className={cn(
                        "absolute right-1 top-1/2 z-[1] flex size-5 -translate-y-1/2 items-center justify-center rounded-sm text-foreground-subtle transition-opacity before:absolute before:-inset-1 before:content-[''] hover:bg-surface-hover hover:text-foreground",
                        // active 的 tab 常显关闭按钮；其余 hover / 键盘聚焦时才浮出
                        active
                          ? "opacity-100"
                          : "pointer-events-none opacity-0 group-hover:pointer-events-auto group-hover:opacity-100 group-focus-within:pointer-events-auto group-focus-within:opacity-100 [@media(hover:none)]:pointer-events-auto [@media(hover:none)]:opacity-100"
                      )}
                      aria-label={`关闭 ${display.directory ? `${display.directory}/` : ""}${display.title}`}
                      tabIndex={-1}
                    >
                      <X className="h-3 w-3" />
                    </button>
                    </SimpleTooltip>
                  </motion.span>
                  </ContextMenuTrigger>
                  <ContextMenuContent className="w-44">
                    <ContextMenuItem onSelect={() => closeTab(key)}>
                      关闭标签
                    </ContextMenuItem>
                    <ContextMenuItem
                      disabled={files.length < 2}
                      onSelect={() => closeOtherTabs(key)}
                    >
                      关闭其他标签
                    </ContextMenuItem>
                    <ContextMenuSeparator />
                    <ContextMenuItem
                      variant="destructive"
                      onSelect={() => closeAllTabs()}
                    >
                      关闭全部标签
                    </ContextMenuItem>
                  </ContextMenuContent>
                  </ContextMenu>
                );
              })}
              </AnimatePresence>
            </div>
          ) : null}

          {/* tab 条最右：标签页列表 + 批量关闭命令。原来左侧的下箭头和三点菜单
              合并到这里，入口总数不增加。 */}
          {files.length > 0 ? (
            <div className="flex shrink-0 items-center">
              <WorkspaceTabOverview
                tabs={files}
                activeKey={workspaceTabKey(selectedTab || files[0])}
                onActivate={selectTab}
                onCloseTab={closeTab}
                onCloseOther={() =>
                  closeOtherTabs(workspaceTabKey(selectedTab || files[0]))
                }
                onCloseAll={closeAllTabs}
              />
            </div>
          ) : null}

          <div className="flex shrink-0 items-center gap-0.5">
            {onToggleFocusMode ? (
              <SimpleTooltip
                label={isFocusMode ? "退出沉浸模式" : "进入沉浸模式"}
                side="bottom"
              >
                <button
                  type="button"
                  onClick={onToggleFocusMode}
                  className={cn(
                    iconBtnClass,
                    isFocusMode && "bg-selected text-foreground"
                  )}
                  aria-label={isFocusMode ? "退出沉浸模式" : "进入沉浸模式"}
                >
                  {isFocusMode ? (
                    <Minimize2 className="h-3.5 w-3.5" />
                  ) : (
                    <Maximize2 className="h-3.5 w-3.5" />
                  )}
                </button>
              </SimpleTooltip>
            ) : null}
            {previewUrl ? (
              <SimpleTooltip label="在新窗口打开" side="bottom">
                <button
                  type="button"
                  className={iconBtnClass}
                  aria-label="在新窗口打开"
                  onClick={handleOpenExternal}
                >
                  <ExternalLink className="h-3.5 w-3.5" />
                </button>
              </SimpleTooltip>
            ) : null}
            <SimpleTooltip label="关闭工作区" side="bottom">
              <button
                type="button"
                onClick={onClose}
                className={iconBtnClass}
                aria-label="关闭工作区"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </SimpleTooltip>
          </div>
        </div>
      </div>

      {/* 工作区内容：工具条 + 预览。
          ZCode PreviewPane.tsx:1729 —— 内容区不套内缩卡片，直接 min-h-0 flex-1 铺满面板。 */}
      <div
        className="flex min-h-0 flex-1 flex-col overflow-hidden bg-background"
        {...(files.length > 0
          ? {
              role: "tabpanel" as const,
              id: workspaceTabPanelId,
              "aria-labelledby": workspaceTabId(activeTabIndex),
            }
          : {})}
      >
        {paneMode === "workspace-home" || paneMode === "empty" ? (
          <WorkspaceHomePanel
            focusPath={homeFocusPath}
            files={catalog}
            sessionId={workspaceSessionId || workspaceStateKey}
            active={active}
            initialExpandedPaths={panelExpandedPaths}
            onExpandedPathsChange={handlePanelExpandedPathsChange}
            onOpenFile={openFileInTab}
          />
        ) : paneMode === "session-tree" ? (
          // 会话树：与左侧 Agent 树同一份会话树，当前子树高亮、其余分支变淡。
          <div className="min-h-0 flex-1 overflow-hidden">
            <SubAgentDirectoryPanel
              sessionId={agentTreeSessionId}
              onOpenSession={onOpenAgentSession}
            />
          </div>
        ) : paneMode === "session" && selectedSession ? (
          <div className="min-h-0 flex-1 overflow-hidden">
            {renderSessionTab?.(selectedSession)}
          </div>
        ) : paneMode === "agent" && selectedAgent ? (
          // 子智能体详情：内容由宿主给（它持有最新 canonical 行与回调），
          // ActionView 只决定「哪个 tab 在前台」。
          <div className="min-h-0 flex-1 overflow-hidden">
            {renderAgentTab?.(selectedAgent)}
          </div>
        ) : paneMode === "task" && selectedTask ? (
          // 任务预览 tab（原「动态」）：内容由宿主给 —— 流式过程中任务字段不断补全，
          // 必须按稳定身份回找最新任务，不能把打开瞬间的快照存进 tab。
          <div className="min-h-0 flex-1 overflow-hidden">
            {renderTaskTab?.(selectedTask)}
          </div>
        ) : paneMode === "desktop" && selectedDesktop ? (
          <div className="min-h-0 flex-1 overflow-hidden">
            <DesktopPreviewPanel
              streamUrl={selectedDesktop.streamUrl}
              onClose={() => closeTab(selectedDesktop.key)}
            />
          </div>
        ) : paneMode === "source" && selectedSource ? (
          // source tab（patch / text / image）：直接复用工具预览面板，渲染契约与
          // 右侧工具 diff 完全一致（TASKS.md §1.2 验收：与现有 diff 一模一样）。
          <div className="min-h-0 flex-1 overflow-hidden">
            <ToolPreviewPanel
              source={selectedSource.source}
              fileUrl={selectedSource.fileUrl}
              unavailableReason={selectedSource.unavailableReason}
              output={selectedSource.output}
              status={selectedSource.status}
              startLine={selectedSource.startLine}
              fallbackContent={selectedSource.fallbackContent}
              onClose={() => closeTab(selectedSource.key)}
            />
          </div>
        ) : paneMode === "file" && showFileBrowser && selectedFile ? (
          <FilePreviewHeaderSlotContext.Provider value={fileHeaderSlot}>
            {/* 文件预览头：单行 h-10 面包屑 + ghost 操作区（对齐 ZCode
                PreviewPane.tsx:1531-1570）。旧版这里是「预览/源码 带框分段控件 +
                badge + 两行文件名 + 6 个图标」，一行信息被摊成三层。
                底部分隔线按 shouldShowPreviewHeaderDivider 条件渲染。 */}
            <div
              className={cn(
                "flex h-10 shrink-0 items-center gap-8 px-3",
                showFileHeaderDivider && "border-b border-border/50"
              )}
            >
              <div className="no-scrollbar flex min-w-0 flex-1 items-center gap-0.5 overflow-x-auto overflow-y-hidden text-ui-base text-foreground-subtle">
                {fileCrumb.parents.map((segment, index) => (
                  <Fragment key={`${segment}-${index}`}>
                    <button
                      type="button"
                      className="shrink-0 rounded-sm px-1 transition-colors hover:bg-surface-hover hover:text-foreground"
                      aria-label={`在文件总览中打开目录 ${fileCrumb.parents
                        .slice(0, index + 1)
                        .join("/")}`}
                      onClick={() => {
                        setHomeFocusPath({
                          path: fileCrumb.parents
                            .slice(0, index + 1)
                            .join("/"),
                          nonce: Date.now(),
                        });
                        openWorkspaceHomeInTab();
                      }}
                    >
                      {segment}
                    </button>
                    <ChevronRightIcon className="size-3.5 shrink-0 text-foreground-subtlest" />
                  </Fragment>
                ))}
                <span className="inline-flex min-w-0 items-center gap-1 text-foreground">
                  {selectedPdfIcon ? (
                    <img
                      src={selectedPdfIcon}
                      alt=""
                      className="size-4 shrink-0 rounded-sm object-contain"
                    />
                  ) : (
                    <span
                      className={cn(
                        "flex size-4 shrink-0 items-center justify-center rounded-sm text-ui-xs font-bold leading-none",
                        FILE_KIND_TONE
                      )}
                    >
                      {fileKindBadge(selectedKind)}
                    </span>
                  )}
                  <span className="truncate">{fileCrumb.file}</span>
                </span>
              </div>

              <div className="flex shrink-0 items-center gap-1">
                {canSourceMode ? (
                  // 「预览 / 源码」保持内联可点，但去掉旧版那个带 border + 底色的
                  // 分段控件外壳 —— 头部里不再出现盒子（ZCode 的做法是收进「…」菜单，
                  // 这里为了不牺牲可发现性保留内联，仅去壳）。
                  <div
                    role="group"
                    aria-label="预览模式"
                    className="inline-flex shrink-0 items-center gap-0.5"
                  >
                    <button
                      type="button"
                      aria-pressed={viewMode === "preview"}
                      className={cn(
                        "h-7 rounded-lg px-2 text-ui-sm font-medium transition-colors",
                        viewMode === "preview"
                          ? "bg-selected text-foreground"
                          : "text-foreground-subtle hover:bg-surface-hover hover:text-foreground"
                      )}
                      onClick={() => setViewMode("preview")}
                    >
                      预览
                    </button>
                    <button
                      type="button"
                      aria-pressed={viewMode === "source"}
                      className={cn(
                        "h-7 rounded-lg px-2 text-ui-sm font-medium transition-colors",
                        viewMode === "source"
                          ? "bg-selected text-foreground"
                          : "text-foreground-subtle hover:bg-surface-hover hover:text-foreground"
                      )}
                      onClick={() => setViewMode("source")}
                    >
                      源码
                    </button>
                  </div>
                ) : null}

                {/* 预览专属操作的插槽：HTML 预览的「选择网页元素」由 HTMLRenderer
                    用 portal 渲染到这里，和这一排按钮同列（空着时 `empty:hidden`
                    不占位、也不多吃一个 gap）。 */}
                <div
                  ref={setHeaderSlotNode}
                  className="flex shrink-0 items-center gap-0.5 empty:hidden"
                  data-testid="workspace-file-header-slot"
                />

                <div className="flex shrink-0 items-center gap-0.5">
                  {selectedKind !== "pdf" ? (
                    <SimpleTooltip label="复制链接" side="bottom">
                      <button
                        type="button"
                        className={iconBtnClass}
                        aria-label="复制链接"
                        onClick={handleCopyLink}
                      >
                        <Link2 className="h-3.5 w-3.5" />
                      </button>
                    </SimpleTooltip>
                  ) : null}
                  <SimpleTooltip label="刷新" side="bottom">
                    <button
                      type="button"
                      className={iconBtnClass}
                      aria-label="刷新"
                      onClick={() => void refreshActiveFile()}
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                    </button>
                  </SimpleTooltip>
                  <SimpleTooltip label="下载" side="bottom">
                    <span className="inline-flex">
                      <button
                        type="button"
                        className={iconBtnClass}
                        aria-label="下载"
                        disabled={!downloadUrl}
                        onClick={handleDownload}
                      >
                        <Download className="h-3.5 w-3.5" />
                      </button>
                    </span>
                  </SimpleTooltip>
                </div>
              </div>
            </div>

            {/* 入场只认文件身份：刷新 / 版本变化只重建 FileList，
                不重播 tab-content-enter；切源码 / 预览靠 forceSource
                分派，滚动容器不重挂。 */}
            <div
              className="tab-content-enter flex min-h-0 flex-1 flex-col overflow-hidden bg-background"
              key={previewEntranceKey(workspaceFileKey(selectedFile))}
            >
              <div
                className={
                  forceSource
                    ? "min-h-0 flex-1 overflow-auto"
                    : "min-h-0 flex-1 overflow-hidden"
                }
              >
                <FileList
                  key={previewContentKey(
                    workspaceFileKey(selectedFile),
                    selectedFile.version,
                    reloadGeneration
                  )}
                  filesOverride={catalog}
                  activeFile={previewFile}
                  embedded
                  forceSource={forceSource}
                  onPreviewLoadError={() =>
                    handlePreviewLoadError(selectedFile)
                  }
                />
              </div>
            </div>
          </FilePreviewHeaderSlotContext.Provider>
        ) : null}
      </div>

      <PlanView plan={plan} ref={planRef} />
    </motion.div>
  );
});

const ActionViewComp = memo(ActionViewInner);

// eslint-disable-next-line @typescript-eslint/ban-ts-comment
// @ts-expect-error
const ActionView: typeof ActionViewComp & {
  useActionView: typeof useActionView;
} = ActionViewComp;
ActionView.useActionView = useActionView;

export default ActionView;
