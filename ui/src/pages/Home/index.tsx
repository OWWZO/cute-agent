import {
  lazy,
  memo,
  startTransition,
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { AnimatePresence, motion, useIsPresent } from "motion/react";
import { Menu } from "lucide-react";
import ChatView from "@/components/ChatView";
import Loading from "@/components/ActionPanel/Loading";
import { DURATION, DURATION_QUICK, EASE_OUT, EASE_SPRING, SPRING_GENTLE, useMotionConfig } from "@/lib/motion";
import {
  GENERIC_TASK_PRODUCT,
  getProductByType,
  type SuggestedQuestion,
} from "@/utils/constants";
import {
  buildSuggestedPromptDraft,
  type PromptSelectionRequest,
} from "@/utils/suggestedPrompts";
import {
  createSessionId,
  getUniqId,
  setSessionId,
} from "@/utils";
import { toast } from "sonner";
import {
  toastDeletedWithUndo,
  toastErrorWithRetry,
  toastSuccessOnce,
} from "@/lib/toastActions";
import {
  conversationHistoryApi,
  type ConversationSessionItem,
  type SessionTitleSource,
} from "@/services/agentConversation";
import { authApi } from "@/services/auth";
import { catalogApi } from "@/services/catalog";
import { useAuth, type AuthUser } from "@/stores/auth";
import {
  normalizeCollaborationMode,
  type CollaborationMode,
} from "@/utils/agentMode";
import AgentProfilePicker, {
  type AgentProfileOption,
} from "@/components/AgentProfilePicker";
import {
  buildFeaturedConversationDetailPath,
  parseDeepResearchParams,
  ROUTES,
} from "@/router/routes";
import {
  mergeConversationHistoryMetadata,
  toConversationHistory,
} from "@/utils/conversationHistory";
import { applySessionHitlPending } from "@/utils/hitlRestore";
import { isRendererReloadNavigation } from "@/utils/rendererNavigation";
import { isSubAgentSessionId } from "@/utils/sessionTree";
import { SESSION_HISTORY_PAGE_SIZE } from "@/utils/sessionPaging";
import { Dialog, DialogContent } from "@/components/ui/dialog";
import {
  deriveConversationMetaFromInput,
  getConversationPendingFiles,
  getConversationDraft,
  isConversationDraftEmpty,
  mergeLocalRecentConversations,
  mergeRecentSessions,
  resolveTitleAdoption,
  setConversationDraft,
  setConversationPendingFiles,
  toRecentSessionItem,
} from "./homeState";
import {
  resolveConversationTarget,
  type ConversationDraft,
  type ConversationTarget,
} from "@/types/conversation";
import FeaturedConversationAdminPanel from "./FeaturedConversationAdminPanel";
import {
  isRestorableSessionDetail,
  resolveInitialSession,
  type SessionRestoreReason,
} from "./sessionBootstrap";
import {
  noteContextResume,
  resyncSessionConnection,
} from "@/conversation/data/sessionConnection";
import { publishSessionStatusChanged } from "@/conversation/data/conversationProjectionSync";
import {
  clearViewedSessionId,
  readInitialViewedSessionId,
  readViewedSessionId,
  writeViewedSessionId,
} from "./viewedSessionStorage";
import {
  readConversationDrafts,
  writeConversationDrafts,
} from "./conversationDraftStorage";
import {
  readFilePanelState,
  updateFilePanelState,
  type FilePanelState,
} from "./filePanelStateStorage";
import { agentWorkspaceApi } from "@/services/agentWorkspace";
import { useRecentSessions } from "./useRecentSessions";
import { useChannelSessionWatcher } from "./useChannelSessionWatcher";
import { resolveChannelWatcherBindingId } from "./channelWatcherBinding";
import {
  nextKeptWorkspaceViews,
  readViewFromSearch,
  type SidebarView,
} from "./sidebarViews";
import WelcomeView from "./WelcomeView";
import {
  COMPOSER_FLIP_WINDOW_MS,
  resolveComposerFlipLayoutId,
  resolveWelcomeComposerFlipLayoutId,
} from "@/components/GeneralInput/composerLayout";
import ConversationSidebar from "./ConversationSidebar";
import AgentTreeDialog from "./AgentTreeDialog";
import {
  resolveWorkspaceFileByPathWithStat,
  workspaceFileKey,
  workspaceRelativePath,
  type WorkspaceFileItem,
} from "@/components/ActionView/workspaceFiles";
import type { ToolTaskDraft } from "@/pages/ToolCatalog/toolCatalog";
import { useFeaturedAdmin } from "./useFeaturedAdmin";
import { useSessionWorkspaceFiles } from "./useSessionWorkspaceFiles";

type HomeProps = Record<string, never>;

type InitialState = {
  productType: string;
};

const LazyWorkspaceMRag = lazy(() => import("@/pages/WorkspaceMRag"));
const LazyWorkspaceImageGeneration = lazy(
  () => import("@/pages/WorkspaceImageGeneration")
);
const LazySubAgentAdmin = lazy(() => import("@/pages/SubAgentAdmin"));
const LazyModelAdmin = lazy(() => import("@/pages/ModelAdmin"));
const LazyCapabilityLibrary = lazy(() => import("@/pages/CapabilityLibrary"));
const LazyToolCatalog = lazy(() => import("@/pages/ToolCatalog"));
const LazyFeaturedConversations = lazy(
  () => import("@/pages/FeaturedConversations")
);
const LazyChannelAdmin = lazy(() => import("@/pages/ChannelAdmin"));
const LazyTaskReview = lazy(() => import("@/pages/TaskReview"));

const WorkspaceLoading: CuteType.FC = () => (
  <Loading loading branded className="h-full min-h-[240px]" />
);

/**
 * 工作区视图插槽（动效批次 D）：已访问视图保活挂载，切换只切
 * 插槽可见性（visibility，不用 display:none——后者会重启 CSS
 * 动画并丢滚动），滚动与内部状态原样保留；非激活插槽 inert +
 * aria-hidden + pointer-events-none，不抢焦点/点击/读屏。
 * 进场淡入上移只在首次挂载播一次，播完摘掉 class，之后瞬切
 * 不重播（reduced 由 motion-utilities 收口）。
 */
const WorkspaceContent: CuteType.FC<{
  viewKey: string;
  active: boolean;
  children: ReactNode;
}> = ({ viewKey, active, children }) => {
  const [entered, setEntered] = useState(false);
  return (
    <div
      data-workspace-slot={viewKey}
      inert={!active ? true : undefined}
      aria-hidden={!active || undefined}
      onAnimationEnd={(event) => {
        if (event.target === event.currentTarget) {
          setEntered(true);
        }
      }}
      className={`absolute inset-0 h-full min-h-0 ${
        active ? "visible z-10" : "invisible pointer-events-none z-0"
      } ${entered ? "" : "tab-content-enter"}`}
    >
      <Suspense fallback={<WorkspaceLoading />}>{children}</Suspense>
    </div>
  );
};

/**
 * 退场视图的输入隔离：欢迎页 ↔ 对话页交叉淡入期间两棵树短暂共存，
 * 退场那棵必须立刻 inert + 移出无障碍树，否则旧输入框还能接收
 * 键盘并把消息提交到旧会话（旧版 mode="wait" 靠先卸载躲开这一点，
 * 但那也让 shared layout 无从交叉）。useIsPresent 在退场开始时翻转。
 */
const PresenceInert: CuteType.FC<{ children: ReactNode }> = ({ children }) => {
  const isPresent = useIsPresent();
  return (
    <div
      className="h-full min-h-0 w-full"
      inert={!isPresent ? true : undefined}
      aria-hidden={!isPresent || undefined}
    >
      {children}
    </div>
  );
};

const EMPTY_INPUT: CHAT.TInputInfo = {
  message: "",
  collaborationMode: "normal",
  agentKey: null,
};

const GENERAL_AGENT_PROFILE: AgentProfileOption = {
  agentKey: "general-purpose",
  displayName: "通用助手",
  whenToUse: "通用多步骤任务：检索、分析、代码、办公与报告交付。",
};
const getRecentSessionSummaryKey = (
  conversation?: CHAT.ConversationHistory
) => {
  if (!conversation) {
    return "";
  }
  const summary = toRecentSessionItem(conversation);
  if (!summary) {
    return "";
  }
  return [
    summary.sessionId,
    summary.title,
    summary.status,
    summary.latestQueryText,
    summary.runCount,
    summary.finishedRunCount,
    summary.failedRunCount,
  ]
    .map((value) => String(value ?? ""))
    .join("\u001f");
};

const hasConversationContent = (
  conversation: CHAT.ConversationHistory | undefined
) => {
  if (!conversation) {
    return false;
  }
  return (conversation.runCount ?? 0) > 0;
};

const createConversation = (
  partial: Partial<CHAT.ConversationHistory> = {}
): CHAT.ConversationHistory => {
  const now = Date.now();
  const collaborationMode = partial.collaborationMode || "normal";
  const mainAgentKey =
    collaborationMode === "cluster"
      ? null
      : partial.mainAgentKey ?? GENERAL_AGENT_PROFILE.agentKey;
  return {
    id: partial.id || `conversation-${getUniqId()}`,
    sessionId: partial.sessionId || createSessionId(),
    title: partial.title || "新对话",
    titleSource: partial.titleSource || "default",
    productType: partial.productType || GENERIC_TASK_PRODUCT.type,
    collaborationMode,
    mainAgentKey,
    mainAgentDisplayName:
      collaborationMode === "cluster"
        ? "协调者"
        : partial.mainAgentDisplayName ??
          (mainAgentKey && mainAgentKey !== GENERAL_AGENT_PROFILE.agentKey
            ? mainAgentKey
            : GENERAL_AGENT_PROFILE.displayName),
    createdAt: partial.createdAt ?? now,
    updatedAt: partial.updatedAt ?? now,
    chatTitle: partial.chatTitle || "",
    ...partial,
  };
};

const createDraftForConversation = (
  conversation: CHAT.ConversationHistory
): ConversationDraft => ({
  draftId: conversation.id,
  sessionId: conversation.sessionId,
  productType: conversation.productType,
  collaborationMode: normalizeCollaborationMode(
    conversation.collaborationMode
  ),
  mainAgentKey: conversation.mainAgentKey ?? null,
  mainAgentDisplayName: conversation.mainAgentDisplayName || "通用助手",
  createdAt: conversation.createdAt,
});

const resolveAccountScopeKey = (user: AuthUser | null | undefined) => {
  const identity = user?.id ?? user?.userId ?? user?.account;
  const normalized = identity == null ? "" : String(identity).trim();
  return normalized || "anonymous";
};

const createInitialState = (): InitialState => {
  return {productType: GENERIC_TASK_PRODUCT.type,};
};

const Home: CuteType.FC<HomeProps> = memo(() => {
  // Home 持有跨页面的会话壳状态：当前 conversation 负责聊天，侧栏/工作区
  // 状态负责视图切换；认证状态由应用启动时的 Cookie refresh 恢复。
  const navigate = useNavigate();
  const auth = useAuth();
  const {
    featuredCards,
    featuredAdminDialogOpen,
    setFeaturedAdminDialogOpen,
    featuredAdminLoading,
    featuredAdminSubmitting,
    featuredAdminTargetSession,
    featuredAdminRecord,
    featuredAdminForm,
    resetFeaturedAdminDialog,
    handleFeaturedAdminFormChange,
    handleOpenFeaturedAdmin,
    handleSaveFeaturedDraft,
    handleToggleFeaturedStatus,
  } = useFeaturedAdmin(
    auth.user?.nickname?.trim() || auth.user?.account || ""
  );
  const initialRef = useRef<InitialState>(createInitialState());
  /**
   * 刷新恢复只由首次导航类型决定一次；组件重渲染不能把冷启动改判成刷新。
   */
  const restoreReasonRef = useRef<SessionRestoreReason>(
    isRendererReloadNavigation() ? "reload" : "cold_start"
  );
  const viewedSessionScope = `${resolveAccountScopeKey(auth.user)}:${
    initialRef.current.productType || "default"
  }`;
  /**
   * 刷新恢复的首帧绑定。
   *
   * <p>不能等 bootstrap effect 回来再切会话：那会把默认空会话先画成欢迎页，
   * 用户在慢请求期间会以为会话丢了。ZCode 的 pane 绑定在模块加载阶段同步
   * 读取，这里保持同一语义；真正的会话详情仍由 bootstrap 合并。</p>
   */
  const initialViewedSessionRef = useRef<string | null>(
    readInitialViewedSessionId(viewedSessionScope, restoreReasonRef.current)
  );
  const conversationBootstrapResolvedRef = useRef(false);
  const {
    recentSessions,
    recentSessionsLoading,
    recentSessionsLoadingMore,
    recentSessionsHasMore,
    refreshRecentSessions,
    patchRecentSessionTitle,
    patchSessionPinned,
    removeSessionLocally,
    loadMoreRecentSessions,
    recentSessionsError,
    searchResults,
    searchLoading,
    searchError,
    searchSessions,
    retrySearch,
  } = useRecentSessions();
  const [localRecentConversations, setLocalRecentConversations] = useState<
    CHAT.ConversationHistory[]
  >([]);
  const localRecentConversationsRef = useRef<CHAT.ConversationHistory[]>([]);
  const localRecentSummaryRef = useRef<Map<string, string>>(new Map());
  const upsertLocalRecentSession = useCallback(
    (conversation: CHAT.ConversationHistory) => {
      if (!conversation.sessionId || isSubAgentSessionId(conversation.sessionId)) {
        return;
      }
      const source = localRecentConversationsRef.current;
      const next = mergeLocalRecentConversations(source, conversation);
      localRecentConversationsRef.current = next;
      const nextSummaryKey = getRecentSessionSummaryKey(
        next.find((item) => item.sessionId === conversation.sessionId)
      );
      if (
        localRecentSummaryRef.current.get(conversation.sessionId) ===
        nextSummaryKey
      ) {
        return;
      }
      localRecentSummaryRef.current.set(conversation.sessionId, nextSummaryKey);
      setLocalRecentConversations(next);
    },
    []
  );
  // 视图以 URL 为唯一数据源：刷新、前进/后退、直接访问 `?view=` 都能落到同一处。
  const [searchParams, setSearchParams] = useSearchParams();
  const activeView = readViewFromSearch(searchParams);
  const setActiveView = useCallback(
    (view: SidebarView) => {
      setSearchParams(view === "chat" ? {} : { view }, { replace: true });
    },
    [setSearchParams]
  );
  // 已访问工作区视图保活（LRU 上限见 sidebarViews）：切视图只切
  // 插槽，不整树重挂。首帧深链 ?view= 直接进保活集。
  const [keptWorkspaceViews, setKeptWorkspaceViews] = useState<
    SidebarView[]
  >(() => (activeView === "chat" ? [] : [activeView]));
  useEffect(() => {
    setKeptWorkspaceViews((previous) =>
      nextKeptWorkspaceViews(previous, activeView)
    );
  }, [activeView]);
  const renderedWorkspaceViews =
    activeView === "chat" || keptWorkspaceViews.includes(activeView)
      ? keptWorkspaceViews
      : [...keptWorkspaceViews, activeView];
  const initialFilePanelStateRef = useRef<FilePanelState | null | undefined>(
    undefined
  );
  if (initialFilePanelStateRef.current === undefined) {
    initialFilePanelStateRef.current = initialViewedSessionRef.current
      ? readFilePanelState(viewedSessionScope, initialViewedSessionRef.current)
      : null;
  }
  const initialFilePanelState = initialFilePanelStateRef.current;
  const [sidebarPanel, setSidebarPanel] = useState<"sessions" | "task-files">(
    initialFilePanelState?.open ? "task-files" : "sessions"
  );
  const [filePanelExpandedPaths, setFilePanelExpandedPaths] = useState<
    string[]
  >(initialFilePanelState?.expandedPaths ?? []);
  const [pendingPreviewRestore, setPendingPreviewRestore] = useState<{
    sessionId: string;
    path: string;
  } | null>(
    initialViewedSessionRef.current &&
      initialFilePanelState?.selectedFilePath
      ? {
          sessionId: initialViewedSessionRef.current,
          path: initialFilePanelState.selectedFilePath,
        }
      : null
  );
  const appliedFilePanelRef = useRef(
    initialViewedSessionRef.current
      ? `${viewedSessionScope}:${initialViewedSessionRef.current}`
      : ""
  );
  const filePanelScopeRef = useRef(viewedSessionScope);
  filePanelScopeRef.current = viewedSessionScope;
  const filePanelSessionRef = useRef(initialViewedSessionRef.current ?? "");
  const persistFilePanelState = useCallback(
    (patch: Partial<FilePanelState>) => {
      updateFilePanelState(
        filePanelScopeRef.current,
        filePanelSessionRef.current,
        patch
      );
    },
    []
  );
  const handleTaskFileExpandedPathsChange = useCallback(
    (paths: string[]) => {
      setFilePanelExpandedPaths(paths);
      persistFilePanelState({ expandedPaths: paths });
    },
    [persistFilePanelState]
  );
  const [mobileSidebarOpen, setMobileSidebarOpen] = useState(false);
  // 桌面侧栏图标栏（P2）：双栏工作区时收成 64px 给内容让宽；
  // 偏好落 localStorage，移动抽屉永远展开、不读这个状态。
  const [sidebarCollapsed, setSidebarCollapsed] = useState<boolean>(() => {
    try {
      return window.localStorage.getItem("cute-sidebar-collapsed") === "1";
    } catch {
      return false;
    }
  });
  const toggleSidebarCollapsed = useCallback(() => {
    setSidebarCollapsed((previous) => {
      const next = !previous;
      try {
        window.localStorage.setItem("cute-sidebar-collapsed", next ? "1" : "0");
      } catch {
        // 隐私模式写不进也只影响下次恢复，不挡本次切换。
      }
      return next;
    });
  }, []);
  const [workspaceImmersive, setWorkspaceImmersive] = useState(false);
  const [workspaceTaskFiles, setWorkspaceTaskFiles] = useState<CHAT.TFile[]>([]);
  const workspaceTaskFilesRef = useRef(workspaceTaskFiles);
  workspaceTaskFilesRef.current = workspaceTaskFiles;
  const [selectedTaskFileKey, setSelectedTaskFileKey] = useState(
    initialFilePanelState?.selectedFilePath ?? ""
  );
  const [conversationDrafts, setConversationDrafts] = useState<
    Record<string, string>
  >(() => readConversationDrafts(viewedSessionScope));
  const draftStorageScopeRef = useRef(viewedSessionScope);
  /**
   * 击键隔离：输入框本地 question 即时显示，草稿落 Home 状态防抖 300ms。
   * 每击键直达 setConversationDrafts 会让 Home + ChatView 整页函数体逐键执行；
   * 防抖后连续输入期间 Home 零重渲染，停顿后只落一次。pending 捕获 sessionId，
   * 防抖窗内切会话也不会串话；clear / 外部回填走立即通道并取消对应 pending，
   * 避免已发送 / 已丢弃草稿被迟到的 flush 复活。
   */
  const pendingDraftRef = useRef<{ sessionId: string; draft: string } | null>(
    null
  );
  const pendingDraftTimerRef = useRef<number | null>(null);
  const cancelPendingDraft = useCallback((sessionId?: string) => {
    if (sessionId && pendingDraftRef.current?.sessionId !== sessionId) {
      return;
    }
    pendingDraftRef.current = null;
    if (pendingDraftTimerRef.current !== null) {
      window.clearTimeout(pendingDraftTimerRef.current);
      pendingDraftTimerRef.current = null;
    }
  }, []);
  const flushPendingDraft = useCallback(() => {
    const pending = pendingDraftRef.current;
    cancelPendingDraft();
    if (!pending) {
      return;
    }
    setConversationDrafts((previous) =>
      setConversationDraft(previous, pending.sessionId, pending.draft)
    );
  }, [cancelPendingDraft]);
  // 防抖窗内刷新 / 关页 / 卸载：直接落 sessionStorage，不等 state 与持久化 effect。
  useEffect(() => {
    const persistPendingDraft = () => {
      const pending = pendingDraftRef.current;
      if (!pending) {
        return;
      }
      const scope = draftStorageScopeRef.current;
      writeConversationDrafts(
        scope,
        setConversationDraft(
          readConversationDrafts(scope),
          pending.sessionId,
          pending.draft
        )
      );
    };
    window.addEventListener("pagehide", persistPendingDraft);
    return () => {
      window.removeEventListener("pagehide", persistPendingDraft);
      persistPendingDraft();
      cancelPendingDraft();
    };
  }, [cancelPendingDraft]);
  const [toolTaskFilesBySession, setToolTaskFilesBySession] = useState<
    Record<string, File[]>
  >({});
  type ChatViewApi = {
    openFile: (file: CHAT.TFile) => void;
  };
  const chatViewApiRef = useRef<ChatViewApi | null>(null);
  const [chatViewApiReady, setChatViewApiReady] = useState(false);
  // ChatView 已 memo：内联回调每次新建会击穿 memo，必须保持引用稳定。
  const handleRegisterChatViewApi = useCallback(
    (api: ChatViewApi | null) => {
      chatViewApiRef.current = api;
      setChatViewApiReady(Boolean(api));
    },
    []
  );
  const handleOpenTaskFiles = useCallback(() => {
    setWorkspaceImmersive(false);
    setSidebarPanel("task-files");
    persistFilePanelState({ open: true });
    setMobileSidebarOpen(true);
  }, [persistFilePanelState]);
  const [featuredEntryId, setFeaturedEntryId] = useState("");
  const [inputInfo, setInputInfo] = useState<CHAT.TInputInfo>(EMPTY_INPUT);
  /**
   * 首发 FLIP 的会话：欢迎页提交首条消息时记下，Chat 侧据此在短
   * 窗口内给底部输入框挂与欢迎页相同的 layoutId；窗口结束收回。
   */
  const [composerFlipSessionId, setComposerFlipSessionId] = useState<
    string | null
  >(null);
  // 已完成首发 FLIP 的会话：欢迎侧据此解除武装，只在首发窗口内挂
  // layoutId。窗口正常由 Chat 侧 onLayoutAnimationComplete 结束，
  // 定时器只兜底动画未触发（如无欢迎侧快照）的情况。
  const [completedComposerFlipSessionId, setCompletedComposerFlipSessionId] =
    useState<string | null>(null);
  const handleComposerFlipComplete = useCallback((sessionId: string) => {
    setCompletedComposerFlipSessionId(sessionId);
    setComposerFlipSessionId((previous) =>
      previous === sessionId ? null : previous
    );
  }, []);
  useEffect(() => {
    if (!composerFlipSessionId) {
      return;
    }
    const flipSessionId = composerFlipSessionId;
    const timer = window.setTimeout(() => {
      setCompletedComposerFlipSessionId(flipSessionId);
      setComposerFlipSessionId((previous) =>
        previous === flipSessionId ? null : previous
      );
    }, COMPOSER_FLIP_WINDOW_MS);
    return () => window.clearTimeout(timer);
  }, [composerFlipSessionId]);
  const [agentProfiles, setAgentProfiles] = useState<AgentProfileOption[]>([
    GENERAL_AGENT_PROFILE,
  ]);
  const [agentProfilesLoading, setAgentProfilesLoading] = useState(true);
  const [agentProfilesError, setAgentProfilesError] = useState<string | null>(
    null
  );
  const [suggestedPromptSelection, setSuggestedPromptSelection] =
    useState<PromptSelectionRequest | null>(null);
  const suggestedPromptRequestIdRef = useRef(0);
  const [product, setProduct] = useState(() => getProductByType(initialRef.current.productType));
  const [videoModalOpen, setVideoModalOpen] = useState<string>();
  const [agentTreeSession, setAgentTreeSession] = useState<ConversationSessionItem | null>(null);
  const [conversationBootstrapLoading, setConversationBootstrapLoading] =
    useState(false);
  /** 目标会话没有本地快照时，先用实色占位盖住旧会话，避免旧智能 UI 露帧。 */
  const [sessionSwitchPending, setSessionSwitchPending] = useState<string | null>(
    null
  );
  const [sessionTreeRevision, setSessionTreeRevision] = useState(0);
  /** 当前打开会话所属的渠道绑定；非空时启动 QQ 侧新轮次监听。 */
  const [activeChannelSession, setActiveChannelSession] = useState<{
    sessionId: string;
    bindingId: number;
  } | null>(null);
  const activeChannelSessionRef = useRef(activeChannelSession);
  activeChannelSessionRef.current = activeChannelSession;
  const sessionSelectionVersionRef = useRef(0);
  /**
   * 乐观选中：点击瞬间先动高亮，不等 bootstrap 回来才更新
   * selectedSessionId。旧链路高亮绑 currentConversation.sessionId，
   * 数据到达那一刻高亮弹簧与右侧大组件换会话渲染同帧启动，
   * 主线程被内容渲染堵住、弹簧跳帧。乐观态只管高亮，内容仍以
   * currentConversation 为准；内容追上后由 effect 清掉，失败回滚
   * 到点击前会话，快速连点由 sessionSelectionVersionRef 作废旧请求。
   */
  const [optimisticSelectedSessionId, setOptimisticSelectedSessionId] =
    useState<string | null>(null);
  const closeMobileSidebar = useCallback(() => {
    setMobileSidebarOpen(false);
  }, []);

  const mobileDrawerRef = useRef<HTMLDivElement | null>(null);
  useEffect(() => {
    if (!mobileSidebarOpen) {
      return;
    }
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    // 打开时焦点移入抽屉、关闭时归还打开前的元素（通常是汉堡按钮），
    // 键盘用户不会在抽屉关掉后把焦点丢回 body。
    const restoreFocus =
      document.activeElement instanceof HTMLElement
        ? document.activeElement
        : null;
    mobileDrawerRef.current?.focus({ preventScroll: true });
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setMobileSidebarOpen(false);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => {
      document.body.style.overflow = previousOverflow;
      window.removeEventListener("keydown", onKeyDown);
      if (restoreFocus && document.contains(restoreFocus)) {
        restoreFocus.focus({ preventScroll: true });
      }
    };
  }, [mobileSidebarOpen]);

  const [currentConversation, setCurrentConversation] =
    useState<CHAT.ConversationHistory>(() =>
      createConversation({
        productType: initialRef.current.productType,
        sessionId: initialViewedSessionRef.current || undefined,
      })
    );
  const currentConversationRef = useRef(currentConversation);
  currentConversationRef.current = currentConversation;
  filePanelSessionRef.current = currentConversation.sessionId;
  /**
   * 已提交会话的唯一真相源。
   *
   * 新建任务是草稿；用户选择历史会话或提交首条消息后，会话才成为已提交事实。
   * 不能用旧轮次列表推断：canonical 行投影与本地壳的到达时机不同，
   * 首条消息的 run 也可能先建 session 行、后建 run 行。
   */
  const [committedSessionId, setCommittedSessionId] = useState<string | null>(
    initialViewedSessionRef.current
  );
  const committedSessionIdRef = useRef(committedSessionId);
  committedSessionIdRef.current = committedSessionId;
  const markSessionCommitted = useCallback((sessionId: string | null) => {
    committedSessionIdRef.current = sessionId;
    setCommittedSessionId(sessionId);
  }, []);
  const currentSessionCommitted =
    Boolean(currentConversation.sessionId) &&
    committedSessionId === currentConversation.sessionId;
  // 内容追上乐观选中后清掉乐观态，高亮回归 currentConversation 单源；
  // 清除前后 selectedSessionId 同值，不产生视觉跳变。
  useEffect(() => {
    if (
      optimisticSelectedSessionId &&
      currentConversation.sessionId === optimisticSelectedSessionId
    ) {
      setOptimisticSelectedSessionId(null);
    }
  }, [currentConversation.sessionId, optimisticSelectedSessionId]);
  /**
   * 未提交草稿的唯一真相源。
   *
   * createNewChat 必须同步写这个 ref，不能只依赖 setState：用户点完“新建任务”
   * 立刻输入或发送时，下一次事件回调可能早于 React 重新渲染。
   */
  const clearSessionDraft = useCallback(
    (sessionId: string) => {
      if (!sessionId) {
        return;
      }
      cancelPendingDraft(sessionId);
      setConversationDrafts((previous) =>
        setConversationDraft(previous, sessionId, "")
      );
      setToolTaskFilesBySession((previous) =>
        setConversationPendingFiles(previous, sessionId, [])
      );
    },
    [cancelPendingDraft]
  );
  const draftRef = useRef<ConversationDraft | null>(
    initialViewedSessionRef.current
      ? null
      : createDraftForConversation(currentConversation)
  );
  useEffect(() => {
    const draft = draftRef.current;
    if (!draft || draft.sessionId === currentConversation.sessionId) {
      return;
    }
    // 切到已提交会话时，未发送草稿直接丢弃；草稿文本和附件不能跟着串到新会话。
    draftRef.current = null;
    clearSessionDraft(draft.sessionId);
  }, [clearSessionDraft, currentConversation.sessionId]);
  const currentCollaborationMode = normalizeCollaborationMode(
    currentConversation.collaborationMode
  );
  const selectedAgentProfile = useMemo(
    () =>
      agentProfiles.find(
        (agent) => agent.agentKey === currentConversation.mainAgentKey
      ) ||
      agentProfiles[0] ||
      GENERAL_AGENT_PROFILE,
    [agentProfiles, currentConversation.mainAgentKey]
  );
  const loadAgentProfiles = useCallback(async () => {
    setAgentProfilesLoading(true);
    setAgentProfilesError(null);
    try {
      const records = await catalogApi.listSubAgents();
      const configured = (Array.isArray(records) ? records : [])
        .filter(
          (record) =>
            Boolean(record?.agentKey) &&
            (record.status ?? 1) === 1 &&
            record.agentKey !== GENERAL_AGENT_PROFILE.agentKey
        )
        .map((record) => ({
          agentKey: record.agentKey,
          displayName: record.displayName?.trim() || record.agentKey,
          whenToUse: record.whenToUse,
        }));
      setAgentProfiles([GENERAL_AGENT_PROFILE, ...configured]);
    } catch (error) {
      console.error("加载 Agent 目录失败", error);
      setAgentProfiles([GENERAL_AGENT_PROFILE]);
      setAgentProfilesError(
        error instanceof Error ? error.message : "Agent 目录加载失败"
      );
    } finally {
      setAgentProfilesLoading(false);
    }
  }, []);
  useEffect(() => {
    void loadAgentProfiles();
  }, [loadAgentProfiles]);
  const currentInputDraft = getConversationDraft(
    conversationDrafts,
    currentConversation.sessionId
  );
  const updateCurrentInputDraft = useCallback(
    (draft: string) => {
      const sessionId =
        draftRef.current?.sessionId || currentConversationRef.current.sessionId;
      if (!sessionId) {
        return;
      }
      pendingDraftRef.current = { sessionId, draft };
      if (pendingDraftTimerRef.current !== null) {
        window.clearTimeout(pendingDraftTimerRef.current);
      }
      pendingDraftTimerRef.current = window.setTimeout(
        flushPendingDraft,
        300
      );
    },
    [flushPendingDraft]
  );
  /** 外部回填（推荐问题）须立即进输入框并触发选区，不能等防抖。 */
  const applyExternalInputDraft = useCallback(
    (draft: string) => {
      const sessionId =
        draftRef.current?.sessionId || currentConversationRef.current.sessionId;
      if (!sessionId) {
        return;
      }
      cancelPendingDraft(sessionId);
      setConversationDrafts((previous) =>
        setConversationDraft(previous, sessionId, draft)
      );
    },
    [cancelPendingDraft]
  );
  const {
    syncSessionWorkspaceFiles,
    clearSessionWorkspaceFiles,
    visibleSessionWorkspaceFiles,
    visibleSessionWorkspaceFilesLoaded,
    ensureCurrentSessionWorkspaceFiles,
  } = useSessionWorkspaceFiles({
    currentSessionId: currentConversation.sessionId,
    hasContent: currentSessionCommitted || hasConversationContent(currentConversation),
  });
  useEffect(() => {
    const sessionId = currentConversation.sessionId;
    if (!sessionId || isSubAgentSessionId(sessionId)) {
      return;
    }
    // 切换会话是异步的：committed 先指向目标会话，currentConversation 后追上。
    // 两者不一致时写指针会把刚选中的子会话覆盖回旧会话。
    if (committedSessionId && committedSessionId !== sessionId) {
      return;
    }
    // 已提交会话就是“当前查看会话”；空草稿不能写入可恢复指针。
    if (currentSessionCommitted || hasConversationContent(currentConversation)) {
      writeViewedSessionId(viewedSessionScope, sessionId);
    }
  }, [committedSessionId, currentConversation, currentSessionCommitted, viewedSessionScope]);

  const currentConversationHasContent =
    currentSessionCommitted || hasConversationContent(currentConversation);

  // 文件面板按会话恢复：刷新首帧已同步读存档，这里管切会话与账号
  // scope 就绪后的应用。只在会话（或 scope）变化时应用一次，用户
  // 手动开关面板不会被 effect 覆盖；离开 chat 视图后回来重新应用。
  useEffect(() => {
    if (activeView !== "chat") {
      appliedFilePanelRef.current = "";
      return;
    }
    const sessionId = currentConversation.sessionId;
    if (!sessionId || isSubAgentSessionId(sessionId)) {
      return;
    }
    if (committedSessionId && committedSessionId !== sessionId) {
      return;
    }
    const applyKey = `${viewedSessionScope}:${sessionId}`;
    if (appliedFilePanelRef.current === applyKey) {
      return;
    }
    appliedFilePanelRef.current = applyKey;
    const stored = readFilePanelState(viewedSessionScope, sessionId);
    setSidebarPanel(stored.open ? "task-files" : "sessions");
    setFilePanelExpandedPaths(stored.expandedPaths);
    setSelectedTaskFileKey(stored.selectedFilePath);
    setPendingPreviewRestore(
      stored.selectedFilePath
        ? { sessionId, path: stored.selectedFilePath }
        : null
    );
  }, [
    activeView,
    committedSessionId,
    currentConversation.sessionId,
    viewedSessionScope,
  ]);

  // 预览恢复只存 homePath：按路径在会话产物里命中，或 stat 一次拿
  // 新票再打开；文件已删 / stat 失败只放弃本次恢复，不清存档。
  useEffect(() => {
    const pending = pendingPreviewRestore;
    if (!pending || pending.sessionId !== currentConversation.sessionId) {
      return;
    }
    const api = chatViewApiRef.current;
    if (!api) {
      return;
    }
    let cancelled = false;
    void (async () => {
      const file = await resolveWorkspaceFileByPathWithStat(
        workspaceTaskFilesRef.current,
        pending.path,
        (homePath) =>
          agentWorkspaceApi
            .statFile(pending.sessionId, homePath)
            .catch(() => null)
      );
      if (cancelled) {
        return;
      }
      setPendingPreviewRestore((current) =>
        current === pending ? null : current
      );
      if (file) {
        api.openFile(file);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [chatViewApiReady, currentConversation.sessionId, pendingPreviewRestore]);

  const displayedRecentSessions = useMemo(
    () =>
      mergeRecentSessions(
        recentSessions,
        localRecentConversations
          .filter((conversation) => !isConversationDraftEmpty(conversation))
          .map(toRecentSessionItem)
          .filter((item): item is ConversationSessionItem => Boolean(item))
      ),
    [localRecentConversations, recentSessions]
  );

  // 对话插槽常驻保活（批次 D）：欢迎/对话的二选一不再看 activeView，
  // 切去工作区视图时对话树不卸载、不翻回欢迎页，滚动与流状态保留；
  // canRenderChatView 只管对话页激活时的外层装饰（Agent 选择器等）。
  const hasChatViewContent =
    currentSessionCommitted ||
    hasConversationContent(currentConversation) ||
    inputInfo.message.length > 0;
  const canRenderChatView = activeView === "chat" && hasChatViewContent;
  // 欢迎页外层滚动容器在切去工作区时 overflow 变 hidden，scrollTop
  // 可能被钳掉；离开时记下、回来恢复（批次 D 保滚动）。
  const contentScrollRef = useRef<HTMLDivElement>(null);
  const welcomeScrollTopRef = useRef(0);
  const welcomeActive = activeView === "chat" && !hasChatViewContent;
  useEffect(() => {
    if (welcomeActive && contentScrollRef.current) {
      contentScrollRef.current.scrollTop = welcomeScrollTopRef.current;
    }
  }, [welcomeActive]);
  const { reduce: reduceMotion } = useMotionConfig();
  const composerFlipLayoutId = resolveComposerFlipLayoutId(
    composerFlipSessionId,
    currentConversation.sessionId,
    reduceMotion
  );
  /**
   * 欢迎页 ↔ 对话页的整屏切换：真交叉淡入 + 输入框 Shared Layout。
   *
   * 两视图绝对定位叠层共存 180ms：标题/推荐淡出、消息淡入的同时，
   * 同 sessionId 的输入框靠 layoutId 从居中平滑沉到对话页底部，
   * 空间连续。退场树由 PresenceInert 立刻 inert，旧输入框收不到
   * 键盘、不会把消息提交到旧会话；欢迎页滚动在 WelcomeView 内部，
   * 叠层不打断滚动高度。进出都压在 180ms 一档，高频切换不拖沓，
   * 输入框的弹簧行程可以略长于整屏淡入。
   * 首发时对话页只淡入不带 y 位移，避免祖先 transform 让 FLIP
   * 落点发飘；打开历史会话仍保留原来的淡入上浮。
   */
  const viewMotion = reduceMotion
    ? {
        initial: { opacity: 0 },
        animate: { opacity: 1 },
        exit: {
          opacity: 0,
          transition: { duration: DURATION.reduced, ease: EASE_OUT },
        },
        transition: { duration: DURATION.reduced, ease: EASE_OUT },
      }
    : {
        initial: { opacity: 0, y: 6 },
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 0, transition: DURATION_QUICK },
        transition: DURATION_QUICK,
      };
  const chatViewMotion =
    !reduceMotion && composerFlipLayoutId
      ? {
          initial: { opacity: 0 },
          animate: { opacity: 1 },
          exit: { opacity: 0, transition: DURATION_QUICK },
          transition: DURATION_QUICK,
        }
      : viewMotion;

  // 欢迎态 chat 是唯一需要外层滚动的视图，其余视图（含机器人/复盘）
  // 都由页面内部滚动，避免枚举漏项造成双滚动。
  const contentContainerClassName =
    activeView === "chat" && !canRenderChatView
      ? "relative min-h-0 flex-1 overflow-auto"
      : "relative min-h-0 flex-1 overflow-hidden";

  useEffect(() => {
    // Session data loads after the app has completed its silent cookie refresh.
    let disposed = false;
    setConversationBootstrapLoading(true);

    refreshRecentSessions(true)
      .then((sessions) => {
        if (disposed) {
          return;
        }

        const restoreReason = restoreReasonRef.current;
        const viewedSessionId = readViewedSessionId(viewedSessionScope);
        return resolveInitialSession({
          recentSessions: sessions,
          // 只恢复“用户正在看的会话”；是否仍有活动 run 由续流层自己判断。
          // 冷启动不读取任何指针，直接进入新建任务。
          storedSessionId:
            restoreReason === "reload" ? viewedSessionId : null,
          allowRemoteLookup: restoreReason === "reload",
          restoreReason,
          loadSessionDetail: (sessionId) =>
            conversationHistoryApi.getSessionDetail(sessionId, {
              limit: SESSION_HISTORY_PAGE_SIZE,
            }),
        }).then(({ sessionId: initialSessionId }) => {
          if (disposed) {
            return;
          }

          if (!initialSessionId) {
            // 冷启动同样清掉旧指针，避免用户“进入新建任务后按 F5”
            // 又被带回上一次旧会话。
            clearViewedSessionId(viewedSessionScope);
            markSessionCommitted(null);
            setCurrentConversation(
              createConversation({productType: initialRef.current.productType,})
            );
            return;
          }
          writeViewedSessionId(viewedSessionScope, initialSessionId);
          markSessionCommitted(initialSessionId);
          const initialSession = sessions.find(
            (item) => item.sessionId === initialSessionId
          );
          setActiveChannelSession(
            initialSession?.bindingId
              ? {
                  sessionId: initialSessionId,
                  bindingId: initialSession.bindingId,
                }
              : null
          );

          return conversationHistoryApi
            .getSessionBootstrap(initialSessionId, {
              limit: SESSION_HISTORY_PAGE_SIZE,
              includeFiles: false,
            })
            .then(async (bootstrap) => {
              noteContextResume(
                initialSessionId,
                bootstrap?.contextResume?.lastEventSeq
              );
              const detail = bootstrap?.detail;
              if (disposed || !isRestorableSessionDetail(detail)) {
                if (!disposed) {
                  clearSessionDraft(initialSessionId);
                  clearViewedSessionId(viewedSessionScope);
                  markSessionCommitted(null);
                  setCurrentConversation(
                    createConversation({
                      productType: initialRef.current.productType,
                    })
                  );
                }
                return;
              }
              const withSessionTasks = {
                ...toConversationHistory(detail),
                sessionTasks: bootstrap.sessionTasks ?? null,
              };
              if (disposed) {
                return;
              }
              setCurrentConversation(withSessionTasks);
              upsertLocalRecentSession(withSessionTasks);
              applySessionHitlPending(initialSessionId, {
                askUser: bootstrap.askUser || [],
                desktopControl: bootstrap.desktopControl || [],
                planApproval: bootstrap.planApproval || [],
              });
            })
            .catch((error) => {
              console.error("加载默认会话详情失败", error);
              if (disposed) {
                return;
              }
              clearSessionDraft(initialSessionId);
              clearViewedSessionId(viewedSessionScope);
              markSessionCommitted(null);
              setCurrentConversation(
                createConversation({productType: initialRef.current.productType,})
              );
            });
        });
      })
      .catch((error) => {
        console.error("恢复默认会话状态失败", error);
        if (!disposed) {
          clearViewedSessionId(viewedSessionScope);
          markSessionCommitted(null);
          setCurrentConversation(
            createConversation({productType: initialRef.current.productType,})
          );
        }
      })
      .finally(() => {
        if (!disposed) {
          conversationBootstrapResolvedRef.current = true;
          setConversationBootstrapLoading(false);
        }
      });

    return () => {
      disposed = true;
    };
  }, [
    clearSessionDraft,
    refreshRecentSessions,
    markSessionCommitted,
    upsertLocalRecentSession,
    viewedSessionScope,
  ]);

  useEffect(() => {
    const matched = getProductByType(currentConversation.productType);
    setProduct((prev) => (prev.type === matched.type ? prev : matched));
  }, [currentConversation.productType]);

  const resetInput = useCallback(() => {
    setInputInfo({ ...EMPTY_INPUT });
    setSuggestedPromptSelection(null);
  }, []);

  useEffect(() => {
    resetInput();
  }, [resetInput]);

  useEffect(() => {
    if (auth.status === "initializing") {
      return;
    }
    if (draftStorageScopeRef.current !== viewedSessionScope) {
      draftStorageScopeRef.current = viewedSessionScope;
      cancelPendingDraft();
      setConversationDrafts(readConversationDrafts(viewedSessionScope));
      setToolTaskFilesBySession({});
      draftRef.current = null;
      resetInput();
      return;
    }
    writeConversationDrafts(viewedSessionScope, conversationDrafts);
  }, [
    auth.status,
    cancelPendingDraft,
    conversationDrafts,
    resetInput,
    viewedSessionScope,
  ]);

  const createNewChat = useCallback(
    (override?: Partial<CHAT.ConversationHistory>) => {
      flushPendingDraft();
      sessionSelectionVersionRef.current += 1;
      setOptimisticSelectedSessionId(null);
      clearViewedSessionId(viewedSessionScope);
      markSessionCommitted(null);
      // 创建新会话同时清空输入、任务文件和视图壳状态；override 只用于恢复
      // 已存在的 session 元数据，默认路径始终生成新的 sessionId。
      const nextSessionId = override?.sessionId || createSessionId();
      const nextProductType = override?.productType || product.type;
      setSessionSwitchPending(null);
      setActiveView("chat");
      setActiveChannelSession(null);
      const nextConversation = createConversation({
        sessionId: nextSessionId,
        productType: nextProductType,
        collaborationMode: override?.collaborationMode ?? "normal",
        mainAgentKey:
          override?.mainAgentKey ??
          GENERAL_AGENT_PROFILE.agentKey,
        mainAgentDisplayName:
          override?.mainAgentDisplayName ??
          GENERAL_AGENT_PROFILE.displayName,
        ...override,
      });
      const previousDraft = draftRef.current;
      if (previousDraft && previousDraft.sessionId !== nextSessionId) {
        // 再次新建时旧草稿直接丢弃，连同未发送文本和附件一起清理。
        clearSessionDraft(previousDraft.sessionId);
      }
      draftRef.current = createDraftForConversation(nextConversation);
      setCurrentConversation(nextConversation);
      setWorkspaceTaskFiles([]);
      setSelectedTaskFileKey("");
      clearSessionWorkspaceFiles(nextSessionId);
      setSidebarPanel("sessions");
      setToolTaskFilesBySession({});
      resetInput();
    },
    [
      clearSessionDraft,
      clearSessionWorkspaceFiles,
      flushPendingDraft,
      markSessionCommitted,
      product.type,
      resetInput,
      setActiveView,
      viewedSessionScope,
    ]
  );

  const updateCurrentConversationMeta = useCallback(
    (meta: Partial<CHAT.ConversationHistory>) => {
      setCurrentConversation((prev) => ({
        ...prev,
        ...meta,
        updatedAt: Date.now(),
      }));
    },
    []
  );

  /**
   * ChatView 回写会话快照（流式状态、标题等）。
   *
   * 只刷新本地最近列表缓存与当前视图：后台会话的更新不能把界面切走。
   */
  const handleConversationChange = useCallback(
    (conversationId: string, nextConversation: CHAT.ConversationHistory) => {
      const nextState = {
        ...nextConversation,
        updatedAt: Date.now(),
      };
      upsertLocalRecentSession(nextState);
      if (nextState.sessionId && nextState.status) {
        publishSessionStatusChanged(nextState.sessionId, nextState.status);
      }
      setCurrentConversation((prev) =>
        prev.id === conversationId ? nextState : prev
      );
    },
    [upsertLocalRecentSession]
  );

  useEffect(() => {
    if (currentCollaborationMode === "cluster") {
      return;
    }
    const agentKey = currentConversation.mainAgentKey?.trim();
    if (!agentKey) {
      return;
    }
    const profile = agentProfiles.find((agent) => agent.agentKey === agentKey);
    if (!profile) {
      return;
    }
    setCurrentConversation((prev) => {
      if (
        prev.mainAgentKey !== agentKey ||
        prev.mainAgentDisplayName === profile.displayName
      ) {
        return prev;
      }
      return { ...prev, mainAgentDisplayName: profile.displayName };
    });
  }, [
    agentProfiles,
    currentCollaborationMode,
    currentConversation.mainAgentKey,
    currentConversation.mainAgentDisplayName,
  ]);

  const onInputConsumed = useCallback(() => {
    resetInput();
  }, [resetInput]);

  const handleSelectRecentSession = useCallback(
    (session: ConversationSessionItem) => {
      flushPendingDraft();
      const selectionVersion = ++sessionSelectionVersionRef.current;
      // 点击前快照：失败时整套回滚（内容/已提交/渠道绑定/高亮），
      // 不留「高亮在旧会话、内容是目标空壳」的错位。快速连点时
      // currentConversation 仍是最初会话，快照天然指向它。
      const previousConversation = currentConversationRef.current;
      const previousCommittedSessionId = committedSessionIdRef.current;
      const previousChannelSession = activeChannelSessionRef.current;
      const isCurrentSelection = () =>
        selectionVersion === sessionSelectionVersionRef.current;
      // 乐观选中先行：高亮弹簧立刻启动，bootstrap 期间右侧旧内容
      // 由 sessionSwitchPending 实色遮罩盖住，不露帧。
      setOptimisticSelectedSessionId(session.sessionId);
      writeViewedSessionId(viewedSessionScope, session.sessionId);
      markSessionCommitted(session.sessionId);
      setWorkspaceTaskFiles([]);
      setSelectedTaskFileKey("");
      setActiveView("chat");
      setActiveChannelSession(
        session.bindingId
          ? { sessionId: session.sessionId, bindingId: session.bindingId }
          : null
      );

      const rollbackSelection = () => {
        if (!isCurrentSelection()) {
          return;
        }
        setOptimisticSelectedSessionId(null);
        if (
          previousConversation.sessionId &&
          previousConversation.sessionId !== session.sessionId
        ) {
          markSessionCommitted(previousCommittedSessionId);
          setActiveChannelSession(previousChannelSession);
          if (previousCommittedSessionId) {
            writeViewedSessionId(
              viewedSessionScope,
              previousCommittedSessionId
            );
          } else {
            clearViewedSessionId(viewedSessionScope);
          }
          setCurrentConversation(previousConversation);
          return;
        }
        clearSessionDraft(session.sessionId);
        clearViewedSessionId(viewedSessionScope);
        markSessionCommitted(null);
        setCurrentConversation(
          createConversation({
            sessionId: session.sessionId,
            title: session.title,
            chatTitle: session.title,
          })
        );
      };

      const localConversation = localRecentConversationsRef.current.find(
        (item) => item.sessionId === session.sessionId
      );
      if (localConversation && isConversationDraftEmpty(localConversation)) {
        setCurrentConversation(localConversation);
        setSessionSwitchPending(null);
        resetInput();
        return;
      }
      setSessionSwitchPending(session.sessionId);
      let contentSettledInTransition = false;

      conversationHistoryApi
        .getSessionBootstrap(session.sessionId, {
          limit: SESSION_HISTORY_PAGE_SIZE,
          includeFiles: false,
        })
        .then((bootstrap) => {
          noteContextResume(
            session.sessionId,
            bootstrap?.contextResume?.lastEventSeq
          );
          if (!isCurrentSelection()) {
            return;
          }
          const detail = bootstrap?.detail;
          if (!isRestorableSessionDetail(detail)) {
            if (localConversation) {
              // 本地快照可打开：内容让步渲染，高亮已在目标行。
              contentSettledInTransition = true;
              startTransition(() => {
                setCurrentConversation((previous) =>
                  isCurrentSelection() ? localConversation : previous
                );
                setSessionSwitchPending((previous) =>
                  isCurrentSelection() ? null : previous
                );
              });
            } else {
              rollbackSelection();
            }
            return;
          }
          const nextConversation = {
            ...toConversationHistory(detail),
            sessionTasks: bootstrap.sessionTasks ?? null,
          };
          // 内容渲染让步：换会话的大组件渲染标为 transition，
          // React 可中断/让出主线程给高亮弹簧的 rAF，不再同帧堵死。
          // 函数式更新在重放时复查版本：连点后旧 transition 即使
          // 晚提交也不会把界面切回旧目标。遮罩随 transition 一起
          // 落地才撤，不提前露出半渲染内容。
          contentSettledInTransition = true;
          startTransition(() => {
            setCurrentConversation((previous) =>
              isCurrentSelection() ? nextConversation : previous
            );
            setSessionSwitchPending((previous) =>
              isCurrentSelection() ? null : previous
            );
          });
          upsertLocalRecentSession(nextConversation);
          applySessionHitlPending(session.sessionId, {
            askUser: bootstrap.askUser || [],
            desktopControl: bootstrap.desktopControl || [],
            planApproval: bootstrap.planApproval || [],
          });
          resetInput();
          resyncSessionConnection(session.sessionId);
        })
        .catch((error) => {
          if (!isCurrentSelection()) {
            return;
          }
          if (localConversation) {
            contentSettledInTransition = true;
            startTransition(() => {
              setCurrentConversation((previous) =>
                isCurrentSelection() ? localConversation : previous
              );
              setSessionSwitchPending((previous) =>
                isCurrentSelection() ? null : previous
              );
            });
            return;
          }
          rollbackSelection();
          console.error("加载历史会话详情失败", error);
        })
        .finally(() => {
          // 成功路径的遮罩随 transition 落地才撤（finally 先于
          // transition 提交，提前撤会露出旧内容）；只有回滚路径
          // 在这里撤遮罩。版本复查防连点误撤新目标的遮罩。
          if (isCurrentSelection() && !contentSettledInTransition) {
            setSessionSwitchPending((previous) =>
              previous === session.sessionId ? null : previous
            );
          }
        });
    },
    [
      clearSessionDraft,
      flushPendingDraft,
      markSessionCommitted,
      resetInput,
      setActiveView,
      upsertLocalRecentSession,
      viewedSessionScope,
    ]
  );

  const applyRemoteSessionTitle = useCallback(
    (sessionId: string, title: string, titleSource: SessionTitleSource) => {
      setCurrentConversation((previous) => {
        if (previous.sessionId !== sessionId) {
          return previous;
        }
        const adoption = resolveTitleAdoption(
          previous.title,
          previous.titleSource,
          title,
          titleSource
        );
        if (!adoption.adopt) {
          return previous;
        }
        return {
          ...previous,
          title: adoption.title,
          titleSource: adoption.titleSource,
          chatTitle: adoption.title,
        };
      });
    },
    []
  );

  const handleSessionTitleChanged = useCallback(
    (sessionId: string, title: string, titleSource: SessionTitleSource) => {
      applyRemoteSessionTitle(sessionId, title, titleSource);
      setSessionTreeRevision((revision) => revision + 1);
      // 侧栏列表由服务端权威数据重建；标题在首轮结束后才到达时必须主动同步一次。
      void refreshRecentSessions(true);
    },
    [applyRemoteSessionTitle, refreshRecentSessions]
  );

  const handleRenameSession = useCallback(
    async (sessionId: string, title: string) => {
      // 乐观更新：本地缓存 / recent 列表 / 当前会话三处先上新标题（custom
      // 最高优先级，refresh 带回的旧标题盖不掉），失败整体回滚再抛给侧栏提示。
      const previousLocal = localRecentConversationsRef.current.find(
        (item) => item.sessionId === sessionId
      );
      const previousRecent = recentSessions.find(
        (item) => item.sessionId === sessionId
      );
      const previousCurrent =
        currentConversationRef.current.sessionId === sessionId
          ? currentConversationRef.current
          : null;
      const applyTitle = (
        nextTitle: string,
        titleSource: SessionTitleSource
      ) => {
        if (previousLocal) {
          const nextLocal = localRecentConversationsRef.current.map((item) =>
            item.sessionId === sessionId
              ? { ...item, title: nextTitle, titleSource, chatTitle: nextTitle }
              : item
          );
          localRecentConversationsRef.current = nextLocal;
          setLocalRecentConversations(nextLocal);
        }
        patchRecentSessionTitle(sessionId, nextTitle, titleSource);
        setCurrentConversation((previous) =>
          previous.sessionId === sessionId
            ? {
                ...previous,
                title: nextTitle,
                titleSource,
                chatTitle: nextTitle,
              }
            : previous
        );
      };
      applyTitle(title, "custom");
      try {
        const result = await conversationHistoryApi.renameSession(
          sessionId,
          title
        );
        applyTitle(result.title, result.titleSource);
        setSessionTreeRevision((revision) => revision + 1);
        await refreshRecentSessions(true);
      } catch (error) {
        const rollbackTitle =
          previousLocal?.title ||
          previousRecent?.title ||
          previousCurrent?.title ||
          title;
        const rollbackSource =
          previousLocal?.titleSource ||
          previousRecent?.titleSource ||
          previousCurrent?.titleSource ||
          "default";
        applyTitle(rollbackTitle, rollbackSource);
        throw error;
      }
    },
    [patchRecentSessionTitle, recentSessions, refreshRecentSessions]
  );

  const handlePinSession = useCallback(
    async (session: ConversationSessionItem) => {
      const nextPinned = !session.pinnedAt;
      const previousPinnedAt = session.pinnedAt ?? null;
      // 乐观更新：先本地重排到置顶段/移出，失败回滚并说明。
      patchSessionPinned(
        session.sessionId,
        nextPinned ? new Date().toISOString() : null
      );
      // 即时反馈：行立刻重排、原位置消失，用户需要确认动作生效。
      // 同会话连点置顶/取消共用 id 合并成最新一条，不堆叠。
      const pinToastId = `pin:${session.sessionId}`;
      toastSuccessOnce(pinToastId, nextPinned ? "已置顶" : "已取消置顶");
      try {
        const result = await conversationHistoryApi.pinSession(
          session.sessionId,
          nextPinned
        );
        patchSessionPinned(session.sessionId, result.pinnedAt);
      } catch (error) {
        patchSessionPinned(session.sessionId, previousPinnedAt);
        // 失败撤掉刚才的成功提示，只留带重试的错误一条。
        toast.dismiss(pinToastId);
        toastErrorWithRetry(
          error instanceof Error
            ? error.message
            : nextPinned
              ? "置顶失败，请稍后重试"
              : "取消置顶失败，请稍后重试",
          () => void handlePinSession(session)
        );
      }
    },
    [patchSessionPinned]
  );

  const handleDeleteSession = useCallback(
    (session: ConversationSessionItem) => {
      // 删除去 confirm 只留撤销：本地先移除，5s 内可撤销，窗口结束才真删。
      const restoreRecent = removeSessionLocally(session.sessionId);
      const previousLocal = localRecentConversationsRef.current;
      const nextLocal = previousLocal.filter(
        (item) => item.sessionId !== session.sessionId
      );
      localRecentConversationsRef.current = nextLocal;
      setLocalRecentConversations(nextLocal);
      const wasCurrent =
        currentConversationRef.current.sessionId === session.sessionId;
      if (wasCurrent) {
        createNewChat();
      }
      const restoreAll = () => {
        restoreRecent();
        localRecentConversationsRef.current = previousLocal;
        setLocalRecentConversations(previousLocal);
      };
      // 撤销窗口内不发删除请求：点撤销即无事发生；窗口结束才真正软删，
      // 失败则整体恢复并报错，不让列表与服务端悄悄不一致。
      let undone = false;
      const timer = setTimeout(() => {
        if (undone) return;
        conversationHistoryApi
          .deleteSession(session.sessionId)
          .then(() => {
            setSessionTreeRevision((revision) => revision + 1);
          })
          .catch((error) => {
            restoreAll();
            toastErrorWithRetry(
              error instanceof Error ? error.message : "删除失败，已恢复该会话",
              () => handleDeleteSession(session)
            );
          });
      }, 5000);
      toastDeletedWithUndo("会话已删除", () => {
        undone = true;
        clearTimeout(timer);
        restoreAll();
      });
    },
    [createNewChat, removeSessionLocally]
  );

  const handleTurnSettled = useCallback(() => {
    // 子 Agent 会先落库、再结束父轮；父轮收口后刷新一次列表与已展开的树，
    // 侧栏才能立即拿到新的 subSessionCount 和子会话行。
    void refreshRecentSessions(true).then((sessions) => {
      if (!Array.isArray(sessions) || sessions.length === 0) {
        return;
      }
      const sessionId = currentConversationRef.current.sessionId;
      const matched = sessions.find((item) => item.sessionId === sessionId);
      if (!matched) {
        return;
      }
      applyRemoteSessionTitle(
        sessionId,
        matched.title,
        matched.titleSource ?? "default"
      );
    });
    setSessionTreeRevision((revision) => revision + 1);
  }, [applyRemoteSessionTitle, refreshRecentSessions]);

  /** QQ 侧新起一轮时，刷新会话元数据并让 canonical 连接重新取快照。 */
  const refreshActiveSessionForExternalRun = useCallback(async () => {
    const sessionId = currentConversationRef.current.sessionId;
    if (!sessionId) {
      return;
    }
    try {
      const bootstrap = await conversationHistoryApi.getSessionBootstrap(sessionId, {
        limit: SESSION_HISTORY_PAGE_SIZE,
        includeFiles: false,
      });
      noteContextResume(sessionId, bootstrap?.contextResume?.lastEventSeq);
      const detail = bootstrap?.detail;
      if (!detail || (detail.runs?.length ?? 0) === 0) {
        return;
      }
      const previous = currentConversationRef.current;
      if (previous.sessionId !== sessionId) {
        return;
      }
      const nextConversation: CHAT.ConversationHistory = {
        ...mergeConversationHistoryMetadata(previous, detail),
        sessionTasks: bootstrap.sessionTasks ?? previous.sessionTasks ?? null,
      };
      setCurrentConversation(nextConversation);
      upsertLocalRecentSession(nextConversation);
      applySessionHitlPending(sessionId, {
          askUser: bootstrap.askUser || [],
          desktopControl: bootstrap.desktopControl || [],
          planApproval: bootstrap.planApproval || [],
      });
      resyncSessionConnection(sessionId);
    } catch (error) {
      console.error("刷新渠道会话失败", error);
    }
  }, [upsertLocalRecentSession]);

  useChannelSessionWatcher({
    sessionId: currentConversation.sessionId,
    bindingId: resolveChannelWatcherBindingId(
      activeChannelSession,
      activeView,
      currentConversation.sessionId
    ),
    onRunDetected: () => {
      void refreshActiveSessionForExternalRun();
    },
  });

  useEffect(() => {
    if (
      conversationBootstrapLoading ||
      !conversationBootstrapResolvedRef.current
    ) {
      return;
    }
    setSessionId(currentConversation.sessionId);
  }, [conversationBootstrapLoading, currentConversation.sessionId]);

  const changeInputInfo = useCallback(
    (info: CHAT.TInputInfo) => {
      const nextMeta = deriveConversationMetaFromInput(info, { productType: product.type });
      const target: ConversationTarget = {
        ...resolveConversationTarget(
          draftRef.current,
          currentConversationRef.current
        ),
        productType: nextMeta.productType,
        collaborationMode: nextMeta.collaborationMode,
        mainAgentKey: nextMeta.mainAgentKey,
      };

      // 首发 FLIP：与下面的已提交/inputInfo 同批 setState，ChatView
      // 首帧挂载时底部输入框就带上与欢迎页相同的 layoutId。
      setComposerFlipSessionId(target.sessionId || null);
      updateCurrentConversationMeta(nextMeta);
      setToolTaskFilesBySession((previous) =>
        setConversationPendingFiles(previous, target.sessionId, [])
      );
      // 首条消息开始发送，草稿即提升为已提交会话；后续重试沿用同一 sessionId。
      if (draftRef.current?.sessionId === target.sessionId) {
        draftRef.current = null;
      }
      if (target.sessionId && !isSubAgentSessionId(target.sessionId)) {
        // 提交即代表会话已成立；不能等 ACK 或 canonical 快照，否则刷新会丢掉恢复指针。
        markSessionCommitted(target.sessionId);
        writeViewedSessionId(viewedSessionScope, target.sessionId);
        const nextConversation: CHAT.ConversationHistory = {
          ...currentConversationRef.current,
          ...nextMeta,
          sessionId: target.sessionId,
          latestQueryText: info.message,
          status: "RUNNING",
          runCount: Math.max(1, currentConversationRef.current.runCount ?? 0),
          updatedAt: Date.now(),
        };
        setCurrentConversation(nextConversation);
        upsertLocalRecentSession(nextConversation);
      }

      setInputInfo({
        ...info,
        target,
        collaborationMode: nextMeta.collaborationMode,
        agentKey: nextMeta.mainAgentKey,
      });
    },
    [
      markSessionCommitted,
      product.type,
      updateCurrentConversationMeta,
      upsertLocalRecentSession,
      viewedSessionScope,
    ]
  );

  const handleAgentProfileChange = useCallback(
    (agentKey: string) => {
      if (currentConversationHasContent) {
        toast.warning("当前会话已开始，请新建会话后再切换智能体");
        return;
      }
      if (currentCollaborationMode === "cluster") {
        return;
      }
      const hit = agentProfiles.find((agent) => agent.agentKey === agentKey);
      updateCurrentConversationMeta({
        mainAgentKey: agentKey,
        mainAgentDisplayName: hit?.displayName || agentKey,
      });
    },
    [
      agentProfiles,
      currentCollaborationMode,
      currentConversationHasContent,
      updateCurrentConversationMeta,
    ]
  );

  const handleCollaborationModeChange = useCallback(
    (mode: CollaborationMode) => {
      if (currentConversationHasContent) {
        toast.warning("当前会话已绑定协作模式，请新建会话后再切换");
        return;
      }
      updateCurrentConversationMeta({
        collaborationMode: mode,
        mainAgentKey:
          mode === "cluster" ? null : selectedAgentProfile.agentKey,
        mainAgentDisplayName:
          mode === "cluster" ? "协调者" : selectedAgentProfile.displayName,
      });
    },
    [
      currentConversationHasContent,
      selectedAgentProfile,
      updateCurrentConversationMeta,
    ]
  );

  const toSendMessage = useCallback(
    (query: SuggestedQuestion) => {
      const draft = buildSuggestedPromptDraft(query);
      applyExternalInputDraft(draft.text);
      setSuggestedPromptSelection({
        ...draft,
        requestId: ++suggestedPromptRequestIdRef.current,
      });

      // 推荐任务只改变当前会话的模式，不写入 inputInfo；inputInfo 只能由
      // 输入框真正提交时产生，否则 Home 会立即切到 ChatView 并自动发送。
      updateCurrentConversationMeta({
        productType: product.type,
      });
    },
    [applyExternalInputDraft, product.type, updateCurrentConversationMeta]
  );

  const handleSidebarNewChat = useCallback(() => {
    setSidebarPanel("sessions");
    setSelectedTaskFileKey("");
    setWorkspaceImmersive(false);
    closeMobileSidebar();
    createNewChat();
  }, [closeMobileSidebar, createNewChat]);

  const handleStartToolTask = useCallback(
    (draft: ToolTaskDraft) => {
      const sessionId = createSessionId();
      setSidebarPanel("sessions");
      setSelectedTaskFileKey("");
      setWorkspaceImmersive(false);
      closeMobileSidebar();
      createNewChat({ sessionId });
      setConversationDrafts((previous) =>
        setConversationDraft(previous, sessionId, draft.message)
      );
      setToolTaskFilesBySession((previous) =>
        setConversationPendingFiles(previous, sessionId, draft.files)
      );
    },
    [closeMobileSidebar, createNewChat]
  );

  // 热点详情「深度调研」入口承接：等会话 bootstrap 落定再新建
  // cluster 会话并填草稿，否则冷启动恢复会把新会话覆盖掉；
  // 参数消费后立即从 URL 摘掉，刷新不重复新建。
  const deepResearchConsumedRef = useRef(false);
  useEffect(() => {
    if (deepResearchConsumedRef.current || conversationBootstrapLoading) {
      return;
    }
    if (!conversationBootstrapResolvedRef.current) return;
    const research = parseDeepResearchParams(searchParams);
    if (!research) return;
    deepResearchConsumedRef.current = true;
    createNewChat({ collaborationMode: "cluster" });
    applyExternalInputDraft(research.prompt);
    setSearchParams({}, { replace: true });
  }, [
    applyExternalInputDraft,
    conversationBootstrapLoading,
    createNewChat,
    searchParams,
    setSearchParams,
  ]);

  const handleToolTaskFilesConsumed = useCallback((sessionId: string) => {
    setToolTaskFilesBySession((previous) =>
      setConversationPendingFiles(previous, sessionId, [])
    );
  }, []);

  const handleSidebarSelectSession = useCallback(
    (session: ConversationSessionItem) => {
      setSidebarPanel("sessions");
      setSelectedTaskFileKey("");
      setWorkspaceImmersive(false);
      closeMobileSidebar();
      handleSelectRecentSession(session);
    },
    [closeMobileSidebar, handleSelectRecentSession]
  );

  const handleSidebarChangeView = useCallback(
    (view: SidebarView) => {
      if (view === "featured" && auth.status !== "authenticated") {
        navigate(ROUTES.FEATURED_CONVERSATIONS);
        return;
      }
      sessionSelectionVersionRef.current += 1;
      setOptimisticSelectedSessionId(null);
      setSessionSwitchPending(null);
      if (view === "featured") {
        setFeaturedEntryId("");
      }
      setSidebarPanel("sessions");
      setWorkspaceImmersive(false);
      closeMobileSidebar();
      setActiveView(view);
    },
    [auth.status, closeMobileSidebar, navigate, setActiveView]
  );

  const handleLogout = useCallback(async () => {
    try {
      await authApi.logout();
    } catch (error) {
      console.error("退出登录失败", error);
    }
    navigate(ROUTES.LOGIN, { replace: true });
  }, [navigate]);

  const handleSidebarOpenTaskFiles = useCallback(() => {
    if (!currentConversationHasContent) {
      setSidebarPanel("sessions");
      return;
    }
    sessionSelectionVersionRef.current += 1;
    setOptimisticSelectedSessionId(null);
    setSessionSwitchPending(null);
    setActiveView("chat");
    setWorkspaceImmersive(false);
    setSidebarPanel("task-files");
    persistFilePanelState({ open: true });
  }, [
    currentConversationHasContent,
    persistFilePanelState,
    setActiveView,
  ]);

  const handleSidebarCloseTaskFiles = useCallback(() => {
    setSidebarPanel("sessions");
    persistFilePanelState({ open: false });
  }, [persistFilePanelState]);

  const handleSidebarSelectTaskFile = useCallback(
    (file: WorkspaceFileItem) => {
      setSelectedTaskFileKey(workspaceFileKey(file));
      setPendingPreviewRestore(null);
      persistFilePanelState({
        selectedFilePath: workspaceRelativePath(file) || workspaceFileKey(file),
      });
      chatViewApiRef.current?.openFile(file);
      closeMobileSidebar();
    },
    [closeMobileSidebar, persistFilePanelState]
  );

  const handleSidebarRefreshTaskFiles = useCallback(() => {
    setWorkspaceTaskFiles((prev) => [...prev]);
  }, []);

  // WelcomeView 已 memo：内联回调每次新建会击穿 memo，必须保持引用稳定。
  const handleCloseVideo = useCallback(() => {
    setVideoModalOpen(undefined);
  }, []);
  const handleOpenFeaturedConversations = useCallback(() => {
    if (auth.status !== "authenticated") {
      navigate(ROUTES.FEATURED_CONVERSATIONS);
      return;
    }
    setFeaturedEntryId("");
    setActiveView("featured");
  }, [auth.status, navigate, setActiveView]);
  const handleOpenFeaturedDetail = useCallback(
    (featuredId: string) => {
      if (auth.status !== "authenticated") {
        navigate(buildFeaturedConversationDetailPath(featuredId));
        return;
      }
      setFeaturedEntryId(featuredId);
      setActiveView("featured");
    },
    [auth.status, navigate, setActiveView]
  );

  const renderWorkspaceView = (view: SidebarView) => {
    switch (view) {
      case "mrag":
        return <LazyWorkspaceMRag embedded />;
      case "image-generation":
        return (
          <LazyWorkspaceImageGeneration
            embedded
            active={activeView === "image-generation"}
          />
        );
      case "sub-agents":
        return <LazySubAgentAdmin embedded />;
      case "models":
        return <LazyModelAdmin embedded />;
      case "capabilities":
        return <LazyCapabilityLibrary embedded />;
      case "tools":
        return (
          <LazyToolCatalog embedded onStartToolTask={handleStartToolTask} />
        );
      case "featured":
        return (
          <LazyFeaturedConversations
            embedded
            initialFeaturedId={featuredEntryId}
          />
        );
      case "task-review":
        return <LazyTaskReview embedded />;
      case "channels":
        return <LazyChannelAdmin embedded />;
      default:
        return null;
    }
  };

  const sidebarSharedProps = useMemo(
    () => ({
      activeView,
      recentSessions: displayedRecentSessions,
      recentSessionsLoading,
      recentSessionsLoadingMore,
      recentSessionsHasMore,
      searchResults,
      searchLoading,
      recentSessionsError,
      searchError,
      onRetryRecentSessions: () => void refreshRecentSessions(true),
      onRetrySearch: retrySearch,
      onSearchSessions: searchSessions,
      sessionTreeRevision,
      selectedSessionId:
        optimisticSelectedSessionId ?? currentConversation.sessionId,
      canOpenTaskFiles: currentConversationHasContent,
      user: auth.user,
      sidebarPanel,
      taskFiles: workspaceTaskFiles,
      selectedTaskFileKey,
      taskFileExpandedPaths: filePanelExpandedPaths,
      onTaskFileExpandedPathsChange: handleTaskFileExpandedPathsChange,
      onNewChat: handleSidebarNewChat,
      onSelectSession: handleSidebarSelectSession,
      onLoadMoreRecentSessions: loadMoreRecentSessions,
      onChangeView: handleSidebarChangeView,
      onManageFeaturedConversation: handleOpenFeaturedAdmin,
      onOpenTaskFiles: handleSidebarOpenTaskFiles,
      onCloseTaskFiles: handleSidebarCloseTaskFiles,
      onSelectTaskFile: handleSidebarSelectTaskFile,
      onRefreshTaskFiles: handleSidebarRefreshTaskFiles,
      onOpenAgentTree: setAgentTreeSession,
      onRenameSession: handleRenameSession,
      onPinSession: handlePinSession,
      onDeleteSession: handleDeleteSession,
      onLogout: handleLogout,
    }),
    [
      activeView,
      auth.user,
      currentConversationHasContent,
      currentConversation.sessionId,
      optimisticSelectedSessionId,
      displayedRecentSessions,
      handleOpenFeaturedAdmin,
      handleRenameSession,
      handlePinSession,
      handleDeleteSession,
      recentSessionsError,
      searchError,
      retrySearch,
      refreshRecentSessions,
      loadMoreRecentSessions,
      handleSidebarChangeView,
      handleSidebarCloseTaskFiles,
      handleSidebarNewChat,
      handleSidebarOpenTaskFiles,
      handleSidebarRefreshTaskFiles,
      setAgentTreeSession,
      handleSidebarSelectSession,
      handleSidebarSelectTaskFile,
      handleTaskFileExpandedPathsChange,
      handleLogout,
      recentSessionsLoading,
      recentSessionsLoadingMore,
      recentSessionsHasMore,
      searchResults,
      searchLoading,
      searchSessions,
      sessionTreeRevision,
      selectedTaskFileKey,
      filePanelExpandedPaths,
      sidebarPanel,
      workspaceTaskFiles,
    ]
  );

  return (
    <div className="h-full w-full bg-[var(--apple-bg)] text-foreground">
      <div className="flex h-full w-full">
        <div
          // 沉浸模式只是把侧栏压到 0 宽 + 透明，DOM 还在：不 inert 的话
          // Tab 焦点会落进看不见的侧栏。aria-hidden 同步移出无障碍树。
          inert={workspaceImmersive ? true : undefined}
          aria-hidden={workspaceImmersive || undefined}
          className={
            // 动效批次 D（问题 8 方案 1）：宽度瞬时到位，主区只重排
            // 一次，不再逐帧跟随 width 动画；过渡感由侧栏内双层
            // 交叉淡入（opacity）承担。沉浸模式同理只淡出。
            // 任务文件面板不进图标栏（与 ConversationSidebar 的
            // effectiveCollapsed 同口径），外层保持完整宽。
            workspaceImmersive
              ? "cute-immersive-sidebar w-0 min-w-0 overflow-hidden opacity-0 pointer-events-none [contain:layout_paint] transition-[width,opacity] duration-[var(--duration-sidebar)] ease-[var(--ease-sidebar)] motion-reduce:transition-none"
              : sidebarCollapsed && sidebarPanel !== "task-files"
                ? "cute-immersive-sidebar hidden h-full w-16 shrink-0 overflow-hidden [contain:layout_paint] transition-[width] duration-[var(--duration-sidebar)] ease-[var(--ease-sidebar)] motion-reduce:transition-none lg:block"
                : "cute-immersive-sidebar hidden h-full w-[var(--apple-sidebar-width)] shrink-0 overflow-hidden [contain:layout_paint] transition-[width] duration-[var(--duration-sidebar)] ease-[var(--ease-sidebar)] motion-reduce:transition-none lg:block"
          }
        >
          <ConversationSidebar
            {...sidebarSharedProps}
            collapsed={sidebarCollapsed}
            onToggleCollapsed={toggleSidebarCollapsed}
          />
        </div>

        <AnimatePresence>
          {!workspaceImmersive && mobileSidebarOpen ? (
            <div
              key="mobile-sidebar"
              className="fixed inset-0 z-50 lg:hidden"
              role="dialog"
              aria-modal="true"
              aria-label="侧边栏"
            >
              <motion.button
                type="button"
                className="absolute inset-0 bg-black/35 supports-backdrop-filter:backdrop-blur-[2px]"
                aria-label="关闭侧边栏遮罩"
                onClick={closeMobileSidebar}
                initial={{ opacity: 0 }}
                animate={{ opacity: 1 }}
                exit={{
                  opacity: 0,
                  transition: {
                    // 侧栏抽屉关闭统一 panelClose + ease-drawer（动效批6）
                    duration: reduceMotion ? DURATION.reduced : DURATION.panelClose,
                    ease: reduceMotion ? EASE_OUT : EASE_SPRING,
                  },
                }}
                transition={{
                  duration: reduceMotion ? DURATION.reduced : DURATION.panel,
                  ease: EASE_OUT,
                }}
              />
              <motion.div
                ref={mobileDrawerRef}
                tabIndex={-1}
                className="absolute inset-y-0 left-0 flex w-[min(86vw,var(--apple-sidebar-width))] max-w-full shadow-2xl outline-none"
                initial={reduceMotion ? { opacity: 0 } : { x: "-100%" }}
                animate={reduceMotion ? { opacity: 1 } : { x: 0 }}
                exit={
                  reduceMotion
                    ? { opacity: 0 }
                    : {
                        x: "-100%",
                        transition: { duration: DURATION.panelClose, ease: EASE_SPRING },
                      }
                }
                transition={
                  reduceMotion
                    ? { duration: DURATION.reduced, ease: EASE_OUT }
                    : SPRING_GENTLE
                }
              >
                <ConversationSidebar
                  {...sidebarSharedProps}
                  onRequestClose={closeMobileSidebar}
                />
              </motion.div>
            </div>
          ) : null}
        </AnimatePresence>

        <div className="relative flex min-w-0 flex-1 flex-col overflow-hidden">
          {!workspaceImmersive ? (
            <div className="flex h-12 shrink-0 items-center gap-2 border-b border-chat-border bg-chat-nav/90 px-3 lg:hidden">
              <button
                type="button"
                onClick={() => setMobileSidebarOpen(true)}
                className="inline-flex h-9 w-9 items-center justify-center rounded-lg text-chat-text-soft transition-colors hover:bg-sidebar-hover hover:text-chat-text"
                aria-label="打开侧边栏"
                aria-haspopup="dialog"
                aria-expanded={mobileSidebarOpen}
              >
                <Menu className="h-5 w-5" />
              </button>
              <div className="min-w-0 flex-1 truncate text-[length:var(--content-font-size)] font-semibold tracking-[-0.01em] text-chat-text">
                Cute
              </div>
              <button
                type="button"
                onClick={() => {
                  setSidebarPanel("sessions");
                  setSelectedTaskFileKey("");
                  setWorkspaceImmersive(false);
                  createNewChat();
                }}
                className="rounded-lg px-2.5 py-1.5 text-ui-caption font-normal text-chat-text-soft transition-colors hover:bg-sidebar-hover hover:text-chat-text"
              >
                新建
              </button>
            </div>
          ) : null}
          {activeView === "chat" && !canRenderChatView ? (
            <div className="pointer-events-none absolute inset-x-0 top-[60px] z-20 flex px-4 lg:top-5 lg:px-6">
              <div className="pointer-events-auto min-w-0">
                <AgentProfilePicker
                  agents={agentProfiles}
                  value={currentConversation.mainAgentKey}
                  collaborationMode={
                    currentConversation.collaborationMode || "normal"
                  }
                  loading={agentProfilesLoading}
                  error={agentProfilesError}
                  onRetry={() => void loadAgentProfiles()}
                  onChange={handleAgentProfileChange}
                />
              </div>
            </div>
          ) : null}
          <div
            ref={contentScrollRef}
            onScroll={() => {
              if (welcomeActive && contentScrollRef.current) {
                welcomeScrollTopRef.current =
                  contentScrollRef.current.scrollTop;
              }
            }}
            className={contentContainerClassName}
          >
            {/* 对话插槽常驻保活（批次 D）：切工作区视图只隐藏，
                不卸载对话/欢迎树，滚动、草稿与流状态保留。 */}
            <div
              data-workspace-slot="chat"
              inert={activeView !== "chat" ? true : undefined}
              aria-hidden={activeView !== "chat" || undefined}
              className={`absolute inset-0 h-full min-h-0 ${
                activeView === "chat"
                  ? "visible z-10"
                  : "invisible pointer-events-none z-0"
              }`}
            >
              <AnimatePresence initial={false}>
                {hasChatViewContent ? (
                  <motion.div
                    key="chat"
                    className="absolute inset-0 z-10 h-full min-h-0 w-full"
                    {...chatViewMotion}
                  >
                    <PresenceInert>
                    <ChatView
                      composerFlipLayoutId={composerFlipLayoutId}
                      onComposerFlipComplete={handleComposerFlipComplete}
                      inputInfo={inputInfo}
                      inputDraft={currentInputDraft}
                      onInputDraftChange={updateCurrentInputDraft}
                      product={product}
                      conversation={currentConversation}
                      onConversationChange={handleConversationChange}
                      onInputConsumed={onInputConsumed}
                      onTaskListChange={setWorkspaceTaskFiles}
                      sessionWorkspaceFiles={visibleSessionWorkspaceFiles}
                      sessionWorkspaceFilesLoaded={visibleSessionWorkspaceFilesLoaded}
                      onEnsureSessionFiles={ensureCurrentSessionWorkspaceFiles}
                      onTurnSettled={handleTurnSettled}
                      onSessionTitleChanged={handleSessionTitleChanged}
                      onWorkspaceFilesSync={syncSessionWorkspaceFiles}
                      onRegisterApi={handleRegisterChatViewApi}
                      onOpenTaskFiles={handleOpenTaskFiles}
                      workspacePanelScope={viewedSessionScope}
                      onFocusModeChange={setWorkspaceImmersive}
                    />
                    </PresenceInert>
                    <AnimatePresence initial={false}>
                      {sessionSwitchPending ? (
                        <motion.div
                          key="session-switch-overlay"
                          className="absolute inset-0 z-30 h-full bg-cute-bg"
                          initial={{ opacity: 1 }}
                          animate={{ opacity: 1 }}
                          exit={{ opacity: 0 }}
                          transition={{
                            duration: reduceMotion
                              ? DURATION.reduced
                              : DURATION.feedback,
                            ease: EASE_OUT,
                          }}
                        >
                          {/* 实色遮罩立即盖住旧会话防露帧；品牌球+文案
                              延迟 120ms（reduced token）才淡入，快切不闪。
                              Loading 自带延迟关掉，避免叠成 270ms。 */}
                          <motion.div
                            className="h-full"
                            initial={{ opacity: 0 }}
                            animate={{ opacity: 1 }}
                            transition={{
                              duration: reduceMotion
                                ? DURATION.reduced
                                : DURATION.feedback,
                              delay: reduceMotion ? 0 : DURATION.reduced,
                              ease: EASE_OUT,
                            }}
                          >
                            <Loading
                              loading
                              branded
                              delayedEnter={false}
                              className="h-full"
                            >
                              正在切换会话…
                            </Loading>
                          </motion.div>
                        </motion.div>
                      ) : null}
                    </AnimatePresence>
                  </motion.div>
                ) : (
                  <motion.div
                    key="welcome"
                    className="absolute inset-0 z-0 h-full min-h-0 w-full"
                    {...viewMotion}
                  >
                    <PresenceInert>
                    <WelcomeView
                      composerFlipLayoutId={resolveWelcomeComposerFlipLayoutId(
                        currentConversation.sessionId,
                        completedComposerFlipSessionId,
                        reduceMotion
                      )}
                      currentConversation={currentConversation}
                      inputDraft={currentInputDraft}
                      initialFiles={getConversationPendingFiles(
                        toolTaskFilesBySession,
                        currentConversation.sessionId
                      )}
                      product={product}
                      videoModalOpen={videoModalOpen}
                      onCollaborationModeChange={handleCollaborationModeChange}
                      onInputDraftChange={updateCurrentInputDraft}
                      onInitialFilesConsumed={handleToolTaskFilesConsumed}
                      suggestedPromptSelection={suggestedPromptSelection}
                      onSend={changeInputInfo}
                      onSendQuestion={toSendMessage}
                      onOpenVideo={setVideoModalOpen}
                      onCloseVideo={handleCloseVideo}
                      featuredCards={featuredCards}
                      onOpenFeaturedConversations={
                        handleOpenFeaturedConversations
                      }
                      onOpenFeaturedDetail={handleOpenFeaturedDetail}
                    />
                    </PresenceInert>
                  </motion.div>
                )}
              </AnimatePresence>
            </div>
            {renderedWorkspaceViews.map((view) => (
              <WorkspaceContent
                key={view}
                viewKey={view}
                active={activeView === view}
              >
                {renderWorkspaceView(view)}
              </WorkspaceContent>
            ))}
          </div>
        </div>
      </div>
      <Dialog
        open={featuredAdminDialogOpen}
        onOpenChange={(open) => {
          if (!open) {
            resetFeaturedAdminDialog();
          } else {
            setFeaturedAdminDialogOpen(true);
          }
        }}
      >
        <DialogContent
          className="sm:max-w-[760px]"
          showCloseButton={!featuredAdminSubmitting}
        >
          {featuredAdminTargetSession ? (
            <FeaturedConversationAdminPanel
              session={featuredAdminTargetSession}
              form={featuredAdminForm}
              record={featuredAdminRecord}
              loading={featuredAdminLoading}
              submitting={featuredAdminSubmitting}
              onChange={handleFeaturedAdminFormChange}
              onClose={resetFeaturedAdminDialog}
              onSaveDraft={() => {
                void handleSaveFeaturedDraft(false);
              }}
              onToggleStatus={() => {
                if (featuredAdminRecord) {
                  void handleToggleFeaturedStatus();
                } else {
                  void handleSaveFeaturedDraft(true);
                }
              }}
            />
          ) : null}
        </DialogContent>
      </Dialog>
      <AgentTreeDialog
        open={agentTreeSession !== null}
        onOpenChange={(open) => {
          if (!open) setAgentTreeSession(null);
        }}
        session={agentTreeSession}
        onSelectSession={(session) => {
          setAgentTreeSession(null);
          void handleSidebarSelectSession(session);
        }}
      />
    </div>
  );
});

Home.displayName = "Home";

export default Home;
