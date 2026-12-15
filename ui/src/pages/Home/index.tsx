import {
  lazy,
  memo,
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { AnimatePresence, motion } from "motion/react";
import { Menu } from "lucide-react";
import ChatView from "@/components/ChatView";
import Loading from "@/components/ActionPanel/Loading";
import { DURATION, EASE_OUT, useMotionConfig } from "@/lib/motion";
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
  conversationHistoryApi,
  type ConversationRunReplay,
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
  ROUTES,
} from "@/router/routes";
import {
  mergeConversationSummaryPreservingTrace,
  mergeRunReplayIntoConversation,
} from "@/utils/conversationHistory";
import { applySessionHitlPending } from "@/utils/hitlRestore";
import { isRendererReloadNavigation } from "@/utils/rendererNavigation";
import { isSubAgentSessionId } from "@/utils/sessionTree";
import { SESSION_HISTORY_PAGE_SIZE } from "@/utils/sessionPaging";
import { Dialog, DialogContent } from "@/components/ui/dialog";
import {
  deriveConversationMetaFromInput,
  canReuseCompletedSessionSnapshot,
  getConversationPendingFiles,
  getConversationDraft,
  isConversationDraftEmpty,
  mergeLocalRecentConversations,
  mergeRecentSessions,
  resolveLocalSessionSelection,
  resolveTitleAdoption,
  shouldApplyConversationToView,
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
  hydrateSessionForOpen,
  isRestorableSessionDetail,
  resolveInitialSession,
  type SessionRestoreReason,
} from "./sessionBootstrap";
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
import { useRecentSessions } from "./useRecentSessions";
import { useChannelSessionWatcher } from "./useChannelSessionWatcher";
import {
  readViewFromSearch,
  type SidebarView,
} from "./sidebarViews";
import WelcomeView from "./WelcomeView";
import ConversationSidebar from "./ConversationSidebar";
import AgentTreeDialog from "./AgentTreeDialog";
import type { PanelItemType } from "@/components/ActionPanel";
import {
  workspaceFileKey,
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
const LazyWorkspaceSop = lazy(() => import("@/pages/WorkspaceSop"));
const LazySubAgentAdmin = lazy(() => import("@/pages/SubAgentAdmin"));
const LazyModelAdmin = lazy(() => import("@/pages/ModelAdmin"));
const LazyCapabilityLibrary = lazy(() => import("@/pages/CapabilityLibrary"));
const LazyToolCatalog = lazy(() => import("@/pages/ToolCatalog"));
const LazyFeaturedConversations = lazy(
  () => import("@/pages/FeaturedConversations")
);
const LazyChannelAdmin = lazy(() => import("@/pages/ChannelAdmin"));

const WorkspaceLoading: CuteType.FC = () => (
  <Loading loading branded className="h-full min-h-[240px]" />
);

const WorkspaceContent: CuteType.FC<{ children: ReactNode }> = ({ children }) =>
  <Suspense fallback={<WorkspaceLoading />}>{children}</Suspense>;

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
  return conversation.chatList.length > 0;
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
    chatList: partial.chatList || [],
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
    loadMoreRecentSessions,
    searchResults,
    searchLoading,
    searchSessions,
  } = useRecentSessions();
  const [localRecentConversations, setLocalRecentConversations] = useState<
    CHAT.ConversationHistory[]
  >([]);
  const localRecentConversationsRef = useRef<CHAT.ConversationHistory[]>([]);
  /** 浏览过的会话快照只做切换缓存，不参与侧栏排序。 */
  const localSessionSnapshotsRef = useRef<Map<string, CHAT.ConversationHistory>>(
    new Map()
  );
  /**
   * 本地发生过变化、但还没被服务端 bootstrap 确认的会话。
   * 切回这些会话时不能直接复用本地副本，必须重新拉一次并合并。
   */
  const locallyMutatedSessionIdsRef = useRef<Set<string>>(new Set());
  const localRecentSummaryRef = useRef<Map<string, string>>(new Map());
  // 视图以 URL 为唯一数据源：刷新、前进/后退、直接访问 `?view=` 都能落到同一处。
  const [searchParams, setSearchParams] = useSearchParams();
  const activeView = readViewFromSearch(searchParams);
  const setActiveView = useCallback(
    (view: SidebarView) => {
      setSearchParams(view === "chat" ? {} : { view }, { replace: true });
    },
    [setSearchParams]
  );
  const [sidebarPanel, setSidebarPanel] = useState<"sessions" | "task-files">(
    "sessions"
  );
  const [mobileSidebarOpen, setMobileSidebarOpen] = useState(false);
  const [workspaceImmersive, setWorkspaceImmersive] = useState(false);
  const [workspaceTaskList, setWorkspaceTaskList] = useState<PanelItemType[]>(
    []
  );
  const [selectedTaskFileKey, setSelectedTaskFileKey] = useState("");
  const [conversationDrafts, setConversationDrafts] = useState<
    Record<string, string>
  >(() => readConversationDrafts(viewedSessionScope));
  const draftStorageScopeRef = useRef(viewedSessionScope);
  const [toolTaskFilesBySession, setToolTaskFilesBySession] = useState<
    Record<string, File[]>
  >({});
  type ChatViewApi = {
    openFile: (file: CHAT.TFile, chat?: CHAT.ChatItem) => void;
  };
  const chatViewApiRef = useRef<ChatViewApi | null>(null);
  const [featuredEntryId, setFeaturedEntryId] = useState("");
  const [inputInfo, setInputInfo] = useState<CHAT.TInputInfo>(EMPTY_INPUT);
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
  const [historyPageLoading, setHistoryPageLoading] = useState(false);
  const [sessionTreeRevision, setSessionTreeRevision] = useState(0);
  /** 当前打开会话所属的渠道绑定；非空时启动 QQ 侧新轮次监听。 */
  const [activeChannelSession, setActiveChannelSession] = useState<{
    sessionId: string;
    bindingId: number;
  } | null>(null);
  const historyPageRequestsRef = useRef<Map<string, Promise<void>>>(new Map());
  const runReplayRequestsRef = useRef<
    Map<string, Promise<ConversationRunReplay>>
  >(new Map());
  const sessionSelectionVersionRef = useRef(0);
  const loadRunReplay = useCallback(
    (sessionId: string, requestId: string) => {
      const key = `${sessionId}::${requestId}`;
      const inFlight = runReplayRequestsRef.current.get(key);
      if (inFlight) {
        return inFlight;
      }

      const request = conversationHistoryApi
        .getRunReplay(requestId)
        .finally(() => {
          runReplayRequestsRef.current.delete(key);
        });
      runReplayRequestsRef.current.set(key, request);
      return request;
    },
    []
  );
  const closeMobileSidebar = useCallback(() => {
    setMobileSidebarOpen(false);
  }, []);

  useEffect(() => {
    if (!mobileSidebarOpen) {
      return;
    }
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setMobileSidebarOpen(false);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => {
      document.body.style.overflow = previousOverflow;
      window.removeEventListener("keydown", onKeyDown);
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
  /**
   * 已提交会话的唯一真相源。
   *
   * 新建任务是草稿；用户选择历史会话或提交首条消息后，会话才成为已提交事实。
   * 不能用 chatList.length 推断：canonical 行投影和旧 chatList 的到达时机不同，
   * 首条消息的 run 也可能先建 session 行、后建 run 行。
   */
  const [committedSessionId, setCommittedSessionId] = useState<string | null>(
    initialViewedSessionRef.current
  );
  const markSessionCommitted = useCallback((sessionId: string | null) => {
    setCommittedSessionId(sessionId);
  }, []);
  const currentSessionCommitted =
    Boolean(currentConversation.sessionId) &&
    committedSessionId === currentConversation.sessionId;
  /**
   * 未提交草稿的唯一真相源。
   *
   * createNewChat 必须同步写这个 ref，不能只依赖 setState：用户点完“新建任务”
   * 立刻输入或发送时，下一次事件回调可能早于 React 重新渲染。
   */
  const clearSessionDraft = useCallback((sessionId: string) => {
    if (!sessionId) {
      return;
    }
    setConversationDrafts((previous) =>
      setConversationDraft(previous, sessionId, "")
    );
    setToolTaskFilesBySession((previous) =>
      setConversationPendingFiles(previous, sessionId, [])
    );
  }, []);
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
  const updateCurrentInputDraft = useCallback((draft: string) => {
    const sessionId =
      draftRef.current?.sessionId || currentConversationRef.current.sessionId;
    setConversationDrafts((previous) =>
      setConversationDraft(previous, sessionId, draft)
    );
  }, []);
  const {
    loadSessionWorkspaceFiles,
    applyLiveWorkspaceFiles,
    ensureCurrentSessionWorkspaceFiles,
    syncSessionWorkspaceFiles,
    clearSessionWorkspaceFiles,
    visibleSessionWorkspaceFiles,
    visibleSessionWorkspaceFilesLoaded,
  } = useSessionWorkspaceFiles({
    currentSessionId: currentConversation.sessionId,
    // 与 canRenderChatView 使用同一语义：提交成功即视为会话已成立，
    // 不能因为 canonical 行还没回填、chatList 仍为空就拒绝加载文件树。
    hasContent:
      currentSessionCommitted || currentConversation.chatList.length > 0,
  });
  useEffect(() => {
    const sessionId = currentConversation.sessionId;
    if (!sessionId || isSubAgentSessionId(sessionId)) {
      return;
    }
    const snapshots = localSessionSnapshotsRef.current;
    snapshots.delete(sessionId);
    snapshots.set(sessionId, currentConversation);
    while (snapshots.size > 20) {
      const oldest = snapshots.keys().next().value;
      if (!oldest) break;
      snapshots.delete(oldest);
    }
    // 已提交会话就是“当前查看会话”；空草稿不能写入可恢复指针。
    if (currentSessionCommitted || hasConversationContent(currentConversation)) {
      writeViewedSessionId(viewedSessionScope, sessionId);
    }
  }, [currentConversation, currentSessionCommitted, viewedSessionScope]);

  const currentConversationHasContent =
    currentSessionCommitted || hasConversationContent(currentConversation);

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

  const canRenderChatView =
    activeView === "chat" &&
    (currentSessionCommitted ||
      hasConversationContent(currentConversation) ||
      inputInfo.message.length > 0);
  const { reduce: reduceMotion } = useMotionConfig();
  /**
   * 欢迎页 ↔ 对话页的整屏切换。
   *
   * 这里刻意保持 `mode="wait"`（先出后进）而不是交叉淡入：两个视图都是文字密集界面，
   * 叠在一起会让标题、消息流互相透底。代价是没法用 `layoutId` 做输入框变形，
   * 所以改用「轻微上浮就位」表达方向感 —— 对话页从下方升起，欢迎页从上方落回。
   *
   * ChatView 的退场必须零时长：点“新建任务”后旧输入框只要还挂载，就仍可能接收
   * 下一次输入并提交到旧会话，界面则因新草稿为空退回欢迎页。
   */
  const viewMotion = reduceMotion
    ? {
        initial: { opacity: 0 },
        animate: { opacity: 1 },
        exit: { opacity: 0 },
        transition: { duration: DURATION.reduced, ease: EASE_OUT },
      }
    : {
        initial: { opacity: 0, y: 6 },
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 0, y: -4 },
        transition: { duration: DURATION.message, ease: EASE_OUT },
      };
  const chatViewMotion = {
    ...viewMotion,
    exit: { opacity: 0, transition: { duration: 0 } },
  };

  const contentContainerClassName =
    activeView === "chat" && canRenderChatView
      ? "min-h-0 flex-1 overflow-hidden"
      : activeView === "mrag" ||
          activeView === "image-generation" ||
          activeView === "sop" ||
          activeView === "sub-agents" ||
           activeView === "models" ||
           activeView === "capabilities" ||
           activeView === "tools" ||
           activeView === "featured"
        ? "min-h-0 flex-1 overflow-hidden"
        : "min-h-0 flex-1 overflow-auto";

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

          void loadSessionWorkspaceFiles(initialSessionId);

          return conversationHistoryApi
            .getSessionBootstrap(initialSessionId, {
              limit: SESSION_HISTORY_PAGE_SIZE,
              includeFiles: false,
              includeReplays: false,
            })
            .then(async (bootstrap) => {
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
              const hydrated = await hydrateSessionForOpen(
                detail,
                (requestId) => loadRunReplay(initialSessionId, requestId),
                (requestId, error) => {
                  console.error(
                    `加载刷新前过程回放失败 (requestId=${requestId})`,
                    error
                  );
                }
              );
              if (disposed) {
                return;
              }
              const withSessionTasks = {
                ...hydrated,
                sessionTasks: bootstrap.sessionTasks ?? null,
              };
              setCurrentConversation(withSessionTasks);
              const restored = applySessionHitlPending(withSessionTasks, {
                askUser: bootstrap.askUser || [],
                desktopControl: bootstrap.desktopControl || [],
                planApproval: bootstrap.planApproval || [],
              });
              if (disposed) {
                return;
              }
              setCurrentConversation((previous) =>
                previous.sessionId === withSessionTasks.sessionId ? restored : previous
              );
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
    loadRunReplay,
    loadSessionWorkspaceFiles,
    markSessionCommitted,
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
      setConversationDrafts(readConversationDrafts(viewedSessionScope));
      setToolTaskFilesBySession({});
      draftRef.current = null;
      resetInput();
      return;
    }
    writeConversationDrafts(viewedSessionScope, conversationDrafts);
  }, [
    auth.status,
    conversationDrafts,
    resetInput,
    viewedSessionScope,
  ]);

  const upsertLocalRecentSession = useCallback(
    (conversation: CHAT.ConversationHistory) => {
      if (!conversation.sessionId || isSubAgentSessionId(conversation.sessionId)) {
        // 子会话已有树里的入口；写进本地近期会话会让它在侧栏顶层再出现一次。
        return;
      }

      const source = localRecentConversationsRef.current;
      const next = mergeLocalRecentConversations(source, conversation);
      localRecentConversationsRef.current = next;

      const nextSummaryKey = getRecentSessionSummaryKey(
        next.find((item) => item.sessionId === conversation.sessionId)
      );
      if (localRecentSummaryRef.current.get(conversation.sessionId) === nextSummaryKey) {
        // Keep the latest full snapshot in the ref for session switching, but
        // do not enqueue a React update for every streaming timestamp/token.
        return;
      }
      localRecentSummaryRef.current.set(conversation.sessionId, nextSummaryKey);
      setLocalRecentConversations(next);
    },
    []
  );

  const updateConversation = useCallback(
    (conversationId: string, nextConversation: CHAT.ConversationHistory) => {
      const nextState = {
        ...nextConversation,
        updatedAt: Date.now(),
      };
      // ChatView 通过 ID 回写草稿；只有当前会话接收更新，历史会话则更新本地
      // 最近列表，避免切换会话期间的流式事件覆盖当前输入。
      // 后台流式更新只刷新本地缓存；仅当前展示的会话才写入主视图，避免其它会话活跃时界面被切走。
      if (nextState.sessionId) {
        locallyMutatedSessionIdsRef.current.add(nextState.sessionId);
      }
      upsertLocalRecentSession(nextState);
      // inputInfo 会在同一轮立即清空；这里必须同步提交首个 chatList，避免 ChatView
      // 在过渡更新落地前被 Home 判断为空而卸载并 abort SSE。
      setCurrentConversation((prev) =>
        shouldApplyConversationToView(prev.id, conversationId)
          ? nextState
          : prev
      );
    },
    [upsertLocalRecentSession]
  );

  const createNewChat = useCallback(
    (override?: Partial<CHAT.ConversationHistory>) => {
      sessionSelectionVersionRef.current += 1;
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
      setWorkspaceTaskList([]);
      setSelectedTaskFileKey("");
      clearSessionWorkspaceFiles(nextSessionId);
      setSidebarPanel("sessions");
      setToolTaskFilesBySession({});
      resetInput();
    },
    [
      clearSessionDraft,
      clearSessionWorkspaceFiles,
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
      const selectionVersion = ++sessionSelectionVersionRef.current;
      writeViewedSessionId(viewedSessionScope, session.sessionId);
      markSessionCommitted(session.sessionId);
      setWorkspaceTaskList([]);
      setSelectedTaskFileKey("");
      setHistoryPageLoading(false);
      setActiveView("chat");
      setActiveChannelSession(
        session.bindingId
          ? { sessionId: session.sessionId, bindingId: session.bindingId }
          : null
      );

      const localSelection = resolveLocalSessionSelection(
        Array.from(localSessionSnapshotsRef.current.values()),
        session.sessionId
      );
      const reusableCompletedSnapshot = canReuseCompletedSessionSnapshot(
        localSelection.localConversation,
        session,
        {
          locallyMutated:
            locallyMutatedSessionIdsRef.current.has(session.sessionId),
        }
      );
      // 右侧工作区自我加载，不再等聊天 bootstrap。即使本次点的是已完成且可直接
      // 复用的会话，也在这里独立补齐文件缓存。
      if (reusableCompletedSnapshot || localSelection.shouldLoadRemote) {
        void loadSessionWorkspaceFiles(session.sessionId);
      }
      if (localSelection.localConversation) {
        // 本地已有完整快照就先同步换过去；远端刷新只做增量校正。
        setCurrentConversation(localSelection.localConversation);
        setSessionSwitchPending(null);
        resetInput();
      } else {
        // 没有目标快照时，必须在这一帧用实色占位盖住旧会话。
        setSessionSwitchPending(session.sessionId);
      }
      if (reusableCompletedSnapshot) {
        return;
      }
      if (!localSelection.shouldLoadRemote && localSelection.localConversation) {
        // 新建但尚未发送过消息的会话只存在前端，不能向后端请求不存在的详情。
        return;
      }

      // 切换已有会话始终从后端读取最新详情，避免用前端流式缓存覆盖已完成状态。
      conversationHistoryApi
        .getSessionBootstrap(session.sessionId, {
          limit: SESSION_HISTORY_PAGE_SIZE,
          includeFiles: false,
          includeReplays: false,
        })
        .then(async (bootstrap) => {
          if (selectionVersion !== sessionSelectionVersionRef.current) {
            return;
          }
          const detail = bootstrap?.detail;
          if (!isRestorableSessionDetail(detail)) {
            let nextConversation: CHAT.ConversationHistory;
            if (localSelection.localConversation) {
              nextConversation = localSelection.localConversation;
            } else {
              // 服务端已没有这个会话，本地也没有快照：回滚“已提交”标记，
              // 否则会停在一个已提交但空的 ChatView 壳里。
              clearSessionDraft(session.sessionId);
              clearViewedSessionId(viewedSessionScope);
              markSessionCommitted(null);
              nextConversation = createConversation({
                sessionId: session.sessionId,
                title: session.title,
                chatTitle: session.title,
              });
            }
            setCurrentConversation(nextConversation);
            return;
          }
          const hitlPending = {
            askUser: bootstrap.askUser || [],
            desktopControl: bootstrap.desktopControl || [],
            planApproval: bootstrap.planApproval || [],
          };

          // 无论有没有本地快照，都先补齐服务端回放，再与本地轨迹合并。
          // 不能假设“本地快照一定完整”：它在 follow/摘要刷新后可能只剩空壳，
          // 一旦跳过回放，子会话切进来就会先显示轨迹、随后被摘要壳清空。
          const hydrated = await hydrateSessionForOpen(
            detail,
            (requestId) => loadRunReplay(session.sessionId, requestId),
            (requestId, error) => {
              console.error(
                `加载会话切换过程回放失败 (requestId=${requestId})`,
                error
              );
            }
          );
          const merged = localSelection.localConversation
            ? mergeConversationSummaryPreservingTrace(
                localSelection.localConversation,
                detail,
                hydrated
              )
            : hydrated;
          if (selectionVersion !== sessionSelectionVersionRef.current) {
            return;
          }
          const withSessionTasks = {
            ...merged,
            sessionTasks: bootstrap.sessionTasks ?? null,
          };
          setCurrentConversation(withSessionTasks);
          // 只有服务端摘要已经包含本地全部 requestId，才认为副本重新可信；
          // 否则保留标记，下次切回继续重试，避免刚发起的那一轮被旧摘要吞掉。
          const serverRequestIds = new Set(
            (detail.runs || [])
              .map((run) => run.requestId)
              .filter(Boolean)
          );
          const localRequestIds = (
            localSelection.localConversation?.chatList || []
          )
            .map((chat) => chat.requestId)
            .filter(Boolean);
          if (
            localRequestIds.every((requestId) =>
              serverRequestIds.has(requestId)
            )
          ) {
            locallyMutatedSessionIdsRef.current.delete(session.sessionId);
          }
          setSessionSwitchPending(null);
          resetInput();
          const nextConversation = applySessionHitlPending(
            withSessionTasks,
            hitlPending
          );
          setCurrentConversation((previous) =>
            previous.sessionId === session.sessionId
              ? nextConversation
              : previous
          );
        })
        .catch((error) => {
          if (selectionVersion === sessionSelectionVersionRef.current) {
            if (localSelection.localConversation) {
              setCurrentConversation(localSelection.localConversation);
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
            console.error("加载历史会话详情失败", error);
          }
        })
        .finally(() => {
          if (selectionVersion === sessionSelectionVersionRef.current) {
            setSessionSwitchPending(null);
          }
        });
    },
    [
      clearSessionDraft,
      loadSessionWorkspaceFiles,
      loadRunReplay,
      markSessionCommitted,
      resetInput,
      setActiveView,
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
      const result = await conversationHistoryApi.renameSession(sessionId, title);
      setCurrentConversation((previous) =>
        previous.sessionId === sessionId
          ? {
              ...previous,
              title: result.title,
              titleSource: result.titleSource,
              chatTitle: result.title,
            }
          : previous
      );
      setSessionTreeRevision((revision) => revision + 1);
      void refreshRecentSessions(true);
    },
    [refreshRecentSessions]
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

  /**
   * QQ 侧新起一轮时，把当前会话从后端重新拉一遍并合并：
   * 不显示切换骨架、不重置输入，已有 chat 原样保留，只追加 Web 还不知道的 run。
   * 追加出的 RUNNING 壳会触发 useConversationStream 的 runningFollowKey 自动续绑 SSE。
   */
  const refreshActiveSessionForExternalRun = useCallback(async (requestId: string) => {
    const sessionId = currentConversationRef.current.sessionId;
    if (!sessionId) {
      return;
    }
    if (
      currentConversationRef.current.chatList.some(
        (chat) => chat.requestId === requestId
      )
    ) {
      return;
    }
    try {
      const bootstrap = await conversationHistoryApi.getSessionBootstrap(sessionId, {
        limit: SESSION_HISTORY_PAGE_SIZE,
        includeFiles: false,
        includeReplays: false,
      });
      const detail = bootstrap?.detail;
      if (!detail || (detail.runs?.length ?? 0) === 0) {
        return;
      }
      setCurrentConversation((previous) => {
        if (previous.sessionId !== sessionId) {
          return previous;
        }
        const merged = mergeConversationSummaryPreservingTrace(previous, detail);
        const withSessionTasks = {
          ...merged,
          sessionTasks: bootstrap.sessionTasks ?? merged.sessionTasks ?? null,
        };
        const withHitl = applySessionHitlPending(withSessionTasks, {
          askUser: bootstrap.askUser || [],
          desktopControl: bootstrap.desktopControl || [],
          planApproval: bootstrap.planApproval || [],
        });
        // 保留已加载的历史分页游标，外部 run 刷新不应回退分页进度。
        return {
          ...withHitl,
          historyNextCursor: previous.historyNextCursor,
          historyHasMore: previous.historyHasMore,
        };
      });
    } catch (error) {
      console.error("刷新渠道会话失败", error);
    }
  }, []);

  useChannelSessionWatcher({
    sessionId: currentConversation.sessionId,
    bindingId:
      activeView === "chat" &&
      activeChannelSession?.sessionId === currentConversation.sessionId
        ? activeChannelSession.bindingId
        : null,
    onRunDetected: (requestId) => {
      void refreshActiveSessionForExternalRun(requestId);
    },
  });

  const requestRunReplay = useCallback(
    (requestId: string) => {
      const sessionId = currentConversation.sessionId;
      return loadRunReplay(sessionId, requestId)
        .then((replay) => {
          setCurrentConversation((previous) =>
            previous.sessionId === sessionId
              ? mergeRunReplayIntoConversation(previous, replay)
              : previous
          );
        })
        .catch((error) => {
          console.error(
            `加载会话 run 回放失败 (requestId=${requestId})`,
            error
          );
        });
    },
    [currentConversation.sessionId, loadRunReplay]
  );

  const loadMoreHistory = useCallback(() => {
    const { sessionId, historyNextCursor, historyHasMore } = currentConversation;
    if (!sessionId || !historyHasMore || !historyNextCursor) {
      return Promise.resolve();
    }

    const key = `${sessionId}::${historyNextCursor}`;
    const inFlight = historyPageRequestsRef.current.get(key);
    if (inFlight) {
      return inFlight;
    }

    setHistoryPageLoading(true);
    const request = conversationHistoryApi
      .getSessionDetail(sessionId, {
        limit: SESSION_HISTORY_PAGE_SIZE,
        after: historyNextCursor,
      })
      .then(async (page) => {
        const hydratedPage = await hydrateSessionForOpen(
          page,
          (requestId) => loadRunReplay(sessionId, requestId),
          (requestId, error) => {
            console.error(
              `加载分页过程回放失败 (requestId=${requestId})`,
              error
            );
          }
        );
        setCurrentConversation((previous) =>
          previous.sessionId === sessionId
            ? mergeConversationSummaryPreservingTrace(
                previous,
                page,
                hydratedPage
              )
            : previous
        );
      })
      .catch((error) => {
        console.error("加载更早会话记录失败", error);
      })
      .finally(() => {
        historyPageRequestsRef.current.delete(key);
        setHistoryPageLoading(false);
      });

    historyPageRequestsRef.current.set(key, request);
    return request;
  }, [currentConversation, loadRunReplay]);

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

      updateCurrentConversationMeta(nextMeta);
      setToolTaskFilesBySession((previous) =>
        setConversationPendingFiles(previous, target.sessionId, [])
      );
      // 首条消息开始发送，草稿即提升为已提交会话；后续重试沿用同一 sessionId。
      if (draftRef.current?.sessionId === target.sessionId) {
        draftRef.current = null;
      }
      if (target.sessionId && !isSubAgentSessionId(target.sessionId)) {
        // 提交即代表会话已成立；不能等 ACK 或 chatList，否则刷新会丢掉恢复指针。
        markSessionCommitted(target.sessionId);
        writeViewedSessionId(viewedSessionScope, target.sessionId);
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
      updateCurrentInputDraft(draft.text);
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
    [product.type, updateCurrentConversationMeta, updateCurrentInputDraft]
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
    ensureCurrentSessionWorkspaceFiles(true);
    setActiveView("chat");
    setWorkspaceImmersive(false);
    setSidebarPanel("task-files");
  }, [
    currentConversationHasContent,
    ensureCurrentSessionWorkspaceFiles,
    setActiveView,
  ]);

  const handleSidebarCloseTaskFiles = useCallback(() => {
    setSidebarPanel("sessions");
  }, []);

  const handleSidebarSelectTaskFile = useCallback(
    (file: WorkspaceFileItem) => {
      setSelectedTaskFileKey(workspaceFileKey(file));
      chatViewApiRef.current?.openFile(file);
      closeMobileSidebar();
    },
    [closeMobileSidebar]
  );

  const handleSidebarRefreshTaskFiles = useCallback(() => {
    ensureCurrentSessionWorkspaceFiles(true);
    setWorkspaceTaskList((prev) => [...prev]);
  }, [ensureCurrentSessionWorkspaceFiles]);

  const sidebarSharedProps = useMemo(
    () => ({
      activeView,
      recentSessions: displayedRecentSessions,
      recentSessionsLoading,
      recentSessionsLoadingMore,
      recentSessionsHasMore,
      searchResults,
      searchLoading,
      onSearchSessions: searchSessions,
      sessionTreeRevision,
      selectedSessionId: currentConversation.sessionId,
      canOpenTaskFiles: currentConversationHasContent,
      user: auth.user,
      sidebarPanel,
      taskList: workspaceTaskList,
      selectedTaskFileKey,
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
      onLogout: handleLogout,
    }),
    [
      activeView,
      auth.user,
      currentConversationHasContent,
      currentConversation.sessionId,
      displayedRecentSessions,
      handleOpenFeaturedAdmin,
      handleRenameSession,
      loadMoreRecentSessions,
      handleSidebarChangeView,
      handleSidebarCloseTaskFiles,
      handleSidebarNewChat,
      handleSidebarOpenTaskFiles,
      handleSidebarRefreshTaskFiles,
      setAgentTreeSession,
      handleSidebarSelectSession,
      handleSidebarSelectTaskFile,
      handleLogout,
      recentSessionsLoading,
      recentSessionsLoadingMore,
      recentSessionsHasMore,
      searchResults,
      searchLoading,
      searchSessions,
      sessionTreeRevision,
      selectedTaskFileKey,
      sidebarPanel,
      workspaceTaskList,
    ]
  );

  return (
    <div className="h-full w-full bg-[var(--page-gradient)] text-foreground">
      <div className="flex h-full w-full">
        <div
          className={
            workspaceImmersive
              ? "w-0 min-w-0 overflow-hidden opacity-0 pointer-events-none transition-[width,opacity] duration-300"
              : "hidden h-full w-[var(--chat-sidebar-width)] shrink-0 transition-[width,opacity] duration-300 lg:block"
          }
        >
          <ConversationSidebar {...sidebarSharedProps} />
        </div>

        {!workspaceImmersive && mobileSidebarOpen ? (
          <div className="fixed inset-0 z-50 lg:hidden" role="dialog" aria-modal="true">
            <button
              type="button"
              className="absolute inset-0 bg-black/35 supports-backdrop-filter:backdrop-blur-[2px]"
              aria-label="关闭侧边栏遮罩"
              onClick={closeMobileSidebar}
            />
            <div className="absolute inset-y-0 left-0 flex w-[min(86vw,var(--chat-sidebar-width))] max-w-full shadow-2xl">
              <ConversationSidebar
                {...sidebarSharedProps}
                onRequestClose={closeMobileSidebar}
              />
            </div>
          </div>
        ) : null}

        <div className="relative flex min-w-0 flex-1 flex-col overflow-hidden">
          {!workspaceImmersive ? (
            <div className="flex h-12 shrink-0 items-center gap-2 border-b border-[var(--chat-border)] bg-[var(--chat-nav)]/90 px-3 lg:hidden">
              <button
                type="button"
                onClick={() => setMobileSidebarOpen(true)}
                className="inline-flex h-9 w-9 items-center justify-center rounded-lg text-[var(--chat-text-soft)] transition-colors hover:bg-black/5 hover:text-[var(--chat-text)]"
                aria-label="打开侧边栏"
              >
                <Menu className="h-5 w-5" />
              </button>
              <div className="min-w-0 flex-1 truncate text-[length:var(--content-font-size)] font-semibold tracking-[-0.01em] text-[var(--chat-text)]">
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
                className="rounded-lg px-2.5 py-1.5 text-ui-caption font-medium text-[var(--chat-text-soft)] transition-colors hover:bg-black/5 hover:text-[var(--chat-text)]"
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
          <div className={contentContainerClassName}>
            {activeView === "mrag" ? (
              <WorkspaceContent>
                <LazyWorkspaceMRag embedded />
              </WorkspaceContent>
            ) : activeView === "image-generation" ? (
              <WorkspaceContent>
                <LazyWorkspaceImageGeneration embedded />
              </WorkspaceContent>
            ) : activeView === "sop" ? (
              <WorkspaceContent>
                <LazyWorkspaceSop embedded />
              </WorkspaceContent>
            ) : activeView === "sub-agents" ? (
              <WorkspaceContent>
                <LazySubAgentAdmin embedded />
              </WorkspaceContent>
            ) : activeView === "models" ? (
              <WorkspaceContent>
                <LazyModelAdmin embedded />
              </WorkspaceContent>
            ) : activeView === "capabilities" ? (
              <WorkspaceContent>
                <LazyCapabilityLibrary embedded />
              </WorkspaceContent>
            ) : activeView === "tools" ? (
              <WorkspaceContent>
                <LazyToolCatalog
                  embedded
                  onStartToolTask={handleStartToolTask}
                />
              </WorkspaceContent>
            ) : activeView === "featured" ? (
              <WorkspaceContent>
                <LazyFeaturedConversations
                  embedded
                  initialFeaturedId={featuredEntryId}
                />
              </WorkspaceContent>
            ) : activeView === "channels" ? (
              <WorkspaceContent>
                <LazyChannelAdmin embedded />
              </WorkspaceContent>
            ) : (
              <AnimatePresence mode="wait" initial={false}>
                {canRenderChatView ? (
                  <motion.div
                    key="chat"
                    className="relative h-full min-h-0 w-full"
                    {...chatViewMotion}
                  >
                    <ChatView
                      inputInfo={inputInfo}
                      inputDraft={currentInputDraft}
                      onInputDraftChange={updateCurrentInputDraft}
                      product={product}
                      conversation={currentConversation}
                      onConversationChange={updateConversation}
                      onRequestRunReplay={requestRunReplay}
                      onLoadMoreHistory={loadMoreHistory}
                      historyLoading={historyPageLoading}
                      onInputConsumed={onInputConsumed}
                      onTaskListChange={setWorkspaceTaskList}
                      sessionWorkspaceFiles={visibleSessionWorkspaceFiles}
                      sessionWorkspaceFilesLoaded={
                        visibleSessionWorkspaceFilesLoaded
                      }
                      onEnsureSessionFiles={() =>
                        ensureCurrentSessionWorkspaceFiles(true)
                      }
                      onRefreshSessionFiles={() =>
                        ensureCurrentSessionWorkspaceFiles(true)
                      }
                      onTurnSettled={handleTurnSettled}
                      onWorkspaceFilesChanged={applyLiveWorkspaceFiles}
                      onSessionTitleChanged={handleSessionTitleChanged}
                      onWorkspaceFilesSync={syncSessionWorkspaceFiles}
                      onRegisterApi={(api) => {
                        chatViewApiRef.current = api;
                      }}
                      onOpenTaskFiles={() => {
                        ensureCurrentSessionWorkspaceFiles(true);
                        setWorkspaceImmersive(false);
                        setSidebarPanel("task-files");
                        setMobileSidebarOpen(true);
                      }}
                      onFocusModeChange={setWorkspaceImmersive}
                    />
                    {sessionSwitchPending ? (
                      <Loading
                        loading
                        branded
                        className="absolute inset-0 z-30 h-full bg-[var(--color-bg)]"
                      >
                        正在切换会话…
                      </Loading>
                    ) : null}
                  </motion.div>
                ) : (
                  <motion.div
                    key="welcome"
                    className="h-full min-h-0 w-full"
                    {...viewMotion}
                  >
                    <WelcomeView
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
                      onCloseVideo={() => setVideoModalOpen(undefined)}
                      featuredCards={featuredCards}
                      onOpenFeaturedConversations={() => {
                        if (auth.status !== "authenticated") {
                          navigate(ROUTES.FEATURED_CONVERSATIONS);
                          return;
                        }
                        setFeaturedEntryId("");
                        setActiveView("featured");
                      }}
                      onOpenFeaturedDetail={(featuredId) => {
                        if (auth.status !== "authenticated") {
                          navigate(buildFeaturedConversationDetailPath(featuredId));
                          return;
                        }
                        setFeaturedEntryId(featuredId);
                        setActiveView("featured");
                      }}
                    />
                  </motion.div>
                )}
              </AnimatePresence>
            )}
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
