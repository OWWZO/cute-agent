import {
  createContext,
  memo,
  useCallback,
  useContext,
  useDeferredValue,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { motion } from "motion/react";
import { SPRING_GENTLE } from "@/lib/motion";
import { getStableTaskIdentity } from "@/utils/chat";
import {
  isContinuationRequestId,
} from "@/lib/turnGroups";
import GeneralInput from "@/components/GeneralInput";
import { registerOpenUiSendMessageHandler } from "@/components/openui/openUiActionBridge";
import ActionView, {
  type OpenAgentTabPayload,
  type OpenDesktopTabPayload,
  type OpenSessionTabPayload,
  type OpenTaskTabPayload,
} from "@/components/ActionView";
import { readWorkspaceTabState } from "@/components/ActionView/workspaceTabStateCache";
import { subscribeSessionRunSubmitted } from "@/events/sessionEvents";
import { AgentDetailPanel } from "@/components/Dialogue/AgentDetailPanel";
import { SessionTimelinePreview } from "@/components/Dialogue/SessionTimelinePreview";
import {
  buildToolPreviewSource,
  type ToolPreviewIntent,
  type OpenToolPreviewHandler,
  type ToolPreviewSource,
} from "@/components/Dialogue/tools/toolPreviewSource";
import { MoonSpinner } from "@/components/ui/MoonSpinner";
import SessionTaskComposerBar from "./SessionTaskComposerBar";
import SessionQueueBar from "./SessionQueueBar";
import { VirtualizedTurnList, type VirtualTurnPosition } from "./VirtualizedTurnList";
import SubAgentsPanel from "./SubAgentsPanel";
import type { AgentsPanelVariant } from "./subAgentsModel";
import { collectSubAgentRoster } from "@/utils/chat/subAgentRoster";
import type { ConversationSessionItem } from "@/services/agentConversation";
import { resolveSubAgentDisplay } from "@/utils/chat/subagent";
import {
  buildAgentPreviewIdentity,
  resolveAgentPreviewFallbackSessionId,
  resolveAgentPreviewIdentity,
} from "@/utils/chat/agentPreviewIdentity";
import { resolveTaskResultMap } from "@/utils/chat/toolCalls";
import FilePreview from "@/components/ActionView/FilePreview";
import { resolvePreviewTitle } from "@/components/ActionView/filePreviewModel";
import type {
  WorkspaceAgentTab,
  WorkspaceSessionTab,
  WorkspaceTaskTab,
  AgentPreviewIdentity,
} from "@/components/ActionView/workspaceFiles";
import {
  findAgentTaskByToolCallId,
  findDerivedAgentTaskByToolCallId,
  findLatestRunningAgentTask,
} from "@/utils/chat/taskIdentity";
import PlanComposerBar from "./PlanComposerBar";
import AskUserQuestionCard from "@/components/Dialogue/AskUserQuestionCard";
import DesktopControlCard from "@/components/Dialogue/DesktopControlCard";
import { readDesktopStreamUrl } from "@/components/Dialogue/DesktopControlCard";
import { DESKTOP_CONTROL_PREVIEW_EVENT } from "@/services/desktopControl";
import {
  findLatestPendingAskUser,
  findLatestPendingDesktopControl,
  resolveHitlDockSlot,
} from "./hitlDockModel";
import {
  resolveHitlDockFromRows,
} from "./hitlDockFromRows";
import { hasPendingAskUserQuestion } from "./streamState";
import { getProductByType } from "@/utils/constants";
import { useMemoizedFn } from "ahooks";
import { cn } from "@/lib/utils";
import { confirm } from "@/components/ui/confirm-dialog";
import ChatWorkspaceLayout from "./ChatWorkspaceLayout";
import {
  Conversation,
  ConversationContent,
  ConversationScrollButton,
} from "@/components/ai-elements/conversation";
import ConversationTurnNavigator from "@/components/Dialogue/ConversationTurnNavigator";
import type { StickToBottomContext } from "use-stick-to-bottom";
import {
  Bot,
  ChartColumn,
  ClipboardCheck,
  ChevronUp,
  FolderOpen,
  LoaderCircle,
  PanelRightClose,
  PanelRightOpen,
} from "lucide-react";
import { useConversationStream } from "./useConversationStream";
import {
  canOpenTaskWorkspacePanel,
  cloneWorkspaceTask,
  getLatestRenderableTask,
  isCanvasPublishPreviewTask,
  isRunSqlPanelWorthy,
  resolveActionPanelVisibility,
  resolveTaskToolName,
  resolveWorkspaceCaption,
} from "./streamState";
import { useWorkspacePanels } from "./useWorkspacePanels";
import {
  decideWorkspaceTabCountChange,
  hasWorkspaceSurface,
  resolveAutoFollowTabKind,
  resolveTaskWorkspaceTarget,
  shouldAutoFollowWorkspaceTask,
} from "./workspaceTabSentinel";
import { identityKeys, readTaskIdentity } from "@/utils/chat/taskIdentity";
import {
  collectChatFileTasks,
  collectSessionFileTasks,
  collectWorkspaceFiles,
  buildSessionFileManifestTask,
  buildSidebarFileTasks,
  flattenTasksWithFiles,
  resolveWorkspaceFileByPathWithRefresh,
} from "@/components/ActionView/workspaceFiles";
import { collectSessionArtifactFiles } from "@/utils/markdownArtifacts";
import { getPrimaryTaskFile, getTaskFiles } from "@/utils/taskArtifacts";
import type { PanelItemType } from "@/components/ActionPanel";
import { selectLatestTurnPreviewFile } from "@/utils/workspacePreview";
import { useConversationProjection } from "@/conversation/data/useConversationProjection";
import { isTurnSummaryFirst } from "@/conversation/data/turnSummaryMode";
import { ConversationTurnView } from "@/conversation/render/ConversationTurnView";
import { conversationPlanFromState } from "@/conversation/render/ConversationRowView";
import {
  conversationUnitsToChatList,
  conversationUnitsToPlan,
  conversationUnitsToTaskList,
} from "@/conversation/render/rowsToChatItems";
import {
  isTurnRunSettled,
  type TurnRenderUnit,
} from "@/conversation/render/buildTurnRenderUnits";
import type { ConversationRow } from "@/conversation/protocol/rows";

type ChatViewApi = {
  openFile: (file: CHAT.TFile, chat?: CHAT.ChatItem) => void;
};

/** 试用次数用尽时的业务联系邮箱：集中在此，避免组件里散落硬编码。 */
const TOKEN_QUOTA_CONTACT_EMAIL = "liyang.1236@jd.com";

/**
 * 主会话行投影开关。
 *
 * 生产环境恒为开启；只有单测环境关闭，避免渲染组件时触发真实 SSE。
 * 不再提供运行时关闭开关——旧展示链已经删除，关掉就没有任何渲染源。
 */
const MAIN_SESSION_ROWS_ENABLED = import.meta.env?.MODE !== "test";

/**
 * 主会话首屏行投影覆盖的 run 数。长会话不再一次拉 100 个 run，
 * 超出的部分由“加载更早记录”按 run 游标逐页补齐。
 */
const MAIN_SESSION_ROWS_TAIL_RUNS = 12;

/**
 * 聊天内容的水平内边距。必须放在滚动容器**内层**（ConversationContent），
 * 而不是外层 Conversation —— use-stick-to-bottom 会在两者之间注入无类名的
 * 滚动 div，滚动条画在它身上；外层一旦有 padding，滚动条就距面板边缘 20px。
 *
 * `lg:` 以下清零沿用原移动端媒体查询规则；显式写 `px-0 md:px-0` 是为了让
 * tailwind-merge 清掉 Content 基类里的 `px-1` / `md:px-2`。
 */
function chatContentClassName(
  hasWorkspaceLayout: boolean,
  isFocusMode: boolean
): string {
  if (!hasWorkspaceLayout) {
    return "mx-auto w-full max-w-[860px] px-1 pb-6";
  }
  return isFocusMode ? "px-0 md:px-0 lg:px-3" : "px-0 md:px-0 lg:px-5";
}

function chatHeaderClassName(
  hasWorkspaceLayout: boolean,
  isFocusMode: boolean
): string {
  if (!hasWorkspaceLayout) {
    return "mb-3 min-h-[36px] px-1";
  }
  return isFocusMode ? "py-3.5 px-3" : "py-3.5 px-5";
}

function composerDockClassName(
  hasWorkspaceLayout: boolean,
  isFocusMode: boolean
): string {
  if (!hasWorkspaceLayout) {
    return "pb-5 pt-4";
  }
  return isFocusMode ? "pb-4 pt-3 px-2" : "pb-4 pt-3 px-4";
}

type Props = {
  inputInfo: CHAT.TInputInfo;
  inputDraft?: string;
  onInputDraftChange?: (draft: string) => void;
  product?: CHAT.Product;
  conversation: CHAT.ConversationHistory;
  readOnly?: boolean;
  onConversationChange: (
    conversationId: string,
    nextConversation: CHAT.ConversationHistory
  ) => void;
  onInputConsumed?: () => void;
  onTaskListChange?: (
    taskList: ReturnType<typeof collectSessionFileTasks>
  ) => void;
  sessionWorkspaceFiles?: CHAT.TFile[];
  /** workspace 清单是否已加载；加载后它是侧栏文件列表的唯一事实源。 */
  sessionWorkspaceFilesLoaded?: boolean;
  /**
   * 强制刷新会话产物清单，并返回刷新后的文件列表。
   *
   * 后台子 Agent 的 `file` 事件中继到的是父 run 的流，父 run 收尾后浏览器已不再
   * 读那条流，父会话内存目录里就没有它写出的文件；点开这类文件时必须等这次刷新
   * 返回后再判定，否则会把「还没刷新」写成「文件不存在」。
   */
  onEnsureSessionFiles?: () => Promise<CHAT.TFile[] | undefined>;
  onRefreshSessionFiles?: () => void;
  onTurnSettled?: () => void;
  onWorkspaceFilesChanged?: (sessionId: string, files: CHAT.TFile[]) => void;
  onWorkspaceFilesSync?: (sessionId: string) => void;
  onRequestRunReplay?: (requestId: string) => Promise<unknown> | void;
  onLoadMoreHistory?: () => Promise<void> | void;
  historyLoading?: boolean;
  onRegisterApi?: (api: ChatViewApi | null) => void;
  onOpenTaskFiles?: () => void;
  /** 沉浸模式变化：Home 用来收起/展开左侧会话栏 */
  onFocusModeChange?: (immersive: boolean) => void;
};

const getTaskStableKey = (task?: CHAT.Task) => {
  return getStableTaskIdentity(task);
};

const getFileSnapshot = (file: CHAT.TFile) =>
  [
    file.name,
    file.url,
    file.previewUrl,
    file.downloadUrl,
    file.type,
    file.size,
    file.missing,
    file.missingReason,
    file.resourceKey,
    file.mimeType,
    file.relativePath,
    file.originFileName,
  ]
    .map((value) => String(value ?? ""))
    .join("\u001f");

type SessionFileTaskSnapshotSource = {
  id?: string;
  messageId?: string;
  requestId?: string;
  messageType?: string;
  messageTime?: string;
};

const getSessionFileTaskSnapshot = (
  task: SessionFileTaskSnapshotSource,
  cache?: WeakMap<object, string>
) => {
  const cacheKey = task as object;
  const cached = cache?.get(cacheKey);
  if (cached !== undefined) {
    return cached;
  }
  const snapshot = [
    task.id,
    task.messageId,
    task.requestId,
    task.messageType,
    task.messageTime,
    getTaskFiles(task).map(getFileSnapshot).join("\u001e"),
  ]
    .map((value) => String(value ?? ""))
    .join("\u001f");
  cache?.set(cacheKey, snapshot);
  return snapshot;
};

const sameStringList = (previous: string[], next: string[]) =>
  previous.length === next.length &&
  previous.every((value, index) => value === next[index]);

/**
 * 按稳定身份回找**最新的**任务 —— 任务预览 tab 的渲染数据源。
 *
 * tab 只存 `taskKey` + 打开瞬间的兜底快照：流式过程中任务的 `resultMap` /
 * `artifactRefs` / `children` 一直在补全，用快照渲染会让预览停在打开那一刻
 * （旧的「动态」跟随没有这个问题，因为它每次都用宿主的最新任务重渲染）。
 *
 * 遍历顺序：`chatList` **倒序**（同一个 key 若跨轮重复出现，当前/最新那一轮优先）
 * → 再退到流式 `taskList`。两处都没有时才由调用方回退 `tab.fallbackTask`。
 */
const findTaskByStableKey = (
  chatList: CHAT.ChatItem[] | null | undefined,
  liveTaskList: PanelItemType[] | null | undefined,
  taskKey: string
): CHAT.Task | undefined => {
  if (!taskKey) {
    return undefined;
  }
  let hit: CHAT.Task | undefined;
  const walk = (task?: CHAT.Task | PanelItemType | null) => {
    if (!task || hit) {
      return;
    }
    if (getTaskStableKey(task as CHAT.Task) === taskKey) {
      hit = task as CHAT.Task;
      return;
    }
    const children = (task as CHAT.Task).children;
    if (Array.isArray(children)) {
      for (const child of children) {
        walk(child);
      }
    }
  };

  const chats = chatList || [];
  for (let index = chats.length - 1; index >= 0; index -= 1) {
    const chat = chats[index];
    // 派生层已包含事实层任务；只有尚未投影的轮次才回退遍历事实层，
    // 避免任务 tab 每次渲染都把两套任务树各走一遍。
    for (const group of chat.tasks || []) {
      for (const task of group || []) {
        walk(task);
      }
    }
    if (chat.conclusion) {
      walk(chat.conclusion);
    }
    if (hit) {
      return hit;
    }
  }

  const live = liveTaskList || [];
  for (let index = live.length - 1; index >= 0; index -= 1) {
    walk(live[index]);
    if (hit) {
      return hit;
    }
  }
  return hit;
};

type SessionFileTasks = ReturnType<typeof collectSessionFileTasks>;

type TaskTabLiveState = {
  chatList: CHAT.ChatItem[];
  taskList: PanelItemType[];
  workspaceStreamTask?: CHAT.Task;
};

type WorkspaceSessionSnapshot = {
  taskList: SessionFileTasks;
  plan?: CHAT.Plan;
  workspaceCaption: string;
  taskTabLiveState: TaskTabLiveState;
};

const MAX_KEPT_WORKSPACE_SESSIONS = 4;

const TaskTabLiveStateContext = createContext<TaskTabLiveState | null>(null);

/**
 * 收集同一轮的工具调用记录，供问数面板推导阶段条与尝试序号。
 * 实时 taskList 与派生 chatList 可能同时持有同一条任务，按 messageId/toolCallId 去重。
 */
function collectRunPeerTasks(
  chatList: CHAT.ChatItem[] | undefined,
  taskList: PanelItemType[] | undefined,
  current: PanelItemType | undefined
) {
  const requestId = String(
    (current as { requestId?: unknown } | undefined)?.requestId || ""
  );
  const out: PanelItemType[] = [];
  const seen = new Set<string>();
  const walk = (task?: PanelItemType | CHAT.Task | null) => {
    if (!task) {
      return;
    }
    const record = task as unknown as Record<string, unknown>;
    if (!requestId || String(record.requestId || "") === requestId) {
      const key = String(
        record.messageId || record.toolCallId || record.id || ""
      );
      if (!key || !seen.has(key)) {
        if (key) {
          seen.add(key);
        }
        out.push(task as PanelItemType);
      }
    }
    const children = (task as CHAT.Task).children;
    if (Array.isArray(children)) {
      children.forEach(walk);
    }
  };
  taskList?.forEach(walk);
  chatList?.forEach((chat) =>
    chat.tasks?.forEach((group) => group.forEach((task) => walk(task)))
  );
  return out.sort((left, right) => {
    const order = (task: PanelItemType) => {
      const record = task as unknown as Record<string, unknown>;
      return Number(record.messageOrder ?? record.taskOrder ?? record.messageTime ?? 0);
    };
    return order(left) - order(right);
  });
}

const WorkspaceSessionActivity = memo(function WorkspaceSessionActivity({
  active,
  children,
}: {
  active: boolean;
  children: React.ReactNode;
}) {
  return (
    <div
      className={cn("h-full min-h-0 w-full", !active && "hidden")}
      aria-hidden={!active}
    >
      {children}
    </div>
  );
});

const LiveTaskTabView = memo(function LiveTaskTabView({
  tab,
  sessionFileTasks,
}: {
  tab: WorkspaceTaskTab;
  sessionFileTasks: SessionFileTasks;
}) {
  const liveState = useContext(TaskTabLiveStateContext);
  const liveTask =
    (liveState &&
      findTaskByStableKey(
        liveState.chatList,
        liveState.taskList,
        tab.taskKey
      )) ||
    (liveState?.workspaceStreamTask &&
    getTaskStableKey(liveState.workspaceStreamTask) === tab.taskKey
      ? liveState.workspaceStreamTask
      : undefined) ||
    tab.fallbackTask;
  const peerTasks = useMemo(
    () => collectRunPeerTasks(liveState?.chatList, liveState?.taskList, liveTask),
    [liveState?.chatList, liveState?.taskList, liveTask]
  );
  return (
    <FilePreview
      key={`task-tab-${tab.taskKey}`}
      taskItem={liveTask}
      taskList={sessionFileTasks}
      peerTasks={peerTasks}
      className="h-full"
    />
  );
});

type AgentPreviewSource = {
  tool: CHAT.Task;
  chat: CHAT.ChatItem;
};

/**
 * 右侧 Agent tab 的唯一内容入口。
 *
 * tab 的身份来源可能是主会话，也可能是子会话面板里的孙 Agent 卡。后者不在
 * 当前主会话的 chatList 里，必须按 `previewIdentity.sourceSessionId` 去读
 * 对应会话的时间线；否则只能退回打开瞬间的快照，表现就是「历史身份缺失」。
 */
const AgentPreviewTab = memo(function AgentPreviewTab({
  tab,
  currentSource,
  currentSessionId,
  scrollScope,
  sessionArtifactFiles,
  onChangeFile,
  onChangeTask,
  onChangePlan,
  onOpenToolDiff,
  onOpenAgent,
  onOpenWorkspaceFiles,
}: {
  tab: WorkspaceAgentTab;
  currentSource: AgentPreviewSource | null;
  currentSessionId: string;
  scrollScope: string;
  sessionArtifactFiles?: CHAT.TFile[];
  onChangeFile: (file: CHAT.TFile, chat: CHAT.ChatItem) => void;
  onChangeTask: (task: CHAT.Task, chat: CHAT.ChatItem) => void;
  onChangePlan: () => void;
  onOpenToolDiff: OpenToolPreviewHandler;
  onOpenAgent: (
    task: CHAT.Task,
    chat: CHAT.ChatItem,
    identity?: AgentPreviewIdentity
  ) => void;
  onOpenWorkspaceFiles?: () => void;
}) {
  const sourceSessionId = tab.previewIdentity?.sourceSessionId || "";
  const externalSource = Boolean(sourceSessionId) && sourceSessionId !== currentSessionId;
  const sourceProjection = useConversationProjection(sourceSessionId, externalSource);
  const sourceChatList = useMemo(
    () =>
      externalSource
        ? conversationUnitsToChatList(sourceProjection.turns, sourceSessionId)
        : [],
    [externalSource, sourceProjection.turns, sourceSessionId]
  );
  const resolvedSource = useMemo<AgentPreviewSource | null>(() => {
    if (!externalSource) {
      return null;
    }
    for (let index = sourceChatList.length - 1; index >= 0; index -= 1) {
      const chat = sourceChatList[index];
      const tool =
        findDerivedAgentTaskByToolCallId(chat, tab.toolCallId)
        || findAgentTaskByToolCallId(chat, tab.toolCallId);
      if (tool) {
        return { tool, chat };
      }
    }
    return null;
  }, [externalSource, sourceChatList, tab.toolCallId]);
  const resolved = resolvedSource
    || currentSource
    || { tool: tab.fallbackTool, chat: tab.fallbackChat };
  const resolvedIdentity = resolveAgentPreviewIdentity({
    tab,
    resolvedTool: resolved.tool,
    resolvedChat: resolved.chat,
  });

  return (
    <AgentDetailPanel
      key={`agent-tab-${tab.toolCallId}`}
      tool={resolved.tool}
      chat={resolved.chat}
      previewChildSessionId={resolvedIdentity.childSessionId}
      previewChildRequestId={resolvedIdentity.childRequestId}
      embedded
      scrollRestoreKey={tab.key}
      scrollScope={scrollScope}
      sessionArtifactFiles={sessionArtifactFiles}
      changeActiveChat={(task, chat) => onChangeTask(task, chat)}
      changePlan={onChangePlan}
      changeFile={(file) => onChangeFile(file, resolved.chat)}
      onOpenToolDiff={(task, _chat, fileIndex, intent) =>
        onOpenToolDiff(task, resolved.chat, fileIndex, intent)}
      onOpenAgent={(task, chat) => {
        onOpenAgent(task, chat, {
          previewKind: "agent",
          ...buildAgentPreviewIdentity({
            task,
            chat,
            // 从子会话面板里继续点孙 Agent 时，当前宿主是子会话，
            // 优先使用当前 tab 解析出的 childSessionId，其次才是来源会话；
            // fallback 用错会让新 tab 回外层主会话扫卡，最终表现成“历史身份缺失”。
            fallbackSessionId: resolveAgentPreviewFallbackSessionId(
              currentSessionId,
              resolvedIdentity.childSessionId || sourceSessionId
            ),
          }),
        });
      }}
      onOpenWorkspaceFiles={onOpenWorkspaceFiles}
    />
  );
});

const ChatView: CuteType.FC<Props> = (props) => {
  const {
    inputInfo: inputInfoProp,
    inputDraft = "",
    onInputDraftChange,
    product,
    conversation,
    readOnly = false,
    onConversationChange,
    onInputConsumed,
    onTaskListChange,
    sessionWorkspaceFiles = [],
    sessionWorkspaceFilesLoaded = false,
    onEnsureSessionFiles,
    onRefreshSessionFiles,
    onTurnSettled,
    onWorkspaceFilesChanged,
    onWorkspaceFilesSync,
    onRequestRunReplay,
    onLoadMoreHistory,
    historyLoading = false,
    onRegisterApi,
    onOpenTaskFiles,
    onFocusModeChange,
  } = props;

  const isClusterConversation = conversation.collaborationMode === "cluster";
  const activeMainChat = conversation.chatList?.[conversation.chatList.length - 1];
  const activeMainRequestId = activeMainChat?.requestId || "";
  const mainProjectionSessionId = conversation.sessionId || conversation.id || "";
  const mainRowTailRuns = MAIN_SESSION_ROWS_TAIL_RUNS;
  const mainProjection = useConversationProjection(
    mainProjectionSessionId,
    MAIN_SESSION_ROWS_ENABLED && Boolean(mainProjectionSessionId),
    mainRowTailRuns,
    isTurnSummaryFirst() ? "summary" : "full"
  );
  const projectedTurnRequestIds = useMemo(
    () =>
      mainProjection.turns.map((unit) => {
        const ids = new Set<string>();
        if (unit.runId) {
          ids.add(unit.runId);
        }
        for (const row of unit.rows) {
          if (row.runId) {
            ids.add(row.runId);
          }
        }
        return [...ids];
      }),
    [mainProjection.turns]
  );
  const lastProjectedTurn = mainProjection.turns.at(-1);
  const lastProjectedTurnText = String(
    lastProjectedTurn?.userInput?.payload?.text ?? ""
  ).trim();
  const activeControlQuery = String(
    conversation.chatList?.at(-1)?.query ?? ""
  ).trim();
  // 收口必须看账本 run 状态：工具轮之间“当前行都完成”只是展示态，
  // 不是 run 结束，否则停止按钮会在每段助手正文结束时闪没。
  const canonicalRunSettled = Boolean(
    mainProjection.ready &&
      // 服务端 state 明确说还能停时，不能因为“当前行都完成了”提前收口；
      // 工具轮之间 loading/停止按钮必须继续存在。
      !mainProjection.sessionState?.control.canStop &&
      isTurnRunSettled(lastProjectedTurn) &&
      // 已知活跃 requestId 时必须由同一轮的行确认；文本相同只能用于
      // 没有 requestId 的恢复场景，否则重复发同一句提示词会误判上一轮已收口。
      (activeMainRequestId
        ? projectedTurnRequestIds.at(-1)?.includes(activeMainRequestId)
        : activeControlQuery && lastProjectedTurnText === activeControlQuery)
  );
  /**
   * follow 退役后，旧 chatList 的终态由 canonical 轮次回写。
   * 这里只做状态映射，不参与“这一轮是否结束”的判断。
   */
  const canonicalRunStatus: CHAT.RunStatus | undefined = lastProjectedTurn
    ? lastProjectedTurn.status === "RUNNING"
      ? "RUNNING"
      : lastProjectedTurn.outcome === "stopped"
        ? "STOPPED"
        : lastProjectedTurn.outcome === "failed" ||
            lastProjectedTurn.outcome === "incomplete"
          ? "FAILED"
          : lastProjectedTurn.outcome === "waiting_input"
            ? "WAITING_INPUT"
            : "SUCCESS"
    : undefined;
  /**
   * 名册 / Agent tab / 文件任务唯一读取这份行派生列表。
   *
   * <p>它不再消费 `conversation.chatList` 里的旧任务树：控制流仍负责状态、
   * 停止和 HITL 提交，但“这一轮有哪些任务”只由 canonical 行回答。</p>
   */
  const visibleChatList = useMemo(
    () => {
      const rows = conversationUnitsToChatList(
        mainProjection.turns,
        mainProjectionSessionId
      );
      const metaByRequestId = new Map(
        (conversation.chatList || [])
          .filter((chat) => chat.requestId)
          .map((chat) => [chat.requestId, chat])
      );
      return rows.map((row) => {
        const meta = metaByRequestId.get(row.requestId);
        if (!meta) {
          return row;
        }
        return {
          ...row,
          contextUsage: meta.contextUsage ?? row.contextUsage,
          agentType: meta.agentType ?? row.agentType,
          backgroundWake: meta.backgroundWake ?? row.backgroundWake,
          runKind: meta.runKind ?? row.runKind,
          runDurationMs: meta.runDurationMs ?? row.runDurationMs,
          runTimingSource: meta.runTimingSource ?? row.runTimingSource,
        };
      });
    },
    [conversation.chatList, mainProjection.turns, mainProjectionSessionId]
  );
  const taskList = useMemo(
    () => conversationUnitsToTaskList(mainProjection.turns),
    [mainProjection.turns]
  );
  const workspaceStreamTask = useMemo(() => {
    for (let index = visibleChatList.length - 1; index >= 0; index -= 1) {
      const task = getLatestRenderableTask(visibleChatList[index]);
      if (task) {
        return cloneWorkspaceTask(task);
      }
    }
    return undefined;
  }, [visibleChatList]);
  const plan = useMemo(
    () =>
      conversationPlanFromState(mainProjection.sessionState?.plan) ??
      conversationUnitsToPlan(mainProjection.turns),
    [mainProjection.sessionState?.plan, mainProjection.turns]
  );
  const showAction = useMemo(
    () => resolveActionPanelVisibility({ taskList }),
    [taskList]
  );
  const workspaceCaption =
    resolveWorkspaceCaption(workspaceStreamTask, mainProjection.streaming) ?? "";
  const [workspaceOpenRequested, setWorkspaceOpenRequested] = useState(false);
  /** 打开工作区前缓存要点的文件，避免 ActionView 未挂载时 setFilePreview 丢失 */
  const [pendingPreviewFile, setPendingPreviewFile] = useState<CHAT.TFile>();
  /**
   * 工具卡推来的 `CodeViewerSource` tab（Stage 4）。
   *
   * 与 `pendingPreviewFile` 同一个理由：ActionView 可能还没挂载，先把要开的 source
   * 暂存在父级，挂载后消费一次再清空。
   */
  const [pendingSourceTab, setPendingSourceTab] = useState<ToolPreviewSource | null>(
    null
  );
  /**
   * 待挂载的子智能体 tab（时间线工具卡 / 右上角「智能体」面板 / 目录推来）。
   *
   * 与 `pendingPreviewFile` / `pendingSourceTab` 同一套挂载机制：ActionView 可能
   * 还没挂载（工作区收起），先把要开的 tab 暂存在父级，挂载后消费一次再清空。
   */
  const [pendingAgentTab, setPendingAgentTab] =
    useState<OpenAgentTabPayload | null>(null);
  /** 待挂载的子智能体目录 tab（单例，与 pendingAgentTab 同机制） */
  const [pendingAgentDirectory, setPendingAgentDirectory] = useState(false);
  /** 待挂载的会话轨迹 tab（会话树节点点来） */
  const [pendingSessionTab, setPendingSessionTab] = useState<OpenSessionTabPayload | null>(
    null
  );
  /** 待挂载的工作区首页 tab（头部展开按钮推来） */
  const [pendingWorkspaceHome, setPendingWorkspaceHome] = useState(false);
  /** 待挂载的任务预览 tab（点工具卡推来，代替旧的「动态」跟随） */
  const [pendingTaskTab, setPendingTaskTab] = useState<OpenTaskTabPayload | null>(
    null
  );
  /** 待挂载的桌面控制预览 tab（与文件 / 任务 tab 同一套挂载机制） */
  const [pendingDesktopTab, setPendingDesktopTab] =
    useState<OpenDesktopTabPayload | null>(null);
  const workspaceSessionKey = conversation.sessionId || conversation.id;
  const pendingWorkspaceOwnerRef = useRef("");
  const pendingForCurrentWorkspace =
    pendingWorkspaceOwnerRef.current === workspaceSessionKey;
  const activePendingPreviewFile = pendingForCurrentWorkspace
    ? pendingPreviewFile
    : undefined;
  const activePendingSourceTab = pendingForCurrentWorkspace
    ? pendingSourceTab
    : null;
  const activePendingAgentTab = pendingForCurrentWorkspace
    ? pendingAgentTab
    : null;
  const activePendingAgentDirectory =
    pendingForCurrentWorkspace && pendingAgentDirectory;
  const activePendingSessionTab = pendingForCurrentWorkspace
    ? pendingSessionTab
    : null;
  const activePendingWorkspaceHome =
    pendingForCurrentWorkspace && pendingWorkspaceHome;
  const activePendingTaskTab = pendingForCurrentWorkspace
    ? pendingTaskTab
    : null;
  const activePendingDesktopTab = pendingForCurrentWorkspace
    ? pendingDesktopTab
    : null;
  /**
   * 最近使用的工作区实例。ActionView 用会话 ID 作为稳定身份，避免切回同一
   * 会话时重建 HTML iframe；超出上限的旧会话才真正释放内存。
   */
  const [workspaceActivityKeys, setWorkspaceActivityKeys] = useState<string[]>(
    []
  );
  const workspaceSnapshotsRef = useRef<Map<string, WorkspaceSessionSnapshot>>(
    new Map()
  );
  /**
   * 工作区「最后一个真实 tab 被关掉」的哨兵。
   *
   * ActionView 挂载后会立刻上报一次 tab 数，首次必然是 0 —— 因为 pending tab 的
   * 消费 effect 与上报 effect 在同一次提交里，上报读到的还是旧 state。所以
   * **首次 0 不能当关闭命令**，只有真的经历过 `>0` 之后再回到 0 才算「关光了」。
   */
  const hadWorkspaceTabsRef = useRef(false);
  /**
   * 每个会话最后一次上报的真实 tab 数。会话切换时直接读对应的 key，
   * 避免沿用上一会话的 true/false 状态，也能在 ActionView 恢复缓存前就决定布局。
   */
  const [workspaceTabCounts, setWorkspaceTabCounts] = useState<
    Record<string, number>
  >({});
  const workspaceHasTabs = Boolean(
    workspaceTabCounts[workspaceSessionKey] ??
      readWorkspaceTabState(workspaceSessionKey).tabs.length
  );
  /** 流式「自动跟随」已经为哪个任务自动开过 tab：同一个任务只自动开一次 */
  const lastAutoFollowTaskKeyRef = useRef("");
  /**
   * 本轮里用户是否手动关过工作区。
   *
   * 关过之后流式自动跟随不再把工作区弹回来（否则用户刚关掉，下一个工具事件就
   * 又拉开一个面板）；新一轮开始时复位。
   */
  const userClosedWorkspaceRef = useRef(false);
  /** 头部「智能体」面板形态：默认收起为胶囊，避免常驻面板遮挡消息；输入框徽标可强制展开 */
  const [agentsPanelVariant, setAgentsPanelVariant] =
    useState<AgentsPanelVariant>("mini");
  /** 已自动开过详情 tab 的子 Agent toolCallId：同一条只自动开一次，不覆盖用户手动关闭 */
  const autoOpenedAgentRef = useRef("");
  const lastAutoOpenedDesktopControlRef = useRef("");
  const [composerDraft, setComposerDraft] = useState<string | null>(null);
  /**
   * 刚撤销的轮次只在本地隐藏：撤销不删账本，行投影会把它重新读回来。
   * 切到另一个会话时清空，和旧链“只改当前会话 chatList”的语义一致。
   */
  const [undoneTurnId, setUndoneTurnId] = useState("");
  const lastTurnKeyRef = useRef("");
  const [autoSubmitMessage, setAutoSubmitMessage] = useState<{
    id: number;
    text: string;
  } | null>(null);
  const autoSubmitMessageIdRef = useRef(0);
  const {
    isLeftCollapsed,
    isRightCollapsed,
    isFocusMode,
    setIsRightCollapsed,
    toggleLeftPanel,
    collapseRightPanel,
    toggleFocusMode,
    exitFocusMode,
    handleLayoutChange,
    workspaceRef,
    groupRef,
    notifyResizeEnd,
  } = useWorkspacePanels();
  // Streaming snapshots arrive more often than a user can read. Keep the live
  // header/workspace state responsive while allowing the transcript to render
  // at a lower priority during heavy updates and panel resizing.
  const conversationListSnapshot = useMemo(
    () => ({
      id: conversation.id,
      chatList: visibleChatList
    }),
    [visibleChatList, conversation.id]
  );
  const deferredConversationList = useDeferredValue(conversationListSnapshot);
  const deferredChatList =
    deferredConversationList.id === conversation.id
      ? deferredConversationList.chatList
      : visibleChatList;
  const canOpenConversationFiles =
    visibleChatList.length > 0;
  const openTaskReview = useMemoizedFn(
    (sessionId: string, requestIds: string[]) => {
      if (!sessionId) return;
      const params = new URLSearchParams({ sessionId });
      if (requestIds.length) {
        params.set("requestIds", requestIds.join(","));
      }
      if (typeof window !== "undefined") {
        window.location.assign(`/task-review?${params.toString()}`);
      }
    }
  );

  // 工作区的打开、任务选择和文件预览与对话流是两套生命周期。这里保留
  // conversation 的最新快照，同时允许 ActionView 尚未挂载时暂存一次文件预览。
  useEffect(() => {
    onFocusModeChange?.(isFocusMode);
  }, [isFocusMode, onFocusModeChange]);
  const conversationKey = conversation.sessionId || conversation.id;
  useEffect(() => {
    setUndoneTurnId("");
  }, [conversationKey]);
  const actionViewRef = ActionView.useActionView();
  const lastAutoOpenedCanvasPreviewKeyRef = useRef("");
  const lastAutoOpenedSessionPreviewRef = useRef("");
  const autoOpenedDataQueryTurnRef = useRef<{ turnKey: string; count: number }>({
    turnKey: "",
    count: 0,
  });
  const [replayLoadingIds, setReplayLoadingIds] = useState<Set<string>>(
    () => new Set()
  );
  const {
    setActiveRunState,
    loading: streamLoading,
    stopActiveRun,
    injectActiveRun,
    sendMessage,
    undoLastUserTurn,
  } = useConversationStream({
    conversation,
    readOnly,
    onConversationChange,
    onPrepareStreamingWorkspace: () => {
      // 新一轮开始：清掉上一轮遗留的「待打开」意图，但**不**动已经开着的 tab
      // （用户的 tab 选择是显式操作，不该被新一轮流式冲掉）。
      // 旧的「工作区恢复自动跟随」已随「动态」伪模式删除 —— 现在只有用户点工具卡
      // 才会开任务预览 tab，新一轮不会再自动抢工作区焦点。
      setPendingPreviewFile(undefined);
      setPendingAgentTab(null);
      setPendingAgentDirectory(false);
      setPendingSessionTab(null);
      setPendingWorkspaceHome(false);
      setPendingTaskTab(null);
      setPendingDesktopTab(null);
      // 新一轮开始，「用户已关闭工作区」的记忆与自动跟随的去重键都归零 ——
      // 自动跟随按轮生效，上一轮的手动关闭不该管住下一轮。
      userClosedWorkspaceRef.current = false;
      lastAutoFollowTaskKeyRef.current = "";
      lastAutoOpenedCanvasPreviewKeyRef.current = "";
    },
    onTokenUseUp: () => {
      confirm({
        title: "您的试用次数已用尽",
        content: `如需额外申请，请联系 ${TOKEN_QUOTA_CONTACT_EMAIL}`,
        okText: "我知道了",
        alertOnly: true,
      });
    },
    onTurnSettled: () => {
      onRefreshSessionFiles?.();
      onTurnSettled?.();
    },
    onWorkspaceFilesChanged,
    onWorkspaceFilesSync,
    canonicalRunSettled,
    canonicalRunStatus,
  });

  const requestReplay = useCallback(
    async (requestId: string) => {
      if (!onRequestRunReplay || !requestId || replayLoadingIds.has(requestId)) {
        return;
      }
      setReplayLoadingIds((previous) => {
        const next = new Set(previous);
        next.add(requestId);
        return next;
      });
      try {
        await onRequestRunReplay(requestId);
      } finally {
        setReplayLoadingIds((previous) => {
          const next = new Set(previous);
          next.delete(requestId);
          return next;
        });
      }
    },
    [onRequestRunReplay, replayLoadingIds]
  );

  useEffect(() => subscribeSessionRunSubmitted((detail) => {
    if (detail.sessionId === (conversation.sessionId || conversation.id)) {
      onTurnSettled?.();
    }
  }), [conversation.id, conversation.sessionId, onTurnSettled]);

  useEffect(() => {
    // 会话 ID 变化意味着旧的流式草稿、数据加载状态和工作区展开状态都不再
    // 属于当前会话；这里只重置本组件持有的瞬时状态，历史内容由父状态提供。
    const cachedHasTabs =
      readWorkspaceTabState(workspaceSessionKey).tabs.length > 0;
    setWorkspaceOpenRequested(false);
    setIsRightCollapsed(false);
    setPendingAgentTab(null);
    setPendingAgentDirectory(false);
    setPendingSessionTab(null);
    setPendingWorkspaceHome(false);
    setPendingTaskTab(null);
    setPendingDesktopTab(null);
    // 「待打开」意图都是**瞬时**的，不跨会话 —— 流式自动跟随会写 pendingPreviewFile，
    // 不清掉的话切会话时可能把上一个会话的文件带过来。
    setPendingPreviewFile(undefined);
    pendingWorkspaceOwnerRef.current = "";
    // ActionView 实例会保活；切回已有工作区的会话时，从 tab 缓存恢复面板状态。
    hadWorkspaceTabsRef.current = cachedHasTabs;
    userClosedWorkspaceRef.current = false;
    lastAutoFollowTaskKeyRef.current = "";
    lastAutoOpenedCanvasPreviewKeyRef.current = "";
    lastAutoOpenedSessionPreviewRef.current = "";
    lastAutoOpenedDesktopControlRef.current = "";
    autoOpenedDataQueryTurnRef.current = { turnKey: "", count: 0 };
  }, [setIsRightCollapsed, workspaceSessionKey]);

  useEffect(() => {
    if (!workspaceSessionKey) return;
    setWorkspaceActivityKeys((previous) => {
      if (previous.includes(workspaceSessionKey)) {
        return previous;
      }
      // 保持首次访问顺序稳定。把当前会话移到数组首位会在 DOM 里重排节点，
      // iframe 一旦被移动就会重新加载，恰好抵消保活效果。
      return [...previous, workspaceSessionKey].slice(
        -MAX_KEPT_WORKSPACE_SESSIONS
      );
    });
  }, [workspaceSessionKey]);

  useEffect(() => {
    const retained = new Set(workspaceActivityKeys);
    if (workspaceSessionKey) retained.add(workspaceSessionKey);
    for (const key of workspaceSnapshotsRef.current.keys()) {
      if (!retained.has(key)) {
        workspaceSnapshotsRef.current.delete(key);
      }
    }
  }, [workspaceActivityKeys, workspaceSessionKey]);

  // 任务预览 tab 不需要在这里「刷新快照」：tab 只存 `taskKey`，实时任务由
  // `renderTaskTab` 在渲染时从最新 chatList / taskList 回找（旧实现靠一段
  // refreshTask 把 activeTask 快照 patch 回来，随「动态」伪模式一起删掉了）。

  const openRightWorkspace = useMemoizedFn(() => {
    const sessionFiles = onEnsureSessionFiles?.() ?? Promise.resolve(undefined);
    // 用户显式打开 → 解除「本轮已手动关闭」的记忆，自动跟随可以重新生效。
    userClosedWorkspaceRef.current = false;
    setWorkspaceOpenRequested(true);
    setIsRightCollapsed(false);
    return sessionFiles;
  });

  /**
   * 收起整个工作区（最后一个真实 tab 被关掉 / 用户点关闭）。
   *
   * 必须同时复位 `hadWorkspaceTabsRef`：ActionView 会随工作区卸载，下次打开时
   * 是全新的空 tab 列表，首次上报的 0 不能被当成「又关光了」。
   *
   * 并记下「用户手动关过」：本轮内流式自动跟随不再把工作区弹回来。
   */
  const collapseWorkspace = useMemoizedFn(() => {
    hadWorkspaceTabsRef.current = false;
    userClosedWorkspaceRef.current = true;
    setWorkspaceOpenRequested(false);
    collapseRightPanel();
  });

  /**
   * 清空所有「待打开」意图。
   *
   * 同一时刻只允许一个 pending 意图 —— 否则 ActionView 挂载时会一次消费多个，
   * 连着开出两个 tab（例如打开工具 diff 时又冒出之前排队的任务 tab）。
   * 每个 open handler 先调这里，再写入自己那一个意图。
   */
  const resetPendingOpenIntents = useMemoizedFn(() => {
    setPendingPreviewFile(undefined);
    setPendingSourceTab(null);
    setPendingAgentTab(null);
    setPendingAgentDirectory(false);
    setPendingSessionTab(null);
    setPendingWorkspaceHome(false);
    setPendingTaskTab(null);
    setPendingDesktopTab(null);
    pendingWorkspaceOwnerRef.current = "";
  });

  /**
   * 点工具卡文件名 chip 的统一入口（Stage 4）。
   *
   * 一律在侧栏 ActionView 里**新增 / 切换一个 tab**（patch、文件、子智能体详情
   * 共用同一条 tab 栏，对齐 ZCode），而不是替换右侧单一面板 —— 这样从子智能体
   * 详情里点文件不会再顶掉详情，也不需要「返回子 Agent」这条回退路径。
   */
  const openToolDiffPanel = useMemoizedFn(
    async (
      task: CHAT.Task,
      chat?: CHAT.ChatItem,
      fileIndex?: number,
      intent: ToolPreviewIntent = "detail"
    ) => {
      const request = buildToolPreviewSource(task, fileIndex, intent);
      if (!request) return;

      resetPendingOpenIntents();
      pendingWorkspaceOwnerRef.current = workspaceSessionKey;
      setActiveRunState({
        status: chat?.metrics?.status,
        finishedAt: chat?.finishedAt,
      });

      // 工具卡上的文件只要能映射到真实会话产物，就打开完整文件 tab。
      // 子 Agent 的源码 tab 没有独立的工作区挂载上下文，曾经表现为点文件后
      // 仍停在子 Agent 预览；统一走文件 tab 后，主/子 Agent 行为一致。
      // 点文件名 chip 才是「打开这个文件」；点内联展开按钮看的是片段 / 差异，
      // 不能并进整文件 tab，否则两类点击又变成同一个结果。
      const wantsFile =
        intent === "file" &&
        (request.source.type === "text" || request.source.type === "file");
      // 内存目录没命中不代表文件不存在：后台子 Agent 的产物只存在于服务端聚合清单。
      // 先打开工作区并等这次强制刷新返回，再决定是开文件还是给降级提示。
      const artifact = wantsFile
        ? await resolveWorkspaceFileByPathWithRefresh(
          sessionArtifactFiles,
          request.path,
          openRightWorkspace,
          { attempts: 3, retryDelayMs: 180 }
        )
        : undefined;
      if (artifact && !artifact.missing) {
        changeFile(artifact, chat);
        return;
      }

      // `source` 是 file 且能映射到会话产物时，ActionView 会把它并进同 key 的文件
      // tab；否则作为独立 source tab 打开。
      // 命中判定里没走过刷新（非文件意图）时才需要显式打开工作区。
      if (!wantsFile) {
        openRightWorkspace();
      }
      setPendingSourceTab(request);
    }
  );

  /**
   * 打开一个子智能体的详情 tab（时间线工具卡 / 右上角「智能体」面板 / 目录共用）。
   *
   * 子智能体详情从「独占面板」改为「工作区 tab」：与文件预览同一套挂载机制，
   * 多个子智能体可以并存、可来回切，不会再互相顶掉。
   */
  const openAgentPanel = useMemoizedFn(
    (task: CHAT.Task, chat: CHAT.ChatItem, identityOverride?: AgentPreviewIdentity) => {
      const toolCallId =
        identityKeys(readTaskIdentity(task))[0] || task.id || task.messageId || "";
      if (!toolCallId) {
        return;
      }
      const openIdentity = buildAgentPreviewIdentity({
        task,
        chat,
        fallbackSessionId: conversation.sessionId,
      });
      const display = resolveSubAgentDisplay(task);
      const previewIdentity: AgentPreviewIdentity = {
        previewKind: "agent",
        ...openIdentity,
        toolCallId: toolCallId || openIdentity.toolCallId,
        ...identityOverride,
      };
      resetPendingOpenIntents();
      pendingWorkspaceOwnerRef.current = workspaceSessionKey;
      setPendingAgentTab({
        toolCallId,
        title: display.description || display.subagentType || "子智能体",
        subagentType: display.subagentType,
        runInBackground: display.runInBackground,
        previewIdentity,
        tool: task,
        chat,
      });
      openRightWorkspace();
      setActiveRunState({
        status: chat.metrics?.status,
        finishedAt: chat.finishedAt,
      });
    }
  );

  /** 打开子智能体目录 tab（右上角「智能体」面板页脚 / 徽标入口） */
  const openSubAgentDirectory = useMemoizedFn(() => {
    resetPendingOpenIntents();
    openRightWorkspace();
    pendingWorkspaceOwnerRef.current = workspaceSessionKey;
    setPendingAgentDirectory(true);
  });

  /** 会话树节点点击：打开独立的会话轨迹 tab，不再伪装成 Agent 派发卡。 */
  const openSessionPreview = useMemoizedFn(
    (session: ConversationSessionItem) => {
      if (!session.sessionId) {
        return;
      }
      resetPendingOpenIntents();
      openRightWorkspace();
      pendingWorkspaceOwnerRef.current = workspaceSessionKey;
      setPendingSessionTab({
        sessionId: session.sessionId,
        title: session.title || session.latestQueryText || "会话预览",
      });
    }
  );

  /** 头部展开按钮：有旧 tab 就恢复，没有则打开工作区首页。 */
  const openWorkspaceFromHeader = useMemoizedFn(() => {
    const cachedHasTabs =
      readWorkspaceTabState(workspaceSessionKey).tabs.length > 0;
    if (workspaceHasTabs || cachedHasTabs) {
      openRightWorkspace();
      return;
    }
    resetPendingOpenIntents();
    openRightWorkspace();
    pendingWorkspaceOwnerRef.current = workspaceSessionKey;
    setPendingWorkspaceHome(true);
  });

  /**
   * 点工具卡 → 开一个「任务预览 tab」（原「动态」跟随）。
   *
   * 与文件 / 子智能体详情同一套挂载机制：同一个任务重复点开只切前台不新增 tab，
   * 且不再有一个叫「动态」的空面板常驻右侧。
   */
  const changeTask = useMemoizedFn((task: CHAT.Task, chat?: CHAT.ChatItem) => {
    // Structured data / 子智能体 JSON 观察值当前不渲染，禁止打开空白右侧面板。
    if (!canOpenTaskWorkspacePanel(task)) {
      return;
    }
    const primaryFile = getPrimaryTaskFile(task);
    const target = resolveTaskWorkspaceTarget({
      messageType: task.messageType,
      resultMessageType: resolveTaskResultMap(task).messageType,
      toolName: resolveTaskToolName(task),
      hasPrimaryFile: Boolean(primaryFile),
    });
    if (target === "file" && primaryFile) {
      changeFile(primaryFile, chat);
      return;
    }
    const taskKey = getTaskStableKey(task);
    if (!taskKey) {
      return;
    }
    resetPendingOpenIntents();
    pendingWorkspaceOwnerRef.current = workspaceSessionKey;
    setPendingTaskTab({
      taskKey,
      // 文件类任务的标题取自 primary file（`resolvePreviewTitle` 的 file 分支
      // 需要它），工具类任务取工具名 —— 不要直接把 messageType 暴露给用户。
      title:
        resolvePreviewTitle(task, primaryFile) ||
        task.messageType ||
        "任务",
      task,
    });
    openRightWorkspace();
    setActiveRunState({
      status: chat?.metrics?.status,
      finishedAt: chat?.finishedAt,
    });
  });

  const changeFile = useMemoizedFn((file: CHAT.TFile, chat?: CHAT.ChatItem) => {
    // 只打开右侧预览 tab；左侧文件管理仅由「查看当前会话的文件」入口进入
    openRightWorkspace();
    setActiveRunState({
      status: chat?.metrics?.status,
      finishedAt: chat?.finishedAt,
    });
    // 只写父级 pending，由当前会话自己的 ActionView 消费。不能在会话切换的
    // 提交间隙直接调 ref：那一刻 ref 仍可能指向上一个会话的工作区。
    resetPendingOpenIntents();
    pendingWorkspaceOwnerRef.current = workspaceSessionKey;
    setPendingPreviewFile(file);
  });

  const clearPendingPreviewFile = useMemoizedFn(() => {
    setPendingPreviewFile(undefined);
  });

  useEffect(() => {
    if (!streamLoading || !workspaceStreamTask) {
      return;
    }
    if (!isCanvasPublishPreviewTask(workspaceStreamTask)) {
      return;
    }
    const files = getTaskFiles(workspaceStreamTask);
    const file = files[0];
    if (!file) {
      return;
    }
    const key =
      file.relativePath ||
      file.url ||
      file.downloadUrl ||
      getStableTaskIdentity(workspaceStreamTask);
    if (!key || lastAutoOpenedCanvasPreviewKeyRef.current === key) {
      return;
    }
    lastAutoOpenedCanvasPreviewKeyRef.current = key;
    const liveChat =
      visibleChatList[visibleChatList.length - 1];
    changeFile(file, liveChat);
  }, [changeFile, streamLoading, visibleChatList, workspaceStreamTask]);

  /**
   * 历史会话首次进入时，等文件清单到达后自动打开最新一轮的最终展示文件。
   *
   * 文件请求与聊天首屏并行；这里只消费已经到达的清单，不会反向阻塞聊天。
   * 已恢复旧标签、用户已手动关闭工作区或正在实时跟随时都不抢焦点。
   */
  useEffect(() => {
    if (
      streamLoading ||
      !workspaceSessionKey ||
      !sessionWorkspaceFiles.length ||
      workspaceHasTabs ||
      userClosedWorkspaceRef.current
    ) {
      return;
    }
    const latestTurnRequestIds = projectedTurnRequestIds.at(-1) || [];
    const file = selectLatestTurnPreviewFile(
      sessionWorkspaceFiles,
      latestTurnRequestIds
    );
    if (!file) {
      return;
    }
    const fileKey =
      file.resourceKey || file.relativePath || file.url || file.name;
    const intentKey = `${workspaceSessionKey}::${fileKey}`;
    if (lastAutoOpenedSessionPreviewRef.current === intentKey) {
      return;
    }
    lastAutoOpenedSessionPreviewRef.current = intentKey;
    changeFile(file, visibleChatList.at(-1));
  }, [
    changeFile,
    projectedTurnRequestIds,
    sessionWorkspaceFiles,
    streamLoading,
    userClosedWorkspaceRef,
    visibleChatList,
    workspaceHasTabs,
    workspaceSessionKey,
  ]);

  useEffect(() => {
    onRegisterApi?.({ openFile: changeFile });
    return () => onRegisterApi?.(null);
  }, [changeFile, onRegisterApi]);

  const changePlan = useMemoizedFn(() => {
    openRightWorkspace();
    actionViewRef.current?.openPlanView();
  });

  const closeMobileWorkspace = useMemoizedFn(() => {
    setPendingAgentTab(null);
    setPendingAgentDirectory(false);
    setPendingSessionTab(null);
    setPendingWorkspaceHome(false);
    // 手动关闭必须清掉 pending：否则下一次 ActionView 挂载会把这条旧意图
    // 再消费一遍，工作区「自己」又弹回来。
    setPendingTaskTab(null);
    setPendingDesktopTab(null);
    setPendingPreviewFile(undefined);
    collapseWorkspace();
    if (isFocusMode) {
      exitFocusMode();
    }
  });

  const closeActionView = useMemoizedFn(() => {
    if (isFocusMode) {
      exitFocusMode();
      return;
    }
    setPendingWorkspaceHome(false);
    setPendingTaskTab(null);
    setPendingDesktopTab(null);
    setPendingPreviewFile(undefined);
    collapseWorkspace();
  });

  useEffect(() => {
    if (readOnly) {
      return;
    }
    if (inputInfoProp.message?.length !== 0) {
      sendMessage(inputInfoProp);
      onInputConsumed?.();
    }
  }, [inputInfoProp, onInputConsumed, readOnly, sendMessage]);

  const handleUndoLastTurn = useMemoizedFn(() => {
    if (loading) {
      return;
    }
    confirm({
      title: "撤销上一轮对话？",
      content: "将删除最后一轮问答，并把你的问题填回输入框以便修改后重发。",
      okText: "撤销",
      cancelText: "取消",
      onOk: () => {
        const query = undoLastUserTurn();
        if (query) {
          setComposerDraft(query);
        }
        if (lastTurnKeyRef.current) {
          setUndoneTurnId(lastTurnKeyRef.current);
        }
      },
    });
  });

  const clearComposerDraft = useMemoizedFn(() => {
    setComposerDraft(null);
  });

  const loading = streamLoading;

  const currentProduct = useMemo(() => {
    return getProductByType(conversation.productType || product?.type);
  }, [conversation.productType, product?.type]);

  const sessionFileManifestTask = useMemo(
    () => buildSessionFileManifestTask(sessionWorkspaceFiles),
    [sessionWorkspaceFiles]
  );

  // 会话级文件任务：跨多轮累计，避免新请求清空侧栏文件列表
  const sessionFileTasksCacheRef = useRef<{
    conversationId: string;
    tasks: SessionFileTasks;
    snapshots: string[];
    taskSnapshots: WeakMap<object, string>;
    chatTasks: WeakMap<object, PanelItemType[]>;
    liveTaskList?: PanelItemType[];
    liveTasks: PanelItemType[];
  }>({
    conversationId: "",
    tasks: [],
    snapshots: [],
    taskSnapshots: new WeakMap(),
    chatTasks: new WeakMap(),
    liveTasks: [],
  });
  const sessionFileTasks = useMemo(() => {
    const cache = sessionFileTasksCacheRef.current;
    if (cache.conversationId !== workspaceSessionKey) {
      cache.conversationId = workspaceSessionKey;
      cache.chatTasks = new WeakMap();
      cache.taskSnapshots = new WeakMap();
      cache.liveTaskList = undefined;
      cache.liveTasks = [];
      cache.tasks = [];
      cache.snapshots = [];
    }

    const cacheableTasks = new WeakSet<object>();
    if (sessionFileManifestTask) {
      cacheableTasks.add(sessionFileManifestTask as object);
    }
    const chatTaskGroups: PanelItemType[][] = [];
    const lastChatIndex = visibleChatList.length - 1;
    if (!sessionWorkspaceFilesLoaded) {
      visibleChatList.forEach((chat, chatIndex) => {
        let chatTasks = cache.chatTasks.get(chat);
        if (!chatTasks) {
          chatTasks = collectChatFileTasks(chat);
          cache.chatTasks.set(chat, chatTasks);
        }
        chatTaskGroups.push(chatTasks);
        if (chatIndex !== lastChatIndex) {
          chatTasks.forEach((task) => cacheableTasks.add(task as object));
        }
      });
    }
    if (cache.liveTaskList !== taskList) {
      cache.liveTaskList = taskList;
      cache.liveTasks = flattenTasksWithFiles(taskList);
    }
    const next = buildSidebarFileTasks({
      manifestTask: sessionFileManifestTask,
      chatTaskGroups,
      liveTasks: cache.liveTasks,
      workspaceLoaded: sessionWorkspaceFilesLoaded,
    });

    // 历史轮次的任务快照只受文件内容影响，按任务引用缓存；活动轮 / 流式任务每帧重算。
    const nextSnapshots = next.map((task) =>
      getSessionFileTaskSnapshot(
        task,
        cacheableTasks.has(task as object) ? cache.taskSnapshots : undefined
      )
    );
    if (
      cache.conversationId === workspaceSessionKey &&
      sameStringList(cache.snapshots, nextSnapshots)
    ) {
      return cache.tasks;
    }
    cache.tasks = next;
    cache.snapshots = nextSnapshots;
    return next;
  }, [
    visibleChatList,
    workspaceSessionKey,
    sessionFileManifestTask,
    sessionWorkspaceFilesLoaded,
    taskList,
  ]);

  useEffect(() => {
    // 侧栏「会话文件」消费会话级任务，而非仅当前轮 taskList
    onTaskListChange?.(sessionFileTasks || []);
  }, [sessionFileTasks, onTaskListChange]);

  // 会话级产物表：终答 Markdown 相对引用（report.md）跨轮可解析
  const sessionArtifactFilesCacheRef = useRef<{
    conversationId: string;
    files: CHAT.TFile[];
    snapshots: string[];
    chatFiles: WeakMap<object, CHAT.TFile[]>;
  }>({
    conversationId: "",
    files: [],
    snapshots: [],
    chatFiles: new WeakMap(),
  });
  /**
   * StickToBottom 的 context：消息导航跳转前要 `stopScroll()` 解锁吸底，
   * 否则跳转后会被吸底逻辑拉回底部（`plans/030` 风险 R1）。
   */
  const conversationContextRef = useRef<StickToBottomContext | null>(null);

  const sessionArtifactFiles = useMemo(() => {
    const merged: CHAT.TFile[] = [];
    const seen = new Set<string>();
    const cache = sessionArtifactFilesCacheRef.current;
    if (cache.conversationId !== workspaceSessionKey) {
      cache.conversationId = workspaceSessionKey;
      cache.files = [];
      cache.snapshots = [];
      cache.chatFiles = new WeakMap();
    }
    for (const file of [
      ...collectWorkspaceFiles(sessionFileTasks),
      ...collectSessionArtifactFiles(deferredChatList, cache.chatFiles),
    ]) {
      const key =
        file.resourceKey ||
        file.relativePath ||
        file.url ||
        file.downloadUrl ||
        file.name;
      if (!key || seen.has(key)) {
        continue;
      }
      seen.add(key);
      merged.push(file);
    }
    const next = merged;
    const nextSnapshots = next.map(getFileSnapshot);
    if (
      cache.conversationId === workspaceSessionKey &&
      sameStringList(cache.snapshots, nextSnapshots)
    ) {
      return cache.files;
    }
    sessionArtifactFilesCacheRef.current = {
      conversationId: workspaceSessionKey,
      files: next,
      snapshots: nextSnapshots,
      chatFiles: cache.chatFiles,
    };
    return next;
  }, [workspaceSessionKey, deferredChatList, sessionFileTasks]);

  const activeChat =
    visibleChatList[visibleChatList.length - 1] ??
    conversation.chatList?.[conversation.chatList.length - 1];
  /**
   * 控制态只认服务端会话快照：`control.canStop` 是停止按钮、busy 和注入的
   * 唯一权威。`isParentLoopLive` 继续服务展示态，但不能参与控制路径，
   * 否则中间正文一出现就会把仍在运行的 run 判成结束。
   */
  const authoritativeControl = mainProjection.sessionState?.control;
  const authoritativeCanStop = authoritativeControl?.canStop === true;
  const sessionBusy = authoritativeControl ? authoritativeCanStop : loading;
  const stopAuthoritativeRun = useMemoizedFn(() => {
    if (!authoritativeCanStop) {
      return;
    }
    void stopActiveRun();
  });
  const requestAutoSubmitMessage = useMemoizedFn((text: string) => {
    setAutoSubmitMessage({
      id: ++autoSubmitMessageIdRef.current,
      text,
    });
  });
  const consumeAutoSubmitMessage = useMemoizedFn(() => {
    setAutoSubmitMessage(null);
  });
  useEffect(() => {
    registerOpenUiSendMessageHandler(
      readOnly ? () => {} : requestAutoSubmitMessage
    );
    return () => registerOpenUiSendMessageHandler(() => {});
  }, [readOnly, requestAutoSubmitMessage]);

  /**
   * 子智能体名册（同步 + 后台）。
   *
   * 右上角「智能体」面板、右侧工作区「子智能体目录」tab、输入框徽标三处同源，
   * 保证「面板里有、目录里没有」这类割裂不会出现。
   */
  const subAgentRoster = useMemo(
    () => collectSubAgentRoster(visibleChatList, activeChat),
    [activeChat, visibleChatList]
  );
  const subAgentCount = subAgentRoster.length;
  const subAgentRunningCount = subAgentRoster.filter(
    (item) => item.state === "run"
  ).length;

  /**
   * 子智能体详情 tab 的内容（render prop 给 ActionView）。
   *
   * ActionView 只存身份（toolCallId），**实时父卡在这里解析** —— 流式过程中
   * 父卡每秒在变，把快照存进 tab 会让详情面板停在打开那一刻。
   * 父卡找不到（历史裁剪 / 后台子 Agent 老会话）时回退 tab 里的兜底快照。
   */
  const renderAgentTab = useCallback(
    (tab: WorkspaceAgentTab) => {
      let source: AgentPreviewSource | null = null;
      const chats = visibleChatList;
      // 最新轮次优先：命中当前子 Agent 后立即停止，避免从第一轮正向扫描全部历史。
      for (let index = chats.length - 1; index >= 0; index -= 1) {
        const chat = chats[index];
        const derivedTool = findDerivedAgentTaskByToolCallId(chat, tab.toolCallId);
        if (derivedTool) {
          source = {
            tool: derivedTool,
            chat,
          };
          break;
        }
      }
      // 身份解析的范围必须覆盖「打开 tab 时的快照 + 当前卡 + 兜底卡」，
      // 不能用「主会话 chatList 里扫不到」直接判历史身份缺失：
      // 孙 Agent 的派发卡只存在于子会话，主会话本来就扫不到。
      // 子会话来源的读取在 AgentPreviewTab 内完成，空态由详情面板区分。
      return (
        <AgentPreviewTab
          key={`agent-preview-${tab.toolCallId}`}
          tab={tab}
          currentSource={source}
          currentSessionId={conversation.sessionId}
          scrollScope={conversation.id}
          sessionArtifactFiles={sessionArtifactFiles}
          onChangeFile={changeFile}
          onChangeTask={changeTask}
          onChangePlan={changePlan}
          onOpenToolDiff={openToolDiffPanel}
          onOpenAgent={openAgentPanel}
          onOpenWorkspaceFiles={onOpenTaskFiles}
        />
      );
    },
    [
      changeFile,
      changePlan,
      changeTask,
      conversation.id,
      visibleChatList,
      conversation.sessionId,
      onOpenTaskFiles,
      openAgentPanel,
      openToolDiffPanel,
      sessionArtifactFiles,
    ]
  );

  const renderSessionTab = useCallback(
    (tab: WorkspaceSessionTab) => (
      <SessionTimelinePreview
        key={`session-tab-${tab.sessionId}`}
        sessionId={tab.sessionId}
        sessionTitle={tab.title}
        scrollRestoreKey={tab.key}
        scrollScope={conversation.id}
        onOpenTask={changeTask}
        onOpenAgent={openAgentPanel}
        onOpenToolDiff={(task, chat, fileIndex, intent) =>
          openToolDiffPanel(task, chat, fileIndex, intent)
        }
        onOpenWorkspaceFiles={onOpenTaskFiles}
      />
    ),
    [
      conversation.id,
      changeTask,
      onOpenTaskFiles,
      openAgentPanel,
      openToolDiffPanel,
    ]
  );

  /**
   * 任务预览 tab 的内容（render prop 给 ActionView）。
   *
   * 与 `renderAgentTab` 同一个理由：tab 只存 `taskKey`，**实时任务在这里解析** ——
   * 流式过程中任务的 resultMap / artifactRefs 每秒都在补全，用打开瞬间的快照渲染
   * 会让预览停住。回找顺序：最新 chatList → 流式 taskList / workspaceStreamTask
   * → tab 自带的兜底快照（历史裁剪后仍不至于白屏）。
   *
   * 渲染复用既有 `FilePreview`（carousel + ActionPanel 路由），**不要**另写一套
   * 工具预览逻辑。
   */
  const taskTabLiveState = useMemo<TaskTabLiveState>(
    () => ({
      chatList: visibleChatList,
      taskList,
      workspaceStreamTask,
    }),
    [taskList, visibleChatList, workspaceStreamTask]
  );
  /** tab 框架只依赖会话级文件任务；实时任务经 context 下发，避免任务帧变化时重建整个 ActionView。 */
  const renderTaskTab = useCallback(
    (tab: WorkspaceTaskTab) => (
      <LiveTaskTabView tab={tab} sessionFileTasks={sessionFileTasks} />
    ),
    [sessionFileTasks]
  );

  /**
   * 新派发的子 Agent 自动开一次详情 tab（保持旧「自动展开」体验）。
   *
   * 用 toolCallId 记忆而不是「当前有没有开着的详情 tab」：用户手动关掉 tab 后
   * 不该被立刻重新弹开，但下一个新子 Agent 仍应自动展开。
   */
  useEffect(() => {
    if (!(streamLoading || activeChat?.loading)) {
      return;
    }
    const tool = findLatestRunningAgentTask(activeChat);
    if (!tool) {
      return;
    }
    const toolCallId = identityKeys(readTaskIdentity(tool))[0] || "";
    if (!toolCallId || autoOpenedAgentRef.current === toolCallId) {
      return;
    }
    autoOpenedAgentRef.current = toolCallId;
    openAgentPanel(tool, activeChat);
  }, [activeChat, openAgentPanel, streamLoading]);
  const waitingUserInput =
    String(activeChat?.metrics?.status || "").toUpperCase() === "WAITING_INPUT" ||
    activeChat?.tip === "需要你的帮助" ||
    hasPendingAskUserQuestion(activeChat) ||
    (mainProjection.sessionState?.pendingInteractions?.length ?? 0) > 0;
  /**
   * 普通会话只走 canonical 行渲染；旧 `Dialogue` 分支只留给集群模式。
   *
   * 投影还没到时不再切回 `chat.tasks`，而是用本地“待发送轮”占位；
   * 这样新 run 从第一帧起就只有一套展示事实。
   */
  const mainRowsMode =
    MAIN_SESSION_ROWS_ENABLED && Boolean(mainProjectionSessionId);
  type RowTranscriptTurn = {
    key: string;
    unit: TurnRenderUnit;
    chat: CHAT.ChatItem;
  };
  const rowTranscriptTurns = useMemo<RowTranscriptTurn[]>(
    () =>
      mainProjection.turns.map((unit, index) => {
        const isLastTurn = index === mainProjection.turns.length - 1;
        const rowText = String(unit.userInput?.payload?.text ?? "");
        return {
          key: unit.turnId,
          unit,
          chat: {
            sessionId: mainProjectionSessionId,
            requestId: unit.turnId,
            query:
              rowText ||
              (isLastTurn && loading ? activeChat?.query || "" : ""),
            files: [],
            multiAgent: {},
            tasks: [],
            forceStop: false,
            loading: unit.status === "RUNNING",
          } as unknown as CHAT.ChatItem,
        };
      }),
    [
      activeChat?.query,
      loading,
      mainProjection.turns,
      mainProjectionSessionId,
    ]
  );
  const pendingRowTurn = useMemo<RowTranscriptTurn | undefined>(() => {
    if (!mainRowsMode || !loading) {
      return undefined;
    }
    const requestId = String(
      activeMainRequestId || activeChat?.requestId || ""
    );
    const query = String(activeChat?.query || "").trim();
    if (!query) {
      return undefined;
    }
    // 续跑 run 属于上一轮的收尾；它没有新的用户输入，也绝不能再开一轮。
    // 否则续跑刚开始、投影还没带出 RUNNING 行时，会用同一句提示词渲染出
    // 第二个“待发送轮”，等投影到达又消失，表现为执行轨迹重复闪烁。
    if (isContinuationRequestId(requestId)) {
      return undefined;
    }
    if (
      requestId &&
      mainProjection.turns.some((unit) => unit.turnId === requestId)
    ) {
      return undefined;
    }
    const lastTurn = mainProjection.turns[mainProjection.turns.length - 1];
    const lastText = String(lastTurn?.userInput?.payload?.text ?? "").trim();
    // requestId 可能晚于投影到达；最新运行轮已经带上同一句提示词时，
    // 投影已经接管，本地占位必须立刻退场，否则同一句用户消息会渲染两轮。
    if (lastTurn?.status === "RUNNING" && lastText === query) {
      return undefined;
    }
    const turnId = requestId || `pending:${mainProjectionSessionId}`;
    const now = new Date().toISOString();
    const userInput: ConversationRow = {
      protocolVersion: "1.0",
      rowId: `turn:${turnId}`,
      entityId: `turn:${turnId}`,
      sessionId: mainProjectionSessionId,
      runId: requestId,
      turnId,
      kind: "userInput",
      status: "COMPLETED",
      orderKey: Number.MAX_SAFE_INTEGER - 2,
      createdAt: now,
      updatedAt: now,
      payload: { text: query, accepted: true },
    };
    const unit: TurnRenderUnit = {
      key: turnId,
      turnId,
      runId: requestId,
      userInput,
      rows: [],
      runStatus: "RUNNING",
      status: "RUNNING",
      outcome: "running",
      startedAt: now,
      title: query.slice(0, 40),
    };
    return {
      key: turnId,
      unit,
      chat: {
        ...(activeChat || {}),
        sessionId: mainProjectionSessionId,
        requestId: turnId,
        query,
        loading: true,
      } as unknown as CHAT.ChatItem,
    };
  }, [
    activeChat,
    activeMainRequestId,
    loading,
    mainProjection.turns,
    mainProjectionSessionId,
    mainRowsMode,
  ]);
  const visibleRowTurns = useMemo(
    () => {
      const base = undoneTurnId
        ? rowTranscriptTurns.filter((turn) => turn.key !== undoneTurnId)
        : rowTranscriptTurns;
      return pendingRowTurn ? [...base, pendingRowTurn] : base;
    },
    [pendingRowTurn, rowTranscriptTurns, undoneTurnId]
  );
  const transcriptTurns: RowTranscriptTurn[] = visibleRowTurns;
  const navigatorChatList = visibleRowTurns.map((turn) => turn.chat);
  lastTurnKeyRef.current =
    transcriptTurns[transcriptTurns.length - 1]?.key || "";
  /**
   * 普通会话的 HITL dock 只认 canonical 行；旧任务树只在投影还没到
   * （新会话首帧）或集群模式里兜底。
   */
  const rowHitlDock = useMemo(
    () =>
      mainRowsMode && mainProjection.turns.length > 0
        ? resolveHitlDockFromRows(
            mainProjection.turns,
            mainProjection.sessionState
              ? new Set(
                  mainProjection.sessionState.pendingInteractions.map(
                    (item) => item.rowId
                  )
                )
              : undefined
          )
        : null,
    [mainProjection.sessionState, mainProjection.turns, mainRowsMode]
  );
  const legacyHitlDockSlot = useMemo(
    () => resolveHitlDockSlot(activeChat, taskList),
    [activeChat, taskList]
  );
  const hitlDockSlot = rowHitlDock?.slot ?? legacyHitlDockSlot;
  const pendingAskTool = useMemo(
    () =>
      rowHitlDock
        ? rowHitlDock.askTool
        : legacyHitlDockSlot === "ask"
          ? findLatestPendingAskUser(activeChat, taskList)
          : undefined,
    [activeChat, legacyHitlDockSlot, rowHitlDock, taskList]
  );
  const pendingDesktopTool = useMemo(
    () =>
      rowHitlDock
        ? rowHitlDock.desktopTool
        : legacyHitlDockSlot === "desktop"
          ? findLatestPendingDesktopControl(activeChat, taskList)
          : undefined,
    [activeChat, legacyHitlDockSlot, rowHitlDock, taskList]
  );
  const pendingDesktopStreamUrl = readDesktopStreamUrl(pendingDesktopTool);
  const pendingDesktopPreviewKey = pendingDesktopStreamUrl
    ? getStableTaskIdentity(pendingDesktopTool) || pendingDesktopStreamUrl
    : "";

  const openDesktopPreview = useMemoizedFn(() => {
    if (!pendingDesktopStreamUrl) return;
    resetPendingOpenIntents();
    pendingWorkspaceOwnerRef.current = workspaceSessionKey;
    setPendingDesktopTab({
      taskKey: pendingDesktopPreviewKey,
      title: "桌面预览",
      streamUrl: pendingDesktopStreamUrl,
    });
    openRightWorkspace();
  });

  useEffect(() => {
    if (!pendingDesktopPreviewKey) {
      lastAutoOpenedDesktopControlRef.current = "";
      return;
    }
    if (lastAutoOpenedDesktopControlRef.current === pendingDesktopPreviewKey) {
      return;
    }
    lastAutoOpenedDesktopControlRef.current = pendingDesktopPreviewKey;
    openDesktopPreview();
  }, [openDesktopPreview, pendingDesktopPreviewKey]);

  useEffect(() => {
    if (!pendingDesktopStreamUrl) return;
    window.addEventListener(DESKTOP_CONTROL_PREVIEW_EVENT, openDesktopPreview);
    return () =>
      window.removeEventListener(
        DESKTOP_CONTROL_PREVIEW_EVENT,
        openDesktopPreview
      );
  }, [openDesktopPreview, pendingDesktopStreamUrl]);

  /**
   * 工作区何时占位。
   *
   * - `workspaceOpenRequested`：用户显式打开过（点工具卡 / 文件 / 子智能体 / 思考块）；
   * - `workspaceHasTabs`：还有真实 tab → 工作区必须在，不能因为流结束就消失；
   * - 待打开意图：内容马上就有。
   *
   * 注意**不包含** `showAction`：它只表示「流式里有值得看的任务」，而工作区现在
   * 「有 tab 才有内容」—— 直接拿它当展开条件就会得到一张空白面板（旧「动态」空态
   * 卡出现的情形）。流式自动跟随改由下面的 effect 负责：展开的同时**一定**会开一个
   * 真实任务 tab。
   */
  const hasWorkspaceContent = hasWorkspaceSurface({
    workspaceHasTabs,
    hasPendingOpenIntent: Boolean(
      activePendingTaskTab ||
        activePendingAgentTab ||
        activePendingAgentDirectory ||
        activePendingWorkspaceHome ||
        activePendingSourceTab ||
        activePendingDesktopTab ||
        activePendingPreviewFile
    ),
    workspaceOpenRequested,
    hasOpenRequestedPlan: workspaceOpenRequested && Boolean(plan),
  });
  /** 工作区此刻是否真的占着右侧（收起 / 无内容都算「不可见」）。等价于渲染时的 `hasWorkspaceLayout`。 */
  const workspaceVisible = hasWorkspaceContent && !isRightCollapsed;
  /**
   * 流式「自动跟随」（原「动态」模式）现在落成一个**真实 tab**。
   *
   * 旧 follow 的行为是：`showAction`（最新任务里有值得看的产物）让工作区自动展开，
   * 内容区固定渲染当前流式任务。现在内容区必须有 tab，所以这个 effect 负责
   * 「把工作区拉起来，并给它一个真实 tab」—— 只展开不给 tab 就会退化成空白面板。
   *
   * **开哪种 tab 取决于这个任务在展示什么**：
   * - 有可预览的主产物（工具写出的文件）→ 开**文件 tab**：tab 上是文件名 + 文件类型
   *   角标，内容与任务 tab 完全一致（`openFileInTab` 的 `task` 就是产它的那个任务），
   *   而且正是用户点「打开文件」会得到的那一个 —— 身份键一致，天然不会出现两个一样的
   *   预览；tab 标题也才是用户认的那个「文件名」，而不是工具名。
   * - 没有产物（纯工具输出 / 深搜阶段面板）→ 退回**任务 tab**，标题用工具名。
   *
   * 三条闸门，缺一不可：
   * - 工作区已经可见（用户开的 / 上次自动跟随开的）→ 一概不动：不抢用户正在看的
   *   tab，也不会每个工具事件都堆一个新 tab；
   * - 本轮用户手动关过工作区 → 不再自动弹回（`userClosedWorkspaceRef`）；
   * - 同一个任务只自动开一次（`lastAutoFollowTaskKeyRef`）。
   */
  useEffect(() => {
    if (!workspaceStreamTask) {
      return;
    }
    const taskKey = getTaskStableKey(workspaceStreamTask);
    if (!taskKey || lastAutoFollowTaskKeyRef.current === taskKey) {
      return;
    }
    const isDataQuery = resolveTaskToolName(workspaceStreamTask) === "run_sql";
    const shouldFollow = isDataQuery
      ? isRunSqlPanelWorthy(workspaceStreamTask) &&
        !userClosedWorkspaceRef.current
      : shouldAutoFollowWorkspaceTask({
        workspaceVisible,
        showAction,
        hasLiveTask: true,
        userClosedWorkspace: userClosedWorkspaceRef.current,
        hasTabs: workspaceHasTabs,
      });
    if (!shouldFollow) {
      return;
    }
    lastAutoFollowTaskKeyRef.current = taskKey;

    // 单轮最多自动开 3 个问数面板；只有第一个抢焦点，后续只新增 tab。
    let dataQueryActivate = true;
    if (isDataQuery) {
      const turnKey = String(
        (workspaceStreamTask as { requestId?: unknown }).requestId ||
          workspaceSessionKey
      );
      const auto = autoOpenedDataQueryTurnRef.current;
      if (auto.turnKey !== turnKey) {
        auto.turnKey = turnKey;
        auto.count = 0;
      }
      if (auto.count >= 3) {
        return;
      }
      dataQueryActivate = auto.count === 0;
      auto.count += 1;
    }

    // 「跟随」跟的是这个任务**在展示什么**：有可预览主产物就开文件 tab（tab 上是
    // 文件名 + 文件类型角标，也是用户点「打开文件」会得到的那一个），否则退回任务 tab。
    const primaryFile = getPrimaryTaskFile(workspaceStreamTask);
    const tabKind = resolveAutoFollowTabKind({
      messageType: workspaceStreamTask.messageType,
      resultMessageType: resolveTaskResultMap(workspaceStreamTask).messageType,
      toolName: resolveTaskToolName(workspaceStreamTask),
      hasPrimaryFile: Boolean(primaryFile),
    });
    if (tabKind === "file" && primaryFile) {
      changeFile(primaryFile, activeChat);
      return;
    }

    pendingWorkspaceOwnerRef.current = workspaceSessionKey;
    setPendingTaskTab({
      taskKey,
      title:
        resolvePreviewTitle(workspaceStreamTask) ||
        workspaceStreamTask.messageType ||
        "任务",
      task: workspaceStreamTask,
      activate: dataQueryActivate,
    });
    openRightWorkspace();
  }, [
    activeChat,
    changeFile,
    openRightWorkspace,
    showAction,
    workspaceHasTabs,
    workspaceSessionKey,
    workspaceStreamTask,
    workspaceVisible,
  ]);

  /**
   * ActionView 上报 tab 数量：**只在 `>0 → 0`** 时收起工作区。
   *
   * 首次挂载必然是 0（pending tab 的消费 effect 与上报 effect 同批提交），
   * 必须忽略；同时如果此刻正有 pending 打开意图（「关最后一个 tab」与「开新 tab」
   * 并发），也不能收起 —— 否则刚点开的 tab 会被立刻连带关掉。
   */
  const handleWorkspaceTabsChange = useMemoizedFn((count: number) => {
    setWorkspaceTabCounts((previous) =>
      previous[workspaceSessionKey] === count
        ? previous
        : { ...previous, [workspaceSessionKey]: count }
    );
    const decision = decideWorkspaceTabCountChange({
      hadTabs: hadWorkspaceTabsRef.current,
      count,
      hasPendingOpenIntent: Boolean(
        activePendingTaskTab ||
        activePendingAgentTab ||
        activePendingAgentDirectory ||
        activePendingWorkspaceHome ||
        activePendingSourceTab ||
        activePendingPreviewFile ||
        activePendingDesktopTab
      ),
    });
    hadWorkspaceTabsRef.current = decision.hadTabs;
    if (decision.collapse) {
      collapseWorkspace();
    }
  });

  const renderWorkspaceReopenTrigger = () =>
    !workspaceVisible ? (
      <button
        type="button"
        onClick={openWorkspaceFromHeader}
        className="flex h-8 w-8 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
        title="展开工作区"
        aria-label="展开工作区"
      >
        <PanelRightOpen className="h-4 w-4" />
      </button>
    ) : null;

  // 顶栏优先展示运行状态；空闲时回到会话标题，让工作区始终有明确上下文。
  const headerStatus = useMemo(() => {
    if (waitingUserInput) {
      return activeChat?.tip?.trim() || "需要你的帮助";
    }
    if (!(loading || activeChat?.loading)) {
      return "";
    }
    const tip = activeChat?.tip?.trim();
    return tip || "正在推进任务…";
  }, [activeChat?.loading, activeChat?.tip, loading, waitingUserInput]);

  const headerTitle = useMemo(() => {
    const title = conversation.chatTitle?.trim() || conversation.title?.trim();
    if (title && title !== "新对话") {
      return title;
    }
    return currentProduct?.name || "新任务";
  }, [conversation.chatTitle, conversation.title, currentProduct?.name]);

  const hasReviewEntry = useMemo(
    () => projectedTurnRequestIds.some((ids) => ids.length > 0),
    [projectedTurnRequestIds]
  );

  /** Composer 堆栈：任务条常驻；pending HITL 替换 Composer（后台子 Agent 入口在右上角面板 + 输入框徽标） */
  const renderComposerStack = (inputKey: string) => (
    <>
      <SessionQueueBar
        sessionId={conversation.sessionId}
        queue={mainProjection.sessionState?.queue}
        onEdit={(text) => setComposerDraft(text)}
      />
      <SessionTaskComposerBar
        chat={activeChat}
        taskList={taskList}
        sessionTasks={conversation.sessionTasks}
      />
      {hitlDockSlot === "desktop" && pendingDesktopTool ? (
        <div className="mb-1" data-testid="hitl-dock-desktop">
          <DesktopControlCard tool={pendingDesktopTool} />
        </div>
      ) : hitlDockSlot === "ask" && pendingAskTool ? (
        <div className="mb-1" data-testid="hitl-dock-ask">
          <AskUserQuestionCard tool={pendingAskTool} />
        </div>
      ) : hitlDockSlot === "approval" ? (
        <div className="mb-1" data-testid="hitl-dock-approval">
          <PlanComposerBar
            chat={activeChat}
            taskList={taskList}
            tasks={rowHitlDock?.tasks}
            structuredPlan={activeChat?.plan}
            loading={loading}
          />
        </div>
      ) : (
        <>
          <PlanComposerBar
            chat={activeChat}
            taskList={taskList}
            tasks={rowHitlDock?.tasks}
            structuredPlan={activeChat?.plan}
            loading={loading}
          />
          <GeneralInput
            key={inputKey}
            sessionId={conversation.sessionId}
            contextUsage={activeChat?.contextUsage ?? null}
            placeholder={sessionBusy ? "任务进行中，可发送指导…" : "希望 Cute 为你做哪些任务呢？"}
            showBtn={false}
            size="medium"
            busy={sessionBusy}
            disabled={false}
            onStop={authoritativeCanStop ? stopAuthoritativeRun : undefined}
            onInject={
              authoritativeCanStop
                ? (text) => void injectActiveRun(text)
                : undefined
            }
            draftMessage={composerDraft}
            onDraftConsumed={clearComposerDraft}
            draftValue={inputDraft}
            onDraftChange={onInputDraftChange}
            autoSubmitMessage={autoSubmitMessage}
            onAutoSubmitConsumed={consumeAutoSubmitMessage}
            product={currentProduct}
            collaborationMode={conversation.collaborationMode || "normal"}
            agentKey={conversation.mainAgentKey}
            collaborationLocked
            sessionModel={conversation.sessionModel}
            sessionThinking={conversation.sessionThinking}
            sessionThinkingEffort={conversation.sessionThinkingEffort}
            subAgentCount={subAgentCount}
            subAgentRunningCount={subAgentRunningCount}
            onOpenSubAgents={() => setAgentsPanelVariant("panel")}
            send={(info) =>
              sendMessage({
                ...info,
                collaborationMode: conversation.collaborationMode || "normal",
                agentKey: conversation.mainAgentKey,
              })
            }
          />
        </>
      )}
    </>
  );

  const renderHeaderStatus = (opts?: { showModeBadge?: boolean; badge?: string }) => (
    <div className="flex min-w-0 items-center gap-2.5">
      <span
        className={cn(
          "cute-status-dot shrink-0",
          headerStatus && "is-running"
        )}
        aria-hidden="true"
      />
      {headerStatus ? (
        <div
          className="thinking-shimmer truncate text-ui-base font-semibold tracking-[-0.02em] text-foreground-subtle"
          role="status"
          aria-live="polite"
        >
          {headerStatus}
        </div>
      ) : (
        <div className="min-w-0 truncate text-ui-base font-semibold text-foreground">
          {headerTitle}
        </div>
      )}
      {opts?.showModeBadge ? (
        <div className="flex shrink-0 items-center gap-1.5 rounded-xs border border-border px-2 py-1 text-ui-xs leading-none text-foreground-subtlest">
          <Bot aria-hidden="true" className="size-3" />
          <span>
            {isClusterConversation
              ? "协调者"
              : conversation.mainAgentDisplayName ||
                conversation.mainAgentKey ||
                "通用助手"}
          </span>
        </div>
      ) : null}
      {opts?.badge ? (
        <div className="flex shrink-0 items-center gap-1.5 rounded-xs border border-border px-2 py-1 text-ui-xs leading-none text-foreground-subtlest">
          <ChartColumn aria-hidden="true" className="size-3" />
          <span>{opts.badge}</span>
        </div>
      ) : null}
    </div>
  );

  /**
   * `Dialogue` 的 memo 比较器是**逐 prop 引用比较**，任何内联箭头函数都会让它失效：
   * 流式时 `ChatView` 每次渲染都重建这些回调，等于每来一个 token 就重渲染全部轮次。
   * 所以回调必须在这里用 `useMemoizedFn` 固定引用，再传给 `Dialogue`。
   */
  const handleOpenToolDiffForChat = useMemoizedFn(
    (
      task: CHAT.Task,
      chat: CHAT.ChatItem,
      fileIndex?: number,
      intent?: ToolPreviewIntent
    ) => {
      openToolDiffPanel(task, chat, fileIndex, intent);
    }
  );

  /**
   * 虚拟列表上报的行位置 + 命令式滚动句柄。
   *
   * 导航轨要按行位置算活跃项、跳到指定轮次，而离屏行没有 DOM，只能靠这两个桥接。
   */
  const [virtualTurnRows, setVirtualTurnRows] = useState<
    readonly VirtualTurnPosition[]
  >([]);
  const virtualizerScrollRef = useRef<((index: number) => void) | null>(null);

  const handleVirtualizerReady = useMemoizedFn(
    (api: { scrollToIndex: (index: number) => void }) => {
      virtualizerScrollRef.current = api.scrollToIndex;
    }
  );

  const jumpToTurnIndex = useMemoizedFn((index: number) => {
    virtualizerScrollRef.current?.(index);
  });

  type ChatTurn = (typeof transcriptTurns)[number];

  /**
   * 虚拟列表的行 key：turn 的 requestId 跨渲染稳定，可作测高缓存索引。
   *
   * ⚠️ 必须 `useMemoizedFn`：tanstack 的 `getMeasurementOptions` memo 依赖数组里
   * **直接含 `getItemKey` 本身**，身份一变就 `pendingMin = null` 从第 0 行重建
   * 全部 N 行测量，`getVirtualItems()` 因此每次返回新数组 → 触发上报 effect →
   * `setVirtualTurnRows` → 重渲染。每次渲染新建箭头函数会让流式期间每帧走一遍，
   * 形成无界重渲染循环，正是虚拟化要消除的开销。
   */
  const getTurnKey = useMemoizedFn((turn: ChatTurn) => turn.key);

  /**
   * 单轮渲染。
   *
   * 必须保持引用稳定：虚拟列表会在流式期间反复取行高，任何内联回调都会让
   * `ConversationTurnView` 的 memo 失效。
   */
  const renderTurn = (turn: ChatTurn, lastTurnKey: string | undefined) => {
    return (
      <ConversationTurnView
        unit={turn.unit}
        sessionId={mainProjectionSessionId}
        sessionArtifactFiles={sessionArtifactFiles}
        onChangeFile={changeFile}
        onOpenTask={changeTask}
        onOpenToolDiff={handleOpenToolDiffForChat}
        onOpenAgent={openAgentPanel}
        onChangePlan={changePlan}
        onUndo={
          !readOnly && !loading && turn.key === lastTurnKey
            ? handleUndoLastTurn
            : undefined
        }
        fallbackUserText={
          loading && turn.key === lastTurnKey
            ? activeChat?.query
            : undefined
        }
        onReview={
          readOnly || turn.unit.status === "RUNNING"
            ? undefined
            : openTaskReview
        }
        onRequestReplay={onRequestRunReplay ? requestReplay : undefined}
        replayLoading={replayLoadingIds.has(turn.unit.runId)}
        onLoadTrajectory={mainProjection.loadTurnRows}
        onOpenWorkspaceFiles={onOpenTaskFiles}
      />
    );
  };

  const renderChatDialogues = () => {
    const lastTurnKey =
      transcriptTurns[transcriptTurns.length - 1]?.key;
    if (transcriptTurns.length === 0) {
      const emptyText =
        mainProjection.connection === "error"
          ? `会话轨迹读取失败：${mainProjection.error || "请稍后重试"}`
          : mainProjection.connection === "reconnecting"
            ? "正在重新连接会话轨迹…"
            : !mainProjection.ready || loading
              ? "正在加载会话轨迹…"
              : "这个会话还没有可展示的工作轨迹";
      return (
        <>
          {streamLoading ? null : (
            <div className="flex min-h-[200px] items-center justify-center px-4 py-10 text-ui-sm text-foreground-subtlest">
              {emptyText}
            </div>
          )}
          {streamLoading ? (
            <div
              className="mt-3 flex items-center gap-2 pl-1 text-[var(--color-text-muted)]"
              role="status"
              aria-live="polite"
            >
              <MoonSpinner label="正在等待回复…" />
            </div>
          ) : null}
        </>
      );
    }
    // sessionId 在“本地快照 → 远端完整回放”替换时保持不变，conversation.id 可能重建。
    // 渲染源切换时一并换 key，避免虚拟列表复用另一套行高的测高缓存。
    const sessionKey = `${conversation.sessionId || conversation.id}:${
      mainRowsMode ? "rows" : "legacy"
    }`;

    const loadMoreSlot = mainRowsMode ? (
      mainProjection.hasOlder ? (
        <div className="flex justify-center py-2">
          <button
            type="button"
            onClick={mainProjection.loadOlder}
            disabled={mainProjection.loadingOlder}
            className="inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-ui-sm text-foreground-subtlest transition-colors hover:bg-hover hover:text-foreground disabled:cursor-wait disabled:opacity-60"
            data-testid="load-older-projection"
          >
            {mainProjection.loadingOlder ? (
              <LoaderCircle className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <ChevronUp className="h-3.5 w-3.5" />
            )}
            <span>
              {mainProjection.loadingOlder ? "加载中..." : "加载更早记录"}
            </span>
          </button>
        </div>
      ) : null
    ) : onLoadMoreHistory && conversation.historyHasMore ? (
      <div className="flex justify-center py-2">
        <button
          type="button"
          onClick={() => void onLoadMoreHistory()}
          disabled={historyLoading}
          className="inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-ui-sm text-foreground-subtlest transition-colors hover:bg-hover hover:text-foreground disabled:cursor-wait disabled:opacity-60"
          data-testid="load-more-history"
        >
          {historyLoading ? (
            <LoaderCircle className="h-3.5 w-3.5 animate-spin" />
          ) : (
            <ChevronUp className="h-3.5 w-3.5" />
          )}
          <span>{historyLoading ? "加载中..." : "加载更早记录"}</span>
        </button>
      </div>
    ) : null;

    /**
     * 流式中的最后一轮**不进虚拟列表**（对齐 ZCode `conversationTimelineLiveTail`）。
     *
     * 这一轮高度每帧都在涨，放进 virtualizer 会触发持续的 remeasure + 滚动位置
     * 调整，是流式卡顿的主因。它常驻挂载在虚拟区之后即可。
     */
    const lastTurn = transcriptTurns[transcriptTurns.length - 1];
    const liveTurn = streamLoading && lastTurn ? lastTurn : undefined;
    const virtualTurns = liveTurn
      ? transcriptTurns.slice(0, -1)
      : transcriptTurns;

    return (
      <>
        <VirtualizedTurnList
          items={virtualTurns}
          sessionKey={sessionKey}
          getItemKey={getTurnKey}
          headerSlot={loadMoreSlot}
          onVirtualItemsChange={setVirtualTurnRows}
          onReady={handleVirtualizerReady}
           renderItem={(turn) => renderTurn(turn, lastTurnKey)}
          liveTail={
            liveTurn ? (
              <div
                key={`${sessionKey}\0${liveTurn.key}`}
                data-live-tail="true"
              >
                {renderTurn(liveTurn, lastTurnKey)}
              </div>
            ) : null
          }
        />
        {streamLoading ? (
          <div
            className="mt-3 flex items-center gap-2 pl-1 text-[var(--color-text-muted)]"
            role="status"
            aria-live="polite"
          >
            <MoonSpinner label="正在等待回复…" />
          </div>
        ) : null}
      </>
    );
  };

  workspaceSnapshotsRef.current.set(workspaceSessionKey, {
    taskList: sessionFileTasks,
    plan,
    workspaceCaption: workspaceCaption || "",
    taskTabLiveState,
  });

  const workspaceRenderKeys = workspaceSessionKey
    ? (
        workspaceActivityKeys.includes(workspaceSessionKey)
          ? workspaceActivityKeys
          : [...workspaceActivityKeys, workspaceSessionKey]
      ).slice(-MAX_KEPT_WORKSPACE_SESSIONS)
    : workspaceActivityKeys;

  const renderWorkspaceActivities = () =>
    workspaceRenderKeys.map((key) => {
      const active = key === workspaceSessionKey;
      const snapshot = workspaceSnapshotsRef.current.get(key);
      if (!snapshot) return null;
      return (
        <WorkspaceSessionActivity key={key} active={active}>
          <TaskTabLiveStateContext.Provider value={snapshot.taskTabLiveState}>
            <ActionView
              key={key}
              pendingPreviewFile={
                active ? activePendingPreviewFile : undefined
              }
              onPendingPreviewFileConsumed={
                active ? clearPendingPreviewFile : undefined
              }
              pendingSourceTab={active ? activePendingSourceTab : null}
              onPendingSourceTabConsumed={
                active ? () => setPendingSourceTab(null) : undefined
              }
              pendingAgentTab={active ? activePendingAgentTab : null}
              onPendingAgentTabConsumed={
                active ? () => setPendingAgentTab(null) : undefined
              }
              pendingAgentDirectoryTab={
                active ? activePendingAgentDirectory : false
              }
              onPendingAgentDirectoryTabConsumed={
                active ? () => setPendingAgentDirectory(false) : undefined
              }
              pendingSessionTab={active ? activePendingSessionTab : null}
              onPendingSessionTabConsumed={
                active ? () => setPendingSessionTab(null) : undefined
              }
              pendingWorkspaceHome={active ? activePendingWorkspaceHome : false}
              onPendingWorkspaceHomeConsumed={
                active ? () => setPendingWorkspaceHome(false) : undefined
              }
              pendingTaskTab={active ? activePendingTaskTab : null}
              onPendingTaskTabConsumed={
                active ? () => setPendingTaskTab(null) : undefined
              }
              pendingDesktopTab={active ? activePendingDesktopTab : null}
              onPendingDesktopTabConsumed={
                active ? () => setPendingDesktopTab(null) : undefined
              }
              workspaceStateKey={key}
              agentTreeSessionId={active ? key : undefined}
              onOpenAgentSession={active ? openSessionPreview : undefined}
              renderAgentTab={active ? renderAgentTab : undefined}
              renderSessionTab={active ? renderSessionTab : undefined}
              renderTaskTab={active ? renderTaskTab : undefined}
              onTabsChange={active ? handleWorkspaceTabsChange : undefined}
              workspaceCaption={snapshot.workspaceCaption}
              taskList={snapshot.taskList}
              plan={snapshot.plan}
              isFocusMode={active ? isFocusMode : false}
              onToggleFocusMode={active ? toggleFocusMode : undefined}
              ref={active ? actionViewRef : undefined}
              onClose={active ? closeActionView : undefined}
            />
          </TaskTabLiveStateContext.Provider>
        </WorkspaceSessionActivity>
      );
    });

  const renderMultAgent = () => {
    // 右侧关闭后回到居中单栏；仅展开时才占用双栏布局，避免留下窄条把主会话拉长。
    const hasWorkspaceLayout = hasWorkspaceContent && !isRightCollapsed;
    const workspaceKeepAliveMounted = workspaceRenderKeys.length > 0;

    // 左栏内容。单栏 / 双栏共用，但外层容器不同：
    // 双栏交给 `react-resizable-panels` 的 Panel，单栏必须用普通 div ——
    // Panel 的外层会硬编码 `flexBasis: 0`、内层带 `maxWidth: 100%`，
    // 单栏时会把 `mx-auto max-w-[980px]` 的居中布局压坏。
    const chatColumn = (
      <div
        className={
          hasWorkspaceLayout
            ? "flex h-full min-h-0 w-full flex-col overflow-hidden"
            : "flex h-full min-h-0 w-full max-w-[980px] flex-col overflow-hidden"
        }
        id="chat-view"
      >
        {isLeftCollapsed && !isFocusMode ? (
        // 折叠状态
          <div className="flex h-full flex-col items-center py-4">
            <button
              onClick={toggleLeftPanel}
              className="flex h-10 w-10 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
              title="展开聊天区"
            >
              <PanelRightClose className="h-5 w-5" />
            </button>
          </div>
        ) : (
          <>
            <div
              className={cn(
                "cute-chat-header flex items-center justify-between",
                // 头部不再画横线：面板本身已经是带框的卡片，内部再画一条会把
                // 标题框成「卡里套卡」。层级交给间距表达。
                chatHeaderClassName(hasWorkspaceLayout, isFocusMode)
              )}
            >
              {renderHeaderStatus({showModeBadge: hasWorkspaceLayout ? !isFocusMode : true,})}
              {(!hasWorkspaceLayout || !isFocusMode) ? (
                <div className="flex shrink-0 items-center gap-1">
                  {!readOnly && hasReviewEntry ? (
                    <button
                      type="button"
                      onClick={() =>
                        openTaskReview(conversation.sessionId || conversation.id, [])
                      }
                      className="flex h-8 items-center gap-1 rounded-full px-2 text-ui-sm text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
                      title="选择要复盘的请求"
                      aria-label="选择要复盘的请求"
                    >
                      <ClipboardCheck className="h-4 w-4" />
                      <span>复盘</span>
                    </button>
                  ) : null}
                  {/* 智能体入口与文件夹按钮并列；展开面板从头部向下浮出，避免盖住消息。 */}
                  <SubAgentsPanel
                    chat={activeChat}
                    chats={visibleChatList}
                    variant={agentsPanelVariant}
                    onVariantChange={setAgentsPanelVariant}
                    onOpenAgent={openAgentPanel}
                    onOpenDirectory={openSubAgentDirectory}
                  />
                  {canOpenConversationFiles ? (
                    <button
                      type="button"
                      onClick={() => onOpenTaskFiles?.()}
                      className="flex h-8 w-8 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
                      title="查看当前会话的文件"
                      aria-label="查看当前会话的文件"
                    >
                      <FolderOpen className="h-4 w-4" />
                    </button>
                  ) : null}
                  {renderWorkspaceReopenTrigger()}
                </div>
              ) : null}
            </div>

            <div className="relative flex min-h-0 flex-1 flex-col overflow-hidden">
              <Conversation
                contextRef={conversationContextRef}
                className={cn(
                  "chat-fade-bottom min-h-0 flex-1 overflow-hidden",
                  hasWorkspaceLayout && "pt-5"
                  // ⚠️ 水平内边距不能加在这里：use-stick-to-bottom 会在
                  // Conversation 与 Content 之间注入无类名的滚动 div，
                  // 滚动条画在它身上 —— 外层一旦有 padding，滚动条就
                  // 距面板边缘 20px。内边距一律放到 Content 上（见下）。
                )}
              >
                <ConversationContent
                  // scrollClassName 直接命中真正的滚动容器（库的 scrollRef div），
                  // 4px 极细滚动条 + 紧贴面板右缘。
                  scrollClassName="scrollbar-thin"
                  className={chatContentClassName(
                    hasWorkspaceLayout,
                    isFocusMode
                  )}
                >
                  {renderChatDialogues()}
                </ConversationContent>
                <ConversationScrollButton />
              </Conversation>

              <ConversationTurnNavigator
                chats={navigatorChatList}
                virtualRows={virtualTurnRows}
                onJumpToIndex={jumpToTurnIndex}
                onBeforeJump={() =>
                  conversationContextRef.current?.stopScroll()
                }
              />

              {!readOnly ? (
                <motion.div
                  // 从欢迎页切到对话页时，composer 从下方轻轻就位：
                  // 两页的输入区宽高与位置本就接近，弹簧收尾让过渡读作
                  // 「同一个输入框沉到页脚」，而不是「换了一屏」。
                  // reduced-motion 由 CSS 的 motion-reduce 兜底（见 className），
                  // 不在这里读 hook，避免测试环境的 motion mock 缺 useReducedMotion。
                  initial={{
                    y: 12,
                    opacity: 0,
                  }}
                  animate={{
                    y: 0,
                    opacity: 1,
                  }}
                  transition={SPRING_GENTLE}
                  className={cn(
                    "shrink-0 bg-[var(--color-bg)] motion-reduce:translate-none",
                    composerDockClassName(hasWorkspaceLayout, isFocusMode)
                  )}
                  data-composer-dock="true"
                >
                  <div
                    className={cn(
                      "mx-auto w-full",
                      !hasWorkspaceLayout && "max-w-[860px]"
                    )}
                  >
                    {renderComposerStack(`input-${conversation.sessionId}-main`)}
                  </div>
                </motion.div>
              ) : null}
            </div>
          </>
        )}
      </div>
    );

    return (
      <ChatWorkspaceLayout
        chatColumn={chatColumn}
        workspaceContent={renderWorkspaceActivities()}
        workspaceKeepAliveMounted={workspaceKeepAliveMounted}
        hasWorkspaceLayout={hasWorkspaceLayout}
        hasWorkspaceContent={hasWorkspaceContent}
        readOnly={readOnly}
        isFocusMode={isFocusMode}
        isLeftCollapsed={isLeftCollapsed}
        workspaceRef={workspaceRef}
        groupRef={groupRef}
        onLayoutChange={handleLayoutChange}
        onLayoutChanged={notifyResizeEnd}
        onCloseMobileWorkspace={closeMobileWorkspace}
      />
    );
  };

  return (
    <div className="flex h-full w-full justify-center">
      {renderMultAgent()}
    </div>
  );
};

export default ChatView;
