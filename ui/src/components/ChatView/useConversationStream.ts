import { useEffect, useMemo, useRef, useState } from "react";
import type { Dispatch, SetStateAction } from "react";
import { useMemoizedFn } from "ahooks";
import { toast } from "sonner";
import { getUniqId } from "@/utils";
import { buildAgentStreamRequest } from "@/utils/agentRequest";
import {
  clearActiveRun,
  readActiveRun,
  saveActiveRun,
  readSessionCursor,
  updateActiveRunSeq,
  updateActiveRunEvent,
} from "@/utils/activeRunStorage";
import {
  buildConversationTaskData,
  buildTaskFromEventData,
  handleTaskData,
  normalizeEventData,
  settleRootResultConclusion,
} from "@/utils/chat";
import { applyBackgroundTaskSettlement } from "@/utils/chat/backgroundSettlement";
import { applyAgentEventToChat } from "@/utils/chat/agentEventProjection";
import { normalizeAgentUiEvent } from "@/utils/chat/agentEventContract";
import { canBecomeConclusion } from "@/utils/chat/conclusionEligibility";
import { hasConclusionContent } from "@/utils/chat/conclusionContent";
import { readWorkspaceFileEvent } from "@/utils/chat/workspaceFileEvents";
import querySSE from "@/utils/querySSE";
import {
  AGENT_TYPE_PLAN_SOLVE,
  AGENT_TYPE_REACT,
} from "@/utils/agentMode";
import { parseAgentAnswer, type AgentAnswerEnvelope } from "@/utils/sseParsers";
import {
  conversationHistoryApi,
  type ConversationRunReplay,
  type ConversationReplayFrame,
} from "@/services/agentConversation";
import { dispatchSessionRunWake } from "@/events/sessionEvents";
import { isContentlessRunChat } from "@/utils/conversationHistory";
import {
  AgentQuerySubmitError,
  buildAgentSessionStreamUrl,
  submitAgentQuery,
} from "@/services/agentRun";
import {
  isAgentGuidanceMode,
  isAgentHeldMode,
  shouldRetryInjectFailed,
} from "./agentIngressResult";
import {
  ASK_USER_RESUME_EVENT,
  submitAskUserResume,
  type AskUserResumeEventDetail,
} from "@/services/askUser";
import {
  PLAN_APPROVAL_RESUME_EVENT,
  submitPlanApprovalResume,
  type PlanApprovalResumeEventDetail,
} from "@/services/planApproval";
import {
  DESKTOP_CONTROL_RESUME_EVENT,
  submitDesktopControlResume,
  type DesktopControlResumeEventDetail,
} from "@/services/desktopControl";
import type {
  ActiveRunState,
  ConversationDraftController,
  ConversationListKey,
  ThrottledStreamController,
} from "./chatView.types";
import {
  applyWaitingUserInputState,
  cloneWorkspaceTask,
  getLatestRenderableTask,
  hasPendingAskUserQuestion,
  isChatItemFollowable,
  isChatItemRunning,
  isChatItemTerminal,
  isHitlYieldEvent,
  isParentLoopLive,
  planSessionObservation,
  markAskUserQuestionsAnswered,
  markDesktopControlCompleted,
  markPlanApprovalsDecided,
  resolveActionPanelVisibility,
  resolveLatestRunState,
  resolveRunPresence,
  resolveWorkspaceCaption,
  shouldForceTimelineFlush,
  shouldRefreshWorkspaceTask,
  shouldStopForegroundLoading,
  WAITING_USER_HELP_HINT,
} from "./streamState";
import {
  planEmptyStreamClose,
  planFollowIdleReplay,
  planObservationClose,
  planRootResultLoading,
  resolveFollowInitialEventSeq,
  resolveFollowEndedStatus,
  resolveRunReplayState,
  shouldMarkStreamGap,
} from "./stream/plans";

export { isContentlessRunChat };

function isLlmRetryEvent(eventData?: MESSAGE.EventData | null): boolean {
  return (
    eventData?.messageType === "llm_retry" ||
    eventData?.resultMap?.messageType === "llm_retry"
  );
}

const SESSION_CONTROL_PACKAGES = new Set([
  "heartbeat",
  "follow_idle",
  "follow_pending",
  "background_task_settled",
  "run_wake",
  "run_wake_failed",
  "workspace_file",
]);

const SESSION_CARD_PATCH_PACKAGES = new Set([
  "background_task_settled",
  "run_wake",
  "run_wake_failed",
]);

export function isSessionControlPackage(packageType?: string): boolean {
  return SESSION_CONTROL_PACKAGES.has(String(packageType || ""));
}

/**
 * 根 result 的结论只接受“有内容”的 payload。
 *
 * <p>空 `result` 外壳不是用户可见终答：既不能覆盖上一轮结论，也不能让
 * 单 run / 后台唤醒 turn 显示成“任务已完成”。</p>
 */
export function buildContentConclusion(
  eventData: MESSAGE.EventData
): CHAT.Task | undefined {
  const conclusion = buildTaskFromEventData(eventData) as CHAT.Task;
  return hasConclusionContent(conclusion) ? conclusion : undefined;
}

/** 只更新卡片/新 run 的会话帧；主 SSE 关闭后仍需要接收。 */
function isSessionCardPatchFrame(data: AgentAnswerEnvelope): boolean {
  return SESSION_CARD_PATCH_PACKAGES.has(String(data.packageType || ""));
}

/** wake_failed 只能操作事件所属会话的快照；找不到快照时直接丢弃事件。 */
export function planWakeFailedSnapshot(input: {
  conversationId: string;
  requestId: string;
  snapshots: Map<string, CHAT.ConversationHistory>;
  currentConversation: CHAT.ConversationHistory;
}): CHAT.ConversationHistory | undefined {
  const snapshot =
    input.snapshots.get(input.conversationId) ||
    (input.currentConversation.id === input.conversationId
      ? input.currentConversation
      : undefined);
  if (!snapshot) {
    return undefined;
  }
  return (snapshot.chatList || []).some((item) => item.requestId === input.requestId)
    ? snapshot
    : undefined;
}

/** 同一 requestId 的重复 finished 帧只允许触发一次会话文件刷新。 */
export function claimTurnSettledRefresh(
  requestId: string,
  settledRequestIds: Set<string>
): boolean {
  if (!requestId || settledRequestIds.has(requestId)) {
    return false;
  }
  settledRequestIds.add(requestId);
  while (settledRequestIds.size > TURN_SETTLED_REFRESH_MAX) {
    const oldest = settledRequestIds.values().next().value;
    if (oldest === undefined) {
      break;
    }
    settledRequestIds.delete(oldest);
  }
  return true;
}

type UseConversationStreamOptions = {
  conversation: CHAT.ConversationHistory;
  readOnly?: boolean;
  onConversationChange: (
    conversationId: string,
    nextConversation: CHAT.ConversationHistory
  ) => void;
  onPrepareStreamingWorkspace?: () => void;
  onTokenUseUp?: () => void;
  onTurnSettled?: () => void;
  onWorkspaceFilesChanged?: (sessionId: string, files: CHAT.TFile[]) => void;
  /** 控制流重连/首次建立时强制与服务端 /files 对齐，补偿漏帧。 */
  onWorkspaceFilesSync?: (sessionId: string) => void;
};

type UseConversationStreamResult = {
  taskList: CHAT.Task[];
  workspaceStreamTask?: CHAT.Task;
  workspaceCaption?: string;
  activeRunState?: ActiveRunState;
  setActiveRunState: Dispatch<SetStateAction<ActiveRunState | undefined>>;
  plan?: CHAT.Plan;
  showAction: boolean;
  changeActionStatus: (status: boolean) => void;
  loading: boolean;
  streamingThoughtMap: Record<string, string>;
  sendMessage: (inputInfo: CHAT.TInputInfo) => void;
  stopActiveRun: () => Promise<void>;
  /** 向进行中的 run 注入用户指导（不开新 SSE） */
  injectActiveRun: (text: string, clientMessageId?: string) => Promise<boolean | "new_run" | "held">;
  regenerateLastMessage: () => void;
  /** 撤销末轮并返回 user query；busy 时返回 null */
  undoLastUserTurn: () => string | null;
};

const CONNECTION_LOST_HINT = "连接暂时断开，任务仍在后台执行";
const CONCURRENT_RUN_HINT =
  "已有任务在进行中，请等待完成或先停止后再试";
const HELD_MESSAGE_HINT = "消息已保留，发送新消息后继续";

/** inject 应答 new_run 后允许重开新 run 的次数上限，防止后端持续应答时无限递归。 */
const MESSAGE_INJECT_RETRY_CAP = 3;

type IngressRetry = {
  requestId: string;
  count: number;
};

/** 终态失败提示：按状态查表，避免嵌套三元表达式。 */
const TERMINAL_FAILURE_TIPS: Record<string, string> = {
  FAILED: "本轮未能完成",
  STOPPED: "已停止",
  TIMEOUT: "任务执行超时",
};

function withoutStaleDisconnectTip(chat: CHAT.ChatItem): CHAT.ChatItem {
  if (chat.tip !== CONNECTION_LOST_HINT) {
    return chat;
  }
  return {
    ...chat,
    tip: ""
  };
}
const FOLLOW_RECONNECT_BASE_DELAY = 800;
const FOLLOW_RECONNECT_MAX_DELAY = 15_000;
/** 主动释放的观察流只需在回调到达前保留；设上限防止长会话无限累积。 */
const RELEASED_OBSERVATIONS_MAX = 64;
/** 同一 requestId 的结算去重表；长会话内也必须有界。 */
const TURN_SETTLED_REFRESH_MAX = 128;
/**
 * 连续重连失败的次数上限（每收到一帧就清零）。
 *
 * 用尽后不再排 timer，改为按账本终态收口：后端已无投影时每次重挂都会立刻 EOF，
 * 若只退避不封顶，会话会被永久钉在「工作中」（`loading` 恒为 true）。
 */
const FOLLOW_RECONNECT_ATTEMPT_CAP = 20;

/** 每个会话至多一条活 SSE；切走时拆掉非当前会话，同一时刻只观察正在看的那一条。 */
type LiveStreamEntry = {
  conversationId: string;
  requestId: string;
  controller: AbortController;
};

/** 断流后后台会话也能 follow：不依赖当前前台 conversationRef。 */
type FollowReconnectContext = {
  conversationId: string;
  sessionId: string;
  requestId: string;
  productType?: string;
  isClusterMode?: boolean;
  seedChat: CHAT.ChatItem;
};

/** 重连次数用尽后的兜底收口：按账本终态落 loading=false。 */
type FollowReconnectSettle = () => Promise<void>;

function useRafThrottle<TValue>(
  initialValue: TValue,
  interval: number,
  onFlush: (value: TValue) => void
): ThrottledStreamController<TValue> {
  const frameRef = useRef<number | null>(null);
  const pendingRef = useRef(initialValue);
  const lastFlushAtRef = useRef(0);

  const cancel = useMemoizedFn(() => {
    if (frameRef.current !== null) {
      cancelAnimationFrame(frameRef.current);
      frameRef.current = null;
    }
  });

  const flush = useMemoizedFn((force = false) => {
    const now = performance.now();
    if (!force && now - lastFlushAtRef.current < interval) {
      return;
    }
    lastFlushAtRef.current = now;
    const nextValue = pendingRef.current;
    pendingRef.current = initialValue;
    onFlush(nextValue);
  });

  const schedule = useMemoizedFn((
    updater: TValue | ((current: TValue) => TValue),
    force = false
  ) => {
    pendingRef.current =
      typeof updater === "function"
        ? (updater as (current: TValue) => TValue)(pendingRef.current)
        : updater;

    if (force) {
      cancel();
      flush(true);
      return;
    }

    if (frameRef.current !== null) {
      return;
    }

    const requestNextFrame = () => {
      frameRef.current = requestAnimationFrame(() => {
        frameRef.current = null;
        const now = performance.now();
        if (now - lastFlushAtRef.current < interval) {
          requestNextFrame();
          return;
        }
        flush(true);
      });
    };

    requestNextFrame();
  });

  const reset = useMemoizedFn((value: TValue) => {
    cancel();
    pendingRef.current = value;
    lastFlushAtRef.current = 0;
  });

  return useMemo(() => ({
    cancel,
    flush,
    schedule,
    reset,
  }), [cancel, flush, reset, schedule]);
}

function getItemRequestId(item: unknown): string | undefined {
  if (!item || typeof item !== "object") {
    return undefined;
  }
  const requestId = (item as { requestId?: unknown }).requestId;
  return typeof requestId === "string" ? requestId : undefined;
}

function replaceConversationListItem<TItem>(
  conversation: CHAT.ConversationHistory,
  key: ConversationListKey,
  item: TItem,
  targetRequestId = getItemRequestId(item)
) {
  const prevList = [...((conversation[key] as unknown as TItem[]) || [])];
  if (targetRequestId) {
    const nextList: TItem[] = [];
    let replaced = false;
    for (const candidate of prevList) {
      if (getItemRequestId(candidate) === targetRequestId) {
        if (!replaced) {
          nextList.push(item);
          replaced = true;
        }
        continue;
      }
      nextList.push(candidate);
    }
    if (!replaced) {
      return conversation;
    }
    return {
      ...conversation,
      [key]: nextList,
    } as CHAT.ConversationHistory;
  }
  if (!prevList.length) {
    return conversation;
  }
  prevList[prevList.length - 1] = item;
  return {
    ...conversation,
    [key]: prevList,
  } as CHAT.ConversationHistory;
}

export function replaceChatAtIndex<T>(
  list: readonly T[],
  index: number,
  item: T
): T[] {
  const next = list.slice();
  next[index] = item;
  return next;
}

export function createConversationDraftController<TItem>(
  conversationId: string,
  initialConversation: CHAT.ConversationHistory,
  listKey: ConversationListKey,
  commit: (conversationId: string, nextConversation: CHAT.ConversationHistory) => void,
  getLatest?: () => CHAT.ConversationHistory | undefined
): ConversationDraftController<TItem> {
  let snapshot = initialConversation;

  return {
    conversationId,
    getSnapshot: () => snapshot,
    replaceLastItem: (item) => {
      const base = getLatest?.() || snapshot;
      snapshot = replaceConversationListItem(base, listKey, item);
      return snapshot;
    },
    replaceItem: (item, targetRequestId) => {
      const base = getLatest?.() || snapshot;
      snapshot = replaceConversationListItem(base, listKey, item, targetRequestId);
      return snapshot;
    },
    commit: (nextConversation) => {
      snapshot = nextConversation;
      commit(conversationId, snapshot);
    },
  };
}

export function createDraftConversation(
  baseConversation: CHAT.ConversationHistory,
  overrides: Partial<CHAT.ConversationHistory>
) {
  return {
    ...baseConversation,
    chatTitle: baseConversation.chatTitle || overrides.chatTitle || "",
    title:
      baseConversation.title === "新对话" && overrides.chatTitle
        ? overrides.chatTitle.slice(0, 30)
        : baseConversation.title,
    ...overrides,
  };
}

function createRunningChat(
  inputInfo: CHAT.TInputInfo,
  sessionId: string,
  requestId: string,
  isClusterMode?: boolean
): CHAT.ChatItem {
  return {
    query: inputInfo.message!,
    files: inputInfo.files!,
    responseType: "txt",
    sessionId,
    requestId,
    agentType: isClusterMode ? AGENT_TYPE_PLAN_SOLVE : AGENT_TYPE_REACT,
    loading: true,
    requestAccepted: false,
    forceStop: false,
    tasks: [],
    thought: "",
    response: "",
    taskStatus: 0,
    tip: "",
    multiAgent: { tasks: [] },
    replayLoaded: true,
    metrics: { status: "RUNNING" },
  };
}

/** 新一轮尚未收到模型 usage 前，沿用上一轮最近的真实上下文快照。 */
export function resolveLatestContextUsage(
  chatList: readonly CHAT.ChatItem[]
): CHAT.ContextUsage | undefined {
  for (let index = chatList.length - 1; index >= 0; index -= 1) {
    const usage = chatList[index]?.contextUsage;
    if (
      usage &&
      typeof usage.promptTokens === "number" &&
      Number.isFinite(usage.promptTokens) &&
      usage.promptTokens >= 0
    ) {
      return { ...usage };
    }
  }
  return undefined;
}

/**
 * guard error 没有结构化 eventData 时，前端需要补一条失败总结，
 * 否则多智能体对话会停留在 loading 态，看不到明确的失败结论。
 */
export function applyGuardError(
  currentChat: CHAT.ChatItem,
  errorText: string
): CHAT.ChatItem {
  const nextErrorText = errorText || "当前请求处理失败，请稍后重试";

  return {
    ...currentChat,
    loading: false,
    tip: nextErrorText,
    metrics: {
      ...(currentChat.metrics || {}),
      status: "FAILED",
    },
    conclusion: {
      id: `${currentChat.requestId}-guard-error`,
      messageId: `${currentChat.requestId}-guard-error`,
      requestId: currentChat.requestId,
      messageTime: String(Date.now()),
      messageType: "task_summary",
      finish: true,
      isFinal: true,
      result: nextErrorText,
      resultMap: {
        taskSummary: nextErrorText,
        fileList: [],
        isFinal: true,
      },
    } as CHAT.Task,
  };
}

/**
 * 常驻控制流建连条件：有 chat 内容，且对应 session 已经服务端落库。
 * 前端新建会话的 sessionId 在首条 POST 返回前只是草稿，不能建流。
 */
export function shouldOpenSessionControlStream(params: {
  readOnly: boolean;
  sessionId?: string;
  hasChats: boolean;
  unpersisted: boolean;
}): boolean {
  return (
    !params.readOnly &&
    Boolean(params.sessionId) &&
    params.hasChats &&
    !params.unpersisted
  );
}

/**
 * 乐观壳在 POST 返回前 `requestAccepted=false`；此时 run 行尚未落库，
 * 不能订阅 run timeline 流。
 */
export function shouldObserveRunTimeline(
  chat: Pick<CHAT.ChatItem, "requestId" | "requestAccepted"> | undefined
) {
  return Boolean(chat?.requestId) && chat?.requestAccepted !== false;
}

export function useConversationStream(
  options: UseConversationStreamOptions
): UseConversationStreamResult {
  const {
    conversation,
    readOnly = false,
    onConversationChange,
    onPrepareStreamingWorkspace,
    onTokenUseUp,
    onTurnSettled,
    onWorkspaceFilesChanged,
    onWorkspaceFilesSync,
  } = options;

  const [taskList, setTaskList] = useState<CHAT.Task[]>([]);
  const [workspaceStreamTask, setWorkspaceStreamTask] = useState<CHAT.Task>();
  const [activeRunState, setActiveRunState] = useState<ActiveRunState>();
  const [plan, setPlan] = useState<CHAT.Plan>();
  const [showAction, setShowAction] = useState(false);
  const [loading, setLoading] = useState(false);
  const [streamingThoughtMap, setStreamingThoughtMap] = useState<Record<string, string>>({});
  /** 首条消息被服务端接受后自增，触发常驻控制流重新评估建连时机。 */
  const [sessionReadyVersion, setSessionReadyVersion] = useState(0);
  const conversationIdRef = useRef(conversation.id);
  const conversationRef = useRef(conversation);
  const activeRequestIdRef = useRef<string | null>(null);
  const streamAbortControllerRef = useRef<AbortController | null>(null);
  const liveStreamsRef = useRef<Map<string, LiveStreamEntry>>(new Map());
  /** 切会话主动拆掉的观察流。关闭回调看到它就返回，避免当成断线去重连。 */
  const releasedObservationsRef = useRef<Set<AbortController>>(new Set());
  /** follow_idle 回放进行中的 requestId。页签恢复不要再叠一次 GET。 */
  const idleResyncRequestIdsRef = useRef<Set<string>>(new Set());
  const applySessionObservationRef = useRef<
    (conversationId: string, chats: CHAT.ChatItem[]) => void
  >(() => {});
  const followReconnectTimersRef = useRef<Map<string, number>>(new Map());
  const followReconnectAttemptsRef = useRef<Map<string, number>>(new Map());
  const followReconnectContextsRef = useRef<Map<string, FollowReconnectContext>>(
    new Map()
  );
  /**
   * 重连次数用尽时的兜底收口（按账本终态落 loading=false）。
   *
   * 由每条 follow 流自己注册：scheduleFollowReconnect 在 attempt 达上限时调用，
   * 避免「后端已无投影 / 空流」的任何遗漏路径让前端无限重挂、UI 永久停在「工作中」。
   */
  const followReconnectSettleRef = useRef<Map<string, FollowReconnectSettle>>(
    new Map()
  );
  /** 各会话最新快照，供后台 follow 重连时 draft 使用（避免用前台 conversation 覆盖）。 */
  const conversationSnapshotsRef = useRef<Map<string, CHAT.ConversationHistory>>(
    new Map()
  );
  const lastEventSeqRef = useRef<Map<string, number>>(new Map());
  const runReplayRequestsRef = useRef<Map<string, Promise<ConversationRunReplay>>>(
    new Map()
  );
  const skipInjectRef = useRef(false);
  const turnSettledRefreshRef = useRef(new Set<string>());

  const notifyTurnSettled = useMemoizedFn((requestId: string) => {
    if (claimTurnSettledRefresh(requestId, turnSettledRefreshRef.current)) {
      onTurnSettled?.();
    }
  });

  /**
   * Workspace file events are published to a session-level file list instead
   * of becoming timeline tasks. Child relays carry workspaceOnly so they can
   * update the file tree without crossing the sub-agent content boundary.
   */
  const applyStreamEventData = useMemoizedFn(
    (eventData: MESSAGE.EventData, currentChat: CHAT.ChatItem) => {
      const workspaceEvent = readWorkspaceFileEvent(eventData);
      if (workspaceEvent?.files.length) {
        onWorkspaceFilesChanged?.(
          workspaceEvent.rootSessionId || conversation.sessionId,
          workspaceEvent.files
        );
      }
      return workspaceEvent?.workspaceOnly
        ? currentChat
        : (applyAgentEventToChat(currentChat, {
          frame: {
            reqId: String(eventData.taskId || eventData.messageId || ""),
            status: String(
              (eventData.resultMap as unknown as Record<string, unknown> | undefined)?.status
              || eventData.messageType
              || ""
            ),
            finished: Boolean(eventData.resultMap?.finish),
            resultMap: { eventData },
          },
          eventData,
        }), currentChat);
    }
  );

  const clearFollowReconnectTimer = useMemoizedFn((requestId?: string) => {
    if (requestId) {
      const timer = followReconnectTimersRef.current.get(requestId);
      if (timer != null) {
        window.clearTimeout(timer);
        followReconnectTimersRef.current.delete(requestId);
      }
      return;
    }
    followReconnectTimersRef.current.forEach((timer) => window.clearTimeout(timer));
    followReconnectTimersRef.current.clear();
  });

  const bindForegroundStream = useMemoizedFn(
    (conversationId: string, requestId: string, controller: AbortController) => {
      liveStreamsRef.current.set(conversationId, {
        conversationId,
        requestId,
        controller,
      });
      if (conversationRef.current.id === conversationId) {
        streamAbortControllerRef.current = controller;
        activeRequestIdRef.current = requestId;
      }
    }
  );

  const unbindLiveStream = useMemoizedFn(
    (conversationId: string, controller?: AbortController) => {
      const entry = liveStreamsRef.current.get(conversationId);
      if (!entry) {
        return;
      }
      if (controller && entry.controller !== controller) {
        return;
      }
      liveStreamsRef.current.delete(conversationId);
      if (streamAbortControllerRef.current === entry.controller) {
        streamAbortControllerRef.current = null;
      }
      if (
        conversationRef.current.id === conversationId &&
        activeRequestIdRef.current === entry.requestId
      ) {
        activeRequestIdRef.current = null;
      }
    }
  );

  const hasLiveStream = useMemoizedFn(
    (conversationId: string, requestId: string) => {
      const entry = liveStreamsRef.current.get(conversationId);
      return (
        !!entry &&
        entry.requestId === requestId &&
        !entry.controller.signal.aborted
      );
    }
  );

  /**
   * 根会话文件事件总线帧：只更新左侧文件列表，不进入任何聊天时间线。
   * 主对话流、续跑流和常驻控制流都会收到同一条帧，必须幂等消费。
   */
  const applyWorkspaceFileControlFrame = useMemoizedFn(
    (data: AgentAnswerEnvelope, fallbackSessionId: string): boolean => {
      if (data.packageType !== "workspace_file") {
        return false;
      }
      const workspaceEvent = readWorkspaceFileEvent(
        normalizeEventData(data.resultMap?.eventData)
      );
      if (workspaceEvent?.files.length) {
        onWorkspaceFilesChanged?.(
          workspaceEvent.rootSessionId || fallbackSessionId,
          workspaceEvent.files
        );
      }
      return true;
    }
  );

  const hasConversationLiveStream = useMemoizedFn((conversationId: string) => {
    const entry = liveStreamsRef.current.get(conversationId);
    return !!entry && !entry.controller.signal.aborted;
  });

  const markObservationReleased = useMemoizedFn((controller: AbortController) => {
    const released = releasedObservationsRef.current;
    released.add(controller);
    while (released.size > RELEASED_OBSERVATIONS_MAX) {
      const oldest = released.values().next().value;
      if (oldest === undefined) {
        break;
      }
      released.delete(oldest);
    }
  });

  const releaseLiveObservation = useMemoizedFn((conversationId: string) => {
    const entry = liveStreamsRef.current.get(conversationId);
    if (!entry) {
      return;
    }
    markObservationReleased(entry.controller);
    clearFollowReconnectTimer(entry.requestId);
    followReconnectContextsRef.current.delete(entry.requestId);
    followReconnectSettleRef.current.delete(entry.requestId);
    liveStreamsRef.current.delete(conversationId);
    if (streamAbortControllerRef.current === entry.controller) {
      streamAbortControllerRef.current = null;
    }
    if (
      conversationRef.current.id === conversationId &&
      activeRequestIdRef.current === entry.requestId
    ) {
      activeRequestIdRef.current = null;
    }
    entry.controller.abort();
  });

  const workspaceTaskThrottle = useRafThrottle<CHAT.Task | undefined>(
    undefined,
    32,
    (task) => setWorkspaceStreamTask(task)
  );
  const thoughtThrottle = useRafThrottle<Record<string, string>>(
    {},
    48,
    (pendingThoughtMap) => {
      const pendingEntries = Object.entries(pendingThoughtMap);
      if (!pendingEntries.length) {
        return;
      }

      setStreamingThoughtMap((previous) => {
        let changed = false;
        const next = { ...previous };

        pendingEntries.forEach(([requestId, thought]) => {
          if (next[requestId] !== thought) {
            next[requestId] = thought;
            changed = true;
          }
        });

        return changed ? next : previous;
      });
    }
  );
  const resetWorkspaceTaskThrottle = workspaceTaskThrottle.reset;
  const resetThoughtThrottle = thoughtThrottle.reset;
  const cancelWorkspaceTaskThrottle = workspaceTaskThrottle.cancel;
  const cancelThoughtThrottle = thoughtThrottle.cancel;

  const commitConversation = useMemoizedFn(
    (conversationId: string, nextConversation: CHAT.ConversationHistory) => {
      const stamped = {
        ...nextConversation,
        updatedAt: Date.now(),
      };
      conversationSnapshotsRef.current.set(conversationId, stamped);
      onConversationChange(conversationId, stamped);
    }
  );

  const patchChatByRequestId = useMemoizedFn((
    conversationId: string,
    targetRequestId: string,
    data: AgentAnswerEnvelope
  ) => {
    const snapshot =
      conversationSnapshotsRef.current.get(conversationId) ||
      conversationRef.current;
    const chatList = snapshot.chatList || [];
    const index = chatList.findIndex((chat) => chat.requestId === targetRequestId);
    if (index < 0) {
      return;
    }
    let chat = chatList[index];
    const eventData = normalizeEventData(data.resultMap?.eventData);
    if (eventData) {
      chat = applyStreamEventData(eventData, chat);
      chat = handleTaskData(
        chat,
        snapshot.collaborationMode === "cluster",
        chat.multiAgent
      ).currentChat;
      const isRootResult =
        eventData.resultMap?.messageType === "result" &&
        canBecomeConclusion(
          normalizeAgentUiEvent({ eventData }),
          { frame: { ...data, reqId: eventData.resultMap?.requestId || "" } as unknown as ConversationReplayFrame }
        );
      if (isRootResult) {
        const conclusion = buildContentConclusion(eventData);
        chat = {
          ...chat,
          ...(conclusion ? { conclusion } : {}),
          loading: false,
          tip: "",
          metrics: {
            ...(chat.metrics || {}),
            status: data.finished ? "SUCCESS" : chat.metrics?.status || "RUNNING",
          },
        };
      }
    }
    if (
      data.finished &&
      !hasPendingAskUserQuestion(chat)
    ) {
      chat = {
        ...chat,
        loading: false,
        tip: "",
        metrics: {
          ...(chat.metrics || {}),
          status: "SUCCESS",
        },
      };
    }
    const nextChatList = replaceChatAtIndex(chatList, index, chat);
    commitConversation(conversationId, {
      ...snapshot,
      chatList: nextChatList,
    });
  });

  const patchBackgroundTaskSettlement = useMemoizedFn((
    conversationId: string,
    data: AgentAnswerEnvelope
  ) => {
    const payload = (data.resultMap || {}) as Record<string, unknown>;
    const parentRequestId = String(payload.parentRequestId || "");
    if (!parentRequestId) {
      return false;
    }
    const snapshot =
      conversationSnapshotsRef.current.get(conversationId) ||
      conversationRef.current;
    const chatList = snapshot.chatList || [];
    const index = chatList.findIndex((chat) => chat.requestId === parentRequestId);
    if (index < 0) {
      return false;
    }
    const nextChat = applyBackgroundTaskSettlement(chatList[index], payload);
    if (nextChat === chatList[index]) {
      // 父卡已终态 / 非终态帧：事件本身已消费，只是无需改动。
      return true;
    }
    commitConversation(conversationId, {
      ...snapshot,
      chatList: replaceChatAtIndex(chatList, index, nextChat),
    });
    return true;
  });

  const backgroundControlStreamsRef = useRef(new Map<string, AbortController>());
  const backgroundControlReconnectTimersRef = useRef(new Map<string, number>());
  /**
   * 只存在于前端的会话：点击「新建会话」时生成 sessionId，直到首条消息被
   * POST 接受前，服务端都没有这条 session 行。这期间不能建常驻控制流，
   * 否则建连回调里的 `GET /files` 会拿到「当前会话不存在」并弹全局 toast。
   */
  const unpersistedSessionIdsRef = useRef(new Set<string>());

  const ensureBackgroundControlStream = useMemoizedFn((
    conversationId: string,
    sessionId: string
  ) => {
    if (backgroundControlStreamsRef.current.has(conversationId)) {
      return;
    }
    const pendingTimer = backgroundControlReconnectTimersRef.current.get(conversationId);
    if (pendingTimer !== undefined) {
      window.clearTimeout(pendingTimer);
      backgroundControlReconnectTimersRef.current.delete(conversationId);
    }
    const controller = new AbortController();
    backgroundControlStreamsRef.current.set(conversationId, controller);
    let sawAnyFrame = false;
    querySSE(
      {
        method: "GET",
        body: null,
        lastEventId: undefined,
        signal: controller.signal,
        retryOnError: false,
        handleEventId: (eventId) => updateActiveRunEvent(sessionId, eventId),
        handleOpen: () => {
          // 控制流每次建连（含断线重连）都与权威清单对齐一次，补偿无 eventSeq 的漏帧。
          onWorkspaceFilesSync?.(sessionId);
        },
        parser: parseAgentAnswer,
        handleMessage: (data) => {
          sawAnyFrame = true;
          if (applyWorkspaceFileControlFrame(data, sessionId)) {
            return true;
          }
          if (!isSessionCardPatchFrame(data)) {
            // 不关心的帧正常消费游标，避免每次重连都从旧位置重放。
            return true;
          }
          let applied = true;
          if (data.packageType === "background_task_settled") {
            applied = patchBackgroundTaskSettlement(conversationId, data);
          } else if (data.packageType === "run_wake") {
            applied = handleBackgroundRunWake(conversationId, data);
          } else if (data.packageType === "run_wake_failed") {
            applied = handleBackgroundRunWakeFailed(conversationId, data);
          }
          // 父卡片/会话快照尚未就绪时保留游标，重连后重放，不能把终态帧吞掉。
          return applied;
        },
        handleError: () => {},
        handleClose: () => {
          backgroundControlStreamsRef.current.delete(conversationId);
          if (controller.signal.aborted || !sawAnyFrame) {
            return;
          }
          const timer = window.setTimeout(() => {
            backgroundControlReconnectTimersRef.current.delete(conversationId);
            ensureBackgroundControlStream(conversationId, sessionId);
          }, 1000);
          backgroundControlReconnectTimersRef.current.set(conversationId, timer);
        },
      },
      buildAgentSessionStreamUrl({
        sessionId,
        lastEventSeq: readSessionCursor(sessionId),
        keepAlive: true,
      })
    );
  });

  const requestRunReplay = useMemoizedFn((requestId: string) => {
    const inFlight = runReplayRequestsRef.current.get(requestId);
    if (inFlight) {
      return inFlight;
    }

    const request = conversationHistoryApi
      .getRunReplay(requestId)
      .finally(() => {
        // 失败也释放锁，下一次 follow_idle 或重新进入会话可以重试。
        runReplayRequestsRef.current.delete(requestId);
      });
    runReplayRequestsRef.current.set(requestId, request);
    return request;
  });

  const resyncAfterFollowIdle = useMemoizedFn(
    async (
      conversationId: string,
      requestId: string,
      getFallbackSnapshot: () => CHAT.ConversationHistory
    ) => {
      const replay = await requestRunReplay(requestId);
      const snapshot =
        conversationSnapshotsRef.current.get(conversationId) ||
        getFallbackSnapshot();
      return {
        replay,
        ...resolveRunReplayState(snapshot, replay),
      };
    }
  );

  /**
   * 用账本回放给单个 run 做终态水合。
   *
   * 停止请求成功后，服务端已经完成根/子 run、LLM 与 tool 行的结算；但停止时
   * 关闭旧流后，新观察流可能只收到一个没有 eventData 的 finished 外壳。传输层
   * 不能据此猜 SUCCESS，否则会出现“主卡成功、Agent 卡仍运行、名册仍 2 运行”。
   *
   * 这里直接把 run replay 合并回当前会话，让主卡、Agent 卡、名册、详情和输入框
   * 从同一份账本事实一起刷新。只接受终态，RUNNING 说明结算尚未可见，调用方继续 follow。
   */
  const applyTerminalRunReplay = useMemoizedFn(
    async (conversationId: string, requestId: string): Promise<boolean> => {
      const baseConversation =
        conversationSnapshotsRef.current.get(conversationId) ||
        conversationRef.current;
      const { replay, history, chat, status } = await resyncAfterFollowIdle(
        conversationId,
        requestId,
        () => baseConversation
      );
      if (!chat || !isChatItemTerminal(chat)) {
        return false;
      }

      const settledChat: CHAT.ChatItem = {
        ...chat,
        loading: false,
        tip: status === "FAILED" ? replay.errorMsg || "" : "",
        metrics: {
          ...(chat.metrics || {}),
          status,
        },
      };
      const nextHistory: CHAT.ConversationHistory = {
        ...history,
        id: conversationId,
        sessionId: baseConversation.sessionId,
        chatList: (history.chatList || []).map((item) =>
          item.requestId === requestId ? settledChat : item
        ),
      };

      clearActiveRun(requestId);
      followReconnectContextsRef.current.delete(requestId);
      followReconnectAttemptsRef.current.delete(requestId);
      clearFollowReconnectTimer(requestId);
      const live = liveStreamsRef.current.get(conversationId);
      if (live?.requestId === requestId) {
        markObservationReleased(live.controller);
        live.controller.abort();
        unbindLiveStream(conversationId, live.controller);
      }
      if (
        conversationRef.current.id === conversationId &&
        activeRequestIdRef.current === requestId
      ) {
        activeRequestIdRef.current = null;
      }

      commitConversation(conversationId, nextHistory);
      if (conversationRef.current.id === conversationId) {
        setLoading(false);
        const taskData = handleTaskData(
          settledChat,
          baseConversation.collaborationMode === "cluster",
          settledChat.multiAgent
        );
        setTaskList(taskData.taskList);
        setPlan(taskData.plan);
        setShowAction(
          resolveActionPanelVisibility({ taskList: taskData.taskList })
        );
        const latestTask = getLatestRenderableTask(taskData.currentChat);
        setWorkspaceStreamTask(
          latestTask ? cloneWorkspaceTask(latestTask) : undefined
        );
      }
      return true;
    }
  );

  useEffect(() => {
    conversationSnapshotsRef.current.set(conversation.id, conversation);
  }, [conversation]);

  const scheduleStreamingThought = useMemoizedFn((requestId: string, thought: string, force = false) => {
    thoughtThrottle.schedule((current) => ({
      ...current,
      [requestId]: thought,
    }), force);
  });

  const scheduleWorkspaceStreamTask = useMemoizedFn((chat: CHAT.ChatItem, force = false) => {
    const latestTask = getLatestRenderableTask(chat);
    if (!latestTask) {
      return;
    }

    workspaceTaskThrottle.schedule(cloneWorkspaceTask(latestTask), force);
  });

  const changeActionStatus = useMemoizedFn((status: boolean) => {
    setShowAction(status);
  });

  useEffect(() => {
    conversationRef.current = conversation;
  }, [conversation]);

  const latestChat = conversation.chatList?.[conversation.chatList.length - 1];
  const latestChatTerminal = isChatItemTerminal(latestChat);
  useEffect(() => {
    // 终态是比任何观察流都更晚到达的事实：无论停止、回放还是后台结算先写回
    // 主卡，都不能再让滞后的 loading 把停止按钮和「正在推进任务」留在界面上。
    if (latestChatTerminal) {
      setLoading(false);
    }
  }, [conversation.id, latestChatTerminal]);

  useEffect(() => {
    // 切会话只清理结算去重记录；同一会话内重复 finished 仍只刷新一次。
    if (conversationIdRef.current !== conversation.id) {
      turnSettledRefreshRef.current.clear();
      conversationIdRef.current = conversation.id;
    }
    // 切会话只保留当前这一条观察流；断线或仍在跑则先拆再 follow。
    resetWorkspaceTaskThrottle(undefined);
    resetThoughtThrottle({});
    setTaskList([]);
    setWorkspaceStreamTask(undefined);
    setActiveRunState(undefined);
    setPlan(undefined);
    setShowAction(false);
    setStreamingThoughtMap({});

    const conversationId = conversation.id;
    for (const streamId of liveStreamsRef.current.keys()) {
      if (streamId !== conversationId) {
        releaseLiveObservation(streamId);
      }
    }
    backgroundControlStreamsRef.current.forEach((controller, id) => {
      if (id !== conversationId) {
        controller.abort();
        backgroundControlStreamsRef.current.delete(id);
        const timer = backgroundControlReconnectTimersRef.current.get(id);
        if (timer !== undefined) {
          window.clearTimeout(timer);
          backgroundControlReconnectTimersRef.current.delete(id);
        }
      }
    });
    const latestRunningChat = [...conversationRef.current.chatList]
      .reverse()
      .find((chat) => isChatItemRunning(chat) && chat.requestId);
    const live = liveStreamsRef.current.get(conversationId);

    if (latestRunningChat?.requestId) {
      // 刷新后由 Home 从 Ledger 恢复的 RUNNING run 仍然可以被用户显式停止，
      // 但网络断开本身不会在这里被改写成 STOPPED。
      activeRequestIdRef.current = latestRunningChat.requestId;
      setLoading(Boolean(latestRunningChat.loading));
      if (
        live &&
        live.requestId === latestRunningChat.requestId &&
        !live.controller.signal.aborted
      ) {
        streamAbortControllerRef.current = live.controller;
      } else {
        streamAbortControllerRef.current = null;
      }
    } else {
      activeRequestIdRef.current = null;
      streamAbortControllerRef.current = null;
      setLoading(false);
    }
    applySessionObservationRef.current(
      conversationId,
      conversation.chatList || []
    );
  }, [
    conversation.id,
    resetThoughtThrottle,
    resetWorkspaceTaskThrottle,
  ]);

  /**
   * 会话有内容后建立常驻控制流：后台结算、唤醒和文件事件不再依赖
   * “根 result 先到”这个时机，刷新/切会话/从会话树进来都能收到。
   * 空会话、以及尚未被 POST 接受的新会话都不发请求：此刻 session 行还不存在。
   */
  const hasConversationChat = conversation.chatList.length > 0;
  useEffect(() => {
    if (
      !shouldOpenSessionControlStream({
        readOnly,
        sessionId: conversation.sessionId,
        hasChats: hasConversationChat,
        unpersisted: unpersistedSessionIdsRef.current.has(conversation.sessionId),
      })
    ) {
      return;
    }
    ensureBackgroundControlStream(conversation.id, conversation.sessionId);
  }, [
    conversation.id,
    conversation.sessionId,
    ensureBackgroundControlStream,
    hasConversationChat,
    readOnly,
    sessionReadyVersion,
  ]);

  const runningFollowKey = useMemo(() => {
    if (readOnly) {
      return null;
    }
    const latestRunningChat = [...conversation.chatList]
      .reverse()
      .find((chat) => isChatItemFollowable(chat) && chat.requestId);
    if (!latestRunningChat?.requestId) {
      return null;
    }
    return `${conversation.id}::${latestRunningChat.requestId}`;
  }, [conversation.chatList, conversation.id, readOnly]);

  useEffect(() => {
    if (!conversation.chatList.length || loading) {
      return;
    }

    const latestChatSnapshot = [...conversation.chatList]
      .reverse()
      .find(
        (chat) =>
          (chat.multiAgent?.tasks?.length || 0) > 0 ||
          !!chat.multiAgent?.plan ||
          !!chat.timeline?.length
      );

    if (!latestChatSnapshot) {
      return;
    }

    const conversationTaskData = buildConversationTaskData(
      latestChatSnapshot,
      conversation.collaborationMode === "cluster"
    );
    const latestTask = getLatestRenderableTask(conversationTaskData.currentChat);

    setTaskList(conversationTaskData.taskList);
    setPlan(conversationTaskData.plan);
    setWorkspaceStreamTask(latestTask ? cloneWorkspaceTask(latestTask) : undefined);
    setActiveRunState(resolveLatestRunState(latestChatSnapshot));
    setShowAction(resolveActionPanelVisibility({ taskList: conversationTaskData.taskList }));
  }, [conversation.chatList, conversation.collaborationMode, conversation.id, loading]);

  useEffect(() => {
    const referenceChat = conversation.chatList[conversation.chatList.length - 1];
    if (!referenceChat) {
      setActiveRunState(undefined);
      return;
    }

    setActiveRunState(resolveLatestRunState(referenceChat));
  }, [conversation.chatList]);

  useEffect(() => {
    return () => {
      clearFollowReconnectTimer();
      followReconnectContextsRef.current.clear();
      liveStreamsRef.current.forEach((entry) => {
        markObservationReleased(entry.controller);
        entry.controller.abort();
      });
      liveStreamsRef.current.clear();
      backgroundControlStreamsRef.current.forEach((controller) => controller.abort());
      backgroundControlStreamsRef.current.clear();
      backgroundControlReconnectTimersRef.current.forEach((timer) => window.clearTimeout(timer));
      backgroundControlReconnectTimersRef.current.clear();
      streamAbortControllerRef.current = null;
      activeRequestIdRef.current = null;
      cancelWorkspaceTaskThrottle();
      cancelThoughtThrottle();
    };
  }, [
    cancelThoughtThrottle,
    cancelWorkspaceTaskThrottle,
    clearFollowReconnectTimer,
    markObservationReleased,
  ]);

  /**
   * 历史 hydrate 出 RUNNING 后，续绑服务端仍在执行的 run（不重发 query）。
   * 与 sendMessage 共用同一套 combineData / handleTaskData 语义。
   * reconnectContext 用于后台会话断流后续绑（不依赖前台 conversationRef）。
   */
  const followActiveRun = useMemoizedFn((
    targetRequestId: string,
    reconnectContext?: FollowReconnectContext
  ) => {
    if (readOnly) {
      return;
    }
    const cached = reconnectContext || followReconnectContextsRef.current.get(targetRequestId);
    const baseConversation = conversationRef.current;
    const conversationId = cached?.conversationId || baseConversation.id;
    // seed 优先取本地最新快照：重连时 cached.seedChat 是首轮 follow 时的旧壳，
    // 用它会把已累积的正文整体替换回空壳（配合游标续流 = 丢前半段正文）。
    const snapshotBase =
      conversationSnapshotsRef.current.get(conversationId) ||
      (conversationRef.current.id === conversationId ? conversationRef.current : undefined);
    const seedChat =
      [...(snapshotBase?.chatList || [])]
        .reverse()
        .find((chat) => chat.requestId === targetRequestId) ||
      cached?.seedChat ||
      [...baseConversation.chatList]
        .reverse()
        .find((chat) => chat.requestId === targetRequestId && isChatItemRunning(chat)) ||
      [...baseConversation.chatList]
        .reverse()
        .find((chat) => chat.requestId === targetRequestId);
    if (!seedChat?.requestId) {
      return;
    }
    if (hasConversationLiveStream(conversationId)) {
      return;
    }
    clearFollowReconnectTimer(targetRequestId);

    const requestId = seedChat.requestId;
    const sessionId = cached?.sessionId || baseConversation.sessionId;
    const productType = cached?.productType ?? baseConversation.productType;
    const isClusterMode =
      cached?.isClusterMode ?? baseConversation.collaborationMode === "cluster";

    const observedSeed = withoutStaleDisconnectTip({
      ...seedChat,
      metrics: {
        ...(seedChat.metrics || {}),
        status: seedChat.metrics?.status || "RUNNING",
      },
    });
    followReconnectContextsRef.current.set(requestId, {
      conversationId,
      sessionId,
      requestId,
      productType,
      isClusterMode,
      seedChat: observedSeed,
    });
    const previous = liveStreamsRef.current.get(conversationId);
    if (previous) {
      markObservationReleased(previous.controller);
      previous.controller.abort();
    }
    const abortController = new AbortController();
    bindForegroundStream(conversationId, requestId, abortController);
    const storedCheckpoint = readActiveRun();
    const storedCursor = Math.max(
      storedCheckpoint?.sessionId === sessionId ? storedCheckpoint.lastEventSeq : 0,
      readSessionCursor(sessionId),
      lastEventSeqRef.current.get(requestId) || 0
    );
    // 本地壳没有任何已重建内容，或壳里的内容来自账本快照时，都必须从 0 全量重放：
    // 带游标续绑会跳过服务端内存投影里已缓冲的历史帧 → 正文只剩游标之后的增量。
    // 账本快照提供已落库的过去，实时帧继续叠加；同 itemId 由 combineData 幂等去重。
    const acceptReplayedHistory =
      isContentlessRunChat(seedChat)
      || (seedChat.replayLoaded === true && isChatItemRunning(seedChat));
    // 全量重放中途断线时，旧水位可能高于真正补到的位置；续接应以本次实际应用到的帧为准。
    const initialEventSeq = resolveFollowInitialEventSeq({
      acceptReplayedHistory,
      appliedCursor: lastEventSeqRef.current.get(requestId),
      storedCursor,
    });
    lastEventSeqRef.current.set(requestId, initialEventSeq);
    if (!storedCheckpoint || storedCheckpoint.requestId !== requestId) {
      saveActiveRun(sessionId, requestId);
    }
    if (conversationRef.current.id === conversationId) {
      if (seedChat.loading) {
        setLoading(true);
      }
      onPrepareStreamingWorkspace?.();
    }

    // 前台才刷本组件 UI；后台会话只通过 commitConversation 写回历史状态。
    const isActiveStream = () =>
      conversationRef.current.id === conversationId &&
      activeRequestIdRef.current === requestId;

    let currentChat: CHAT.ChatItem = observedSeed;
    let sawFollowIdle = false;
    /**
     * 本条观察流是否真正收到过帧。
     *
     * 一条帧都没收到的「空流」在 EOF/error 时不能盲目续绑：后端已无投影时
     * 前端会按 300ms 空转重挂，UI 永远停在「工作中」且永不回查账本。
     * 这类断流必须走账本回放收口（applyFollowIdleReplay），由账本终态决定去留。
     */
    let sawAnyFrame = false;
    /** 上一条事件是否为 llm_retry；心跳据此保留重试提示，避免依赖文案匹配。 */
    let llmRetryTipActive = false;

    const draftBase: CHAT.ConversationHistory =
      conversationSnapshotsRef.current.get(conversationId) ||
      (conversationRef.current.id === conversationId
        ? conversationRef.current
        : {
          ...conversationRef.current,
          id: conversationId,
          sessionId,
          productType: productType || conversationRef.current.productType,
          collaborationMode: isClusterMode ? "cluster" : "normal",
          chatList: [currentChat],
        });

    const draftController = createConversationDraftController<CHAT.ChatItem>(
      conversationId,
      draftBase,
      "chatList",
      commitConversation,
      () => conversationSnapshotsRef.current.get(conversationId)
    );

    const syncRunningConversation = () => {
      draftController.commit(draftController.replaceLastItem({ ...currentChat }));
    };

    const syncDerivedConversationSnapshot = (nextChat: CHAT.ChatItem) => {
      pendingConversation = draftController.replaceLastItem({ ...nextChat });
    };

    let pendingConversation: CHAT.ConversationHistory | null = null;
    let pendingTaskData: ReturnType<typeof handleTaskData> | null = null;
    let taskDataDirty = false;
    let pendingFlushFrame: number | null = null;
    let lastConversationFlushAt = 0;
    let lastTaskFlushAt = 0;
    /** 上次派生重建所依据的输入：用于跳过纯正文增量触发的空重建。 */
    let lastDerivedFacts: string | undefined;
    const CONVERSATION_FLUSH_INTERVAL = 16;
    const TASK_FLUSH_INTERVAL = 96;

    const flushNonChatUpdates = (force = false) => {
      if (!pendingConversation && !pendingTaskData && !taskDataDirty) {
        return;
      }
      const now = performance.now();
      if (taskDataDirty) {
        // 跳过无意义的重复重建：`handleTaskData` 只消费 `multiAgent` 与 `conclusion`。
        //
        // ⚠️ 判据**不能**用 `multiAgent` 的引用比较：`combineData` → `handleTaskMessage`
        // 是 `tasks.push(...)` 原地改写，引用永远不变。用引用比对会把同一轮里第二个
        // 及以后的工具卡全部跳过，时间线永久停在第 1 张卡（实测 facts 1→2 而 view 1→1）。
        // `taskFactsSignature` 由 `combineData` 每次合并后按任务内容重算，
        // 能反映原地修改；正文增量不改任务事实，签名不变即跳过。
        const facts = currentChat.taskFactsSignature;
        if (facts === lastDerivedFacts) {
          taskDataDirty = false;
        } else {
          lastDerivedFacts = facts;
          const derived = handleTaskData(
            currentChat,
            isClusterMode,
            currentChat.multiAgent
          );
          syncDerivedConversationSnapshot(derived.currentChat);
          taskDataDirty = false;
          if (force || now - lastTaskFlushAt >= TASK_FLUSH_INTERVAL) {
            pendingTaskData = derived;
          }
        }
      }
      const shouldFlushConversation =
        !!pendingConversation &&
        (force || now - lastConversationFlushAt >= CONVERSATION_FLUSH_INTERVAL);
      const shouldFlushTask =
        !!pendingTaskData && (force || now - lastTaskFlushAt >= TASK_FLUSH_INTERVAL);
      const streamStillActive = isActiveStream();
      if (shouldFlushTask && pendingTaskData) {
        if (streamStillActive) {
          setTaskList(pendingTaskData.taskList);
          setPlan(pendingTaskData.plan);
          setShowAction(
            resolveActionPanelVisibility({ taskList: pendingTaskData.taskList })
          );
        }
        pendingTaskData = null;
        lastTaskFlushAt = now;
      }
      if (shouldFlushConversation && pendingConversation) {
        commitConversation(conversationId, pendingConversation);
        pendingConversation = null;
        lastConversationFlushAt = now;
      }
    };

    const scheduleNonChatFlush = (force = false) => {
      if (force) {
        if (pendingFlushFrame) {
          cancelAnimationFrame(pendingFlushFrame);
          pendingFlushFrame = null;
        }
        flushNonChatUpdates(true);
        return;
      }
      if (pendingFlushFrame) {
        return;
      }
      pendingFlushFrame = requestAnimationFrame(() => {
        pendingFlushFrame = null;
        flushNonChatUpdates(false);
        if (pendingConversation || pendingTaskData || taskDataDirty) {
          scheduleNonChatFlush(false);
        }
      });
    };

    /**
     * 收口当前 follow 流。
     *
     * <p>本函数是 follow 流结束的唯一出口，因此必须自己保证终态落库：
     * `applyFollowIdleReplay` 会先把「正在同步任务结果…」写进 `pendingConversation`，
     * 失败路径若不清掉它，下一次 rAF flush 会把这份陈旧快照覆盖回来，把已经收口
     * 的 run 重新钉回 RUNNING + loading（实测断线后 UI 永久停在「正在推进任务…」）。
     * 清 pending 之后再提交，保证最终落库的一定是本函数的终态。</p>
     */
    const markFollowEnded = (nextStatus?: CHAT.RunStatus) => {
      clearFollowReconnectTimer(requestId);
      followReconnectAttemptsRef.current.delete(requestId);
      followReconnectContextsRef.current.delete(requestId);
      followReconnectSettleRef.current.delete(requestId);
      clearActiveRun(requestId);
      unbindLiveStream(conversationId, abortController);
      // 丢弃重同步过程留下的中间态，避免它在后续 flush 中覆盖下面的终态。
      pendingConversation = null;
      currentChat = {
        ...currentChat,
        loading: false,
        tip: "",
        metrics: {
          ...(currentChat.metrics || {}),
          status: resolveFollowEndedStatus(currentChat, nextStatus),
        },
      };
      // 收口必须停掉转圈，但不能误停别的会话或更新 run 的 loading：
      // 调用方在 await 之前已 unbind，ref 为空是正常终态（判定见 shouldStopForegroundLoading）。
      if (
        shouldStopForegroundLoading({
          foregroundConversationId: conversationRef.current.id,
          conversationId,
          activeRequestId: activeRequestIdRef.current,
          requestId,
        })
      ) {
        setLoading(false);
      }
      syncRunningConversation();
    };

    /**
     * 流式序号断档：中间帧丢了，增量正文无法自愈。
     *
     * 对齐 ZCode 的「断档不猜、不缓存补偿」——它靠 `frame.fromSeq === snapshot.seq`
     * 判定，断档时携当前水位重订阅，由服务端裁决 resume/snapshot。
     * 这里复用既有账本重同步：重放会把该 run 的完整过程与正文补齐。
     *
     * 每个 run 只触发一次：重同步本身可能再次断流，反复触发会打转。
     */
    const gapResyncRequestIdsRef = new Set<string>();
    const markStreamGap = () => {
      if (gapResyncRequestIdsRef.has(requestId)) {
        return;
      }
      gapResyncRequestIdsRef.add(requestId);
      void applyFollowIdleReplay({ allowReconnect: false });
    };

    /**
     * follow_idle 表示进程内已无该 requestId。
     * 只补拉当前 run 的 rich replay，不能用整个 session detail 覆盖其它 run 的最新状态。
     *
     * `allowReconnect=false` 用于重连次数用尽的兜底：账本说还在跑也不再续绑，
     * 直接按账本终态收口，否则空转重挂会把 UI 永久钉在「工作中」。
     */
    const applyFollowIdleReplay = async (options?: {
      allowReconnect?: boolean;
    }) => {
      const allowReconnect = options?.allowReconnect !== false;
      sawFollowIdle = true;
      idleResyncRequestIdsRef.current.add(requestId);
      const streamStillActive = isActiveStream();
      clearFollowReconnectTimer(requestId);
      unbindLiveStream(conversationId, abortController);
      currentChat = {
        ...currentChat,
        tip: "正在同步任务结果…",
      };
      pendingConversation = draftController.replaceLastItem({ ...currentChat });
      scheduleNonChatFlush(true);

      try {
        const { history, chat: hydrated } = await resyncAfterFollowIdle(
          conversationId,
          requestId,
          draftController.getSnapshot
        );
        if (!hydrated) {
          markFollowEnded(
            hasConclusionContent(currentChat.conclusion)
              || currentChat.multiAgent?.tasks?.length
              ? "SUCCESS"
              : "FAILED"
          );
          return;
        }

        if (
          String(hydrated.metrics?.status || "").toUpperCase() === "WAITING_INPUT" ||
          hasPendingAskUserQuestion(hydrated)
        ) {
          currentChat = applyWaitingUserInputState(hydrated);
          clearFollowReconnectTimer(requestId);
          followReconnectAttemptsRef.current.delete(requestId);
          followReconnectContextsRef.current.delete(requestId);
          followReconnectSettleRef.current.delete(requestId);
          clearActiveRun(requestId);
          if (streamStillActive) {
            setLoading(false);
          }
          commitConversation(conversationId, {
            ...history,
            chatList: (history.chatList || []).map((item) =>
              item.requestId === requestId ? { ...currentChat } : item
            ),
          });
          if (streamStillActive) {
            const taskData = handleTaskData(
              currentChat,
              isClusterMode,
              currentChat.multiAgent
            );
            setTaskList(taskData.taskList);
            setPlan(taskData.plan);
            setShowAction(
              resolveActionPanelVisibility({ taskList: taskData.taskList })
            );
            const latestTask = getLatestRenderableTask(taskData.currentChat);
            setWorkspaceStreamTask(latestTask ? cloneWorkspaceTask(latestTask) : undefined);
          }
          return;
        }

        const hydratedStatus = String(hydrated.metrics?.status || "").toUpperCase();
        if (allowReconnect && planFollowIdleReplay(hydratedStatus) === "reconnect") {
          const reconnectContext = followReconnectContextsRef.current.get(requestId);
          currentChat = {
            ...hydrated,
            loading: true,
            tip: CONNECTION_LOST_HINT,
            metrics: {
              ...(hydrated.metrics || {}),
              status: "RUNNING",
            },
          };
          followReconnectContextsRef.current.set(requestId, {
            conversationId,
            sessionId,
            requestId,
            productType: reconnectContext?.productType ?? productType,
            isClusterMode: reconnectContext?.isClusterMode ?? isClusterMode,
            seedChat: { ...currentChat },
          });
          commitConversation(conversationId, {
            ...history,
            id: conversationId,
            chatList: (history.chatList || []).map((item) =>
              item.requestId === requestId ? { ...currentChat } : item
            ),
          });
          if (streamStillActive) {
            setLoading(true);
          }
          scheduleFollowReconnect(conversationId, requestId, 300);
          return;
        }

        clearFollowReconnectTimer(requestId);
        followReconnectAttemptsRef.current.delete(requestId);
        followReconnectContextsRef.current.delete(requestId);
        clearActiveRun(requestId);
        // 终态照抄账本。RUNNING/未知只有「重连次数用尽」这条兜底路径才会走到：
        // 有结论说明活干完了，收口成 SUCCESS；仍无结论时保留 RUNNING（没有证据表明失败，
        // 不能误标 FAILED），但必须停掉转圈并给出断连提示。
        const settledStatus: CHAT.RunStatus =
          hydratedStatus === "SUCCESS" ||
          hydratedStatus === "FAILED" ||
          hydratedStatus === "STOPPED" ||
          hydratedStatus === "TIMEOUT"
            ? hydratedStatus
            : hasConclusionContent(hydrated.conclusion)
              || hasConclusionContent(currentChat.conclusion)
              ? "SUCCESS"
              : "RUNNING";
        currentChat = {
          ...hydrated,
          loading: false,
          tip: settledStatus === "RUNNING" ? CONNECTION_LOST_HINT : "",
          metrics: {
            ...(hydrated.metrics || {}),
            status: settledStatus,
          },
        };
        const nextList = (history.chatList || []).map((item) =>
          item.requestId === requestId ? { ...currentChat } : item
        );
        commitConversation(conversationId, {
          ...history,
          id: conversationId,
          chatList: nextList,
        });
        if (streamStillActive) {
          setLoading(false);
          const taskData = handleTaskData(
            currentChat,
            isClusterMode,
            currentChat.multiAgent
          );
          setTaskList(taskData.taskList);
          setPlan(taskData.plan);
          setShowAction(
            resolveActionPanelVisibility({ taskList: taskData.taskList })
          );
          const latestTask = getLatestRenderableTask(taskData.currentChat);
          setWorkspaceStreamTask(latestTask ? cloneWorkspaceTask(latestTask) : undefined);
        }
      } catch (error) {
        console.warn("resync after follow_idle failed", error);
        markFollowEnded(
          hasConclusionContent(currentChat.conclusion)
            || currentChat.multiAgent?.tasks?.length
            ? "SUCCESS"
            : undefined
        );
      } finally {
        idleResyncRequestIdsRef.current.delete(requestId);
      }
    };

    // 重连次数用尽时的兜底：按账本终态收口，不再续绑。
    followReconnectSettleRef.current.set(requestId, () =>
      applyFollowIdleReplay({ allowReconnect: false })
    );

    const handleMessage = (data: AgentAnswerEnvelope) => {
      const live = liveStreamsRef.current.get(conversationId);
      if (!live || live.controller !== abortController) {
        return;
      }
      const eventSeq = Number(data.eventSeq || 0);
      const lastEventSeq = lastEventSeqRef.current.get(requestId) || 0;
      const frameRequestId = String(data.reqId || "");
      const isTargetFrame = !frameRequestId || frameRequestId === requestId;
      // 全量重放窗口（acceptReplayedHistory）：低于存储游标的历史帧只对本 run 放行；
      // 其它 run 的帧仍按游标丢弃，避免把已完成 run 的卡片/正文重复叠加。
      if (
        eventSeq > 0 &&
        eventSeq <= storedCursor &&
        !(acceptReplayedHistory && isTargetFrame)
      ) {
        return;
      }
      if (eventSeq > 0 && eventSeq > lastEventSeq) {
        /**
         * 断档检测（对齐 ZCode：delta 只在序号连续时 apply，断档不猜）。
         * 丢了帧的正文无法从后续增量里补齐，必须走一次账本重同步收口 ——
         * 否则 UI 会永久停在一段截断的正文上，直到用户手动刷新。
         *
         * ⚠️ 只看**本 run** 的帧。后端 `eventSeq` 是会话级严格自增，且对每一个
         * 出帧都编号、只对 durable 帧回写水位 —— 同一会话的另一个 run、
         * 以及被 SSE 队列丢掉的非 durable 帧，都会让序号跳号。那不是本 run
         * 丢帧，据此触发重放会让用户看到「正在同步任务结果…」闪一下并中途重放。
         * 首帧（`lastEventSeq === 0`）不判定：起始水位来自续接游标，天然可能跳跃。
         */
        if (shouldMarkStreamGap({
          acceptReplayedHistory,
          isTargetFrame,
          lastEventSeq,
          eventSeq,
        })) {
          markStreamGap();
        }
        lastEventSeqRef.current.set(requestId, eventSeq);
        updateActiveRunSeq(sessionId, eventSeq);
      }
      const { finished, resultMap, packageType } = data;
      // 到达这里的都是本条流真正投递出来的帧（含控制帧），据此判断「空流」。
      sawAnyFrame = true;
      if (applyWorkspaceFileControlFrame(data, sessionId)) {
        return;
      }
      if (packageType === "background_task_settled") {
        patchBackgroundTaskSettlement(conversationId, data);
        return;
      }
      if (packageType === "run_wake") {
        handleBackgroundRunWake(conversationId, data);
        return;
      }
      if (packageType === "run_wake_failed") {
        handleBackgroundRunWakeFailed(conversationId, data);
        return;
      }
      // 会话控制帧的 reqId 由后端会话级 Hub 填充，可能是 sessionId；
      // 先处理控制语义，不能按普通业务帧的 requestId 规则丢弃。
      if (
        !isSessionControlPackage(packageType) &&
        frameRequestId &&
        frameRequestId !== requestId
      ) {
        patchChatByRequestId(conversationId, frameRequestId, data);
        return;
      }
      // 收到任意有效帧说明观察流已经恢复，下一次断开从最短退避重新开始。
      followReconnectAttemptsRef.current.set(requestId, 0);
      const streamStillActive = isActiveStream();

      if (packageType === "follow_idle") {
        void applyFollowIdleReplay();
        return;
      }

      if (packageType === "follow_pending") {
        // registry 暂无但 ledger 仍 RUNNING：保持 loading，退避后续绑
        const live = liveStreamsRef.current.get(conversationId);
        if (live && live.controller !== abortController) {
          return;
        }
        unbindLiveStream(conversationId, abortController);
        currentChat = {
          ...currentChat,
          tip: CONNECTION_LOST_HINT,
        };
        pendingConversation = draftController.replaceLastItem({ ...currentChat });
        scheduleNonChatFlush(false);
        const retryMs = Number(data.retryMs);
        scheduleFollowReconnect(
          conversationId,
          requestId,
          Number.isFinite(retryMs) && retryMs > 0 ? retryMs : undefined
        );
        return;
      }

      if (packageType === "heartbeat") {
        if (streamStillActive && currentChat.loading) {
          const presence = resolveRunPresence({
            loading: true,
            chat: currentChat,
            isClusterMode: isClusterMode,
            plan: currentChat.plan || currentChat.multiAgent?.plan,
          });
          // 重试等待期间心跳不要冲掉「正在重试」提示
          if (presence.hint && !llmRetryTipActive && currentChat.tip !== presence.hint) {
            currentChat = {
              ...currentChat,
              tip: presence.hint,
            };
            pendingConversation = draftController.replaceLastItem({ ...currentChat });
            scheduleNonChatFlush(false);
          }
        }
        return;
      }

      const isTerminalGuardError =
        Boolean(finished) &&
        packageType === "result" &&
        Boolean(data.errorMsg) &&
        !resultMap?.eventData;
      if (isTerminalGuardError) {
        const errorText = data.errorMsg || "当前请求处理失败，请稍后重试";
        currentChat = applyGuardError(currentChat, errorText);
        clearActiveRun(requestId);
        followReconnectContextsRef.current.delete(requestId);
        unbindLiveStream(conversationId, abortController);
        if (streamStillActive) {
          setLoading(false);
        }
        draftController.commit(draftController.replaceLastItem({ ...currentChat }));
        return;
      }

      const eventData = normalizeEventData(resultMap?.eventData);
      if (!eventData) {
        if (finished) {
          clearActiveRun(requestId);
          followReconnectContextsRef.current.delete(requestId);
          followReconnectAttemptsRef.current.delete(requestId);
          clearFollowReconnectTimer(requestId);
          unbindLiveStream(conversationId, abortController);
          notifyTurnSettled(requestId);
          if (hasPendingAskUserQuestion(currentChat)) {
            currentChat = applyWaitingUserInputState(currentChat);
          } else {
            currentChat.loading = false;
            currentChat.tip = "";
            currentChat.metrics = {
              ...(currentChat.metrics || {}),
              status: "SUCCESS",
            };
          }
          if (streamStillActive) {
            setLoading(false);
          }
          draftController.replaceLastItem({ ...currentChat });
          pendingConversation = draftController.getSnapshot();
          scheduleNonChatFlush(true);
        }
        return;
      }
      const isPlanThoughtEvent = eventData.messageType === "plan_thought";
      const isPlanThoughtFinal = Boolean(eventData.resultMap?.isFinal || finished);
      currentChat = applyStreamEventData(eventData, currentChat);
      llmRetryTipActive = isLlmRetryEvent(eventData);
      // 子 Agent result 带 parentToolUseId，只挂工作区，不能覆盖主对话终答。
      // 根 result 收口：有流式段只并元数据不覆盖正文（ZCode 行模型），无流式段才建结论。
      // 有后台任务时后端会推迟 finished；这里仍收口主对话 loading，SSE 继续接收结算事件。
      const isRootResult =
        eventData.resultMap?.messageType === "result" &&
        canBecomeConclusion(
          normalizeAgentUiEvent({ eventData }),
          { frame: { ...data, reqId: eventData.resultMap?.requestId || "" } as unknown as ConversationReplayFrame }
        );
      if (isRootResult) {
        if (!settleRootResultConclusion(currentChat, eventData)) {
          const conclusion = buildContentConclusion(eventData);
          if (conclusion) {
            currentChat.conclusion = conclusion;
          }
        }
      }
      if (
        planRootResultLoading({
          isRootResult,
          finished: Boolean(finished),
        }) === "settle"
      ) {
        ensureBackgroundControlStream(conversationId, conversation.sessionId);
        currentChat.loading = false;
        currentChat.tip = "";
        if (streamStillActive) {
          setLoading(false);
        }
      }
      if (streamStillActive && shouldRefreshWorkspaceTask(eventData)) {
        scheduleWorkspaceStreamTask(currentChat, finished);
      }
      if (streamStillActive && isClusterMode && isPlanThoughtEvent) {
        const latestThought = currentChat.thought || currentChat.multiAgent.plan_thought || "";
        scheduleStreamingThought(currentChat.requestId, latestThought, isPlanThoughtFinal);
      }
      if (!isPlanThoughtEvent) {
        taskDataDirty = true;
      }
      if (finished) {
        clearActiveRun(requestId);
        followReconnectContextsRef.current.delete(requestId);
        followReconnectAttemptsRef.current.delete(requestId);
        clearFollowReconnectTimer(requestId);
        unbindLiveStream(conversationId, abortController);
        notifyTurnSettled(requestId);
        if (isHitlYieldEvent(eventData) || hasPendingAskUserQuestion(currentChat)) {
          currentChat = applyWaitingUserInputState(currentChat);
        } else {
          currentChat.loading = false;
          currentChat.tip = "";
          currentChat.metrics = {
            ...(currentChat.metrics || {}),
            status: "SUCCESS",
          };
        }
        if (streamStillActive) {
          setLoading(false);
        }
        if (streamStillActive && isClusterMode) {
          const finalThought = currentChat.thought || currentChat.multiAgent.plan_thought || "";
          scheduleStreamingThought(currentChat.requestId, finalThought, true);
        }
      } else if (isLlmRetryEvent(eventData)) {
        // combineData 已写入重试 tip，此处保持原样，勿被 presence 覆盖
      } else if (isHitlYieldEvent(eventData) || hasPendingAskUserQuestion(currentChat)) {
        currentChat = {
          ...currentChat,
          tip: WAITING_USER_HELP_HINT,
        };
      } else {
        const presence = resolveRunPresence({
          loading: true,
          chat: currentChat,
          isClusterMode: isClusterMode,
          plan: currentChat.plan || currentChat.multiAgent?.plan,
        });
        currentChat = {
          ...currentChat,
          tip: presence.hint,
        };
      }
      draftController.replaceLastItem({ ...currentChat });
      if (!isPlanThoughtEvent || isPlanThoughtFinal) {
        pendingConversation = draftController.getSnapshot();
        scheduleNonChatFlush(shouldForceTimelineFlush(eventData, finished));
      }
    };

    querySSE(
      {
        method: "GET",
        body: null,
        lastEventId: initialEventSeq > 0 ? String(initialEventSeq) : undefined,
        signal: abortController.signal,
        retryOnError: false,
        handleEventId: (eventId) => updateActiveRunEvent(sessionId, eventId),
        parser: parseAgentAnswer,
        handleMessage,
        handleError: (error) => {
          if (
            releasedObservationsRef.current.has(abortController) ||
            sawFollowIdle
          ) {
            return;
          }
          console.error("follow SSE error", error);
          const closePlan = planObservationClose({
            released: false,
            sawFollowIdle: false,
            chatRunning: isChatItemRunning(currentChat),
          });
          if (!closePlan.reconnect) {
            return;
          }
          const live = liveStreamsRef.current.get(conversationId);
          if (live && live.controller !== abortController) {
            return;
          }
          unbindLiveStream(conversationId, abortController);
          if (hasPendingAskUserQuestion(currentChat)) {
            currentChat = applyWaitingUserInputState(currentChat);
            clearActiveRun(requestId);
            followReconnectContextsRef.current.delete(requestId);
            clearFollowReconnectTimer(requestId);
            if (isActiveStream()) {
              setLoading(false);
            }
            pendingConversation = draftController.replaceLastItem({ ...currentChat });
            scheduleNonChatFlush(true);
            return;
          }
          // 一条帧都没收到过就拿不到任何 run 状态：先按账本回放收口，
          // 否则后端已无投影时前端会无限重挂，UI 永远停在「工作中」。
          if (planEmptyStreamClose({ sawAnyFrame }) === "replay") {
            void applyFollowIdleReplay();
            return;
          }
          if (closePlan.writeDisconnectHint) {
            currentChat = {
              ...currentChat,
              tip: CONNECTION_LOST_HINT,
            };
          }
          pendingConversation = draftController.replaceLastItem({ ...currentChat });
          scheduleNonChatFlush(false);
          scheduleFollowReconnect(conversationId, requestId);
        },
        handleClose: () => {
          if (
            releasedObservationsRef.current.has(abortController) ||
            sawFollowIdle
          ) {
            return;
          }
          scheduleNonChatFlush(true);
          queueMicrotask(() => {
            const closePlan = planObservationClose({
              released: releasedObservationsRef.current.has(abortController),
              sawFollowIdle,
              chatRunning: isChatItemRunning(currentChat),
            });
            if (!closePlan.reconnect) {
              return;
            }
            const live = liveStreamsRef.current.get(conversationId);
            if (live && live.controller !== abortController) {
              return;
            }
            unbindLiveStream(conversationId, abortController);
            if (hasPendingAskUserQuestion(currentChat)) {
              currentChat = applyWaitingUserInputState(currentChat);
              clearActiveRun(requestId);
              followReconnectContextsRef.current.delete(requestId);
              clearFollowReconnectTimer(requestId);
              if (isActiveStream()) {
                setLoading(false);
              }
              pendingConversation = draftController.replaceLastItem({ ...currentChat });
              scheduleNonChatFlush(true);
              return;
            }
            // 空流 EOF：没有收到任何帧（follow_idle 也没收到）就无法判断 run 是否还在跑。
            // 走账本回放收口，账本说还在跑再退避续绑，避免空转重挂把 UI 永久钉在「工作中」。
            if (planEmptyStreamClose({ sawAnyFrame }) === "replay") {
              void applyFollowIdleReplay();
              return;
            }
            // EOF 也可能来自代理/浏览器提前收流；只要没有收到 follow_idle，
            // 就继续续绑，避免把仍在后台执行的 run 错误收口为失败。
            if (closePlan.writeDisconnectHint) {
              currentChat = {
                ...currentChat,
                tip: CONNECTION_LOST_HINT,
              };
            }
            pendingConversation = draftController.replaceLastItem({ ...currentChat });
            scheduleNonChatFlush(false);
            scheduleFollowReconnect(conversationId, requestId, 300);
          });
        },
      },
      buildAgentSessionStreamUrl({
        sessionId,
        lastEventSeq: initialEventSeq,
      })
    );
  });

  /** 后台任务唤醒：后端已派发新 run，前端建占位 chat 并续订新 requestId。 */
  const handleBackgroundRunWake = useMemoizedFn(
    (conversationId: string, data: AgentAnswerEnvelope) => {
      const resultMap = data.resultMap || {};
      const requestId = String(resultMap.requestId || data.reqId || "");
      if (!requestId) {
        return true;
      }
      const snapshot =
        conversationSnapshotsRef.current.get(conversationId) ||
        (conversationRef.current.id === conversationId
          ? conversationRef.current
          : undefined);
      if (!snapshot) {
        // 会话快照还没就绪；返回 false 让 SSE 游标保留，重连后可重放这条唤醒帧。
        return false;
      }
      // 幂等：同 requestId 的重复 run_wake 不重复建 chat。
      if ((snapshot.chatList || []).some((item) => item.requestId === requestId)) {
        return true;
      }
      const sourceRunId = String(
        resultMap.sourceRunId
        || resultMap.parentRequestId
        || resultMap.previousRequestId
        || ""
      );
      const triggerSource = String(resultMap.triggerSource || "background_task");
      const wakeQuery = String(resultMap.query || "");
      const sessionId = String(resultMap.sessionId || snapshot.sessionId || "");
      const isClusterMode = snapshot.collaborationMode === "cluster";
      const wakeChat: CHAT.ChatItem = {
        ...createRunningChat(
          {
            message: wakeQuery,
            files: [],
            collaborationMode: isClusterMode ? "cluster" : "normal",
            agentKey: snapshot.mainAgentKey,
          },
          sessionId,
          requestId,
          isClusterMode
        ),
        backgroundWake: true,
      };
      commitConversation(conversationId, {
        ...snapshot,
        id: conversationId,
        chatList: [...(snapshot.chatList || []), wakeChat],
      });
      if (conversationRef.current.id === conversationId) {
        onPrepareStreamingWorkspace?.();
      }
      if (sessionId) {
        dispatchSessionRunWake({
          sessionId,
          requestId,
          sourceRunId,
          triggerSource,
          query: wakeQuery,
        });
      }
      // 旧 run 的观察流已经完成使命；释放后按新 requestId 重新订阅。
      releaseLiveObservation(conversationId);
      followActiveRun(requestId, {
        conversationId,
        sessionId,
        requestId,
        productType: snapshot.productType,
        isClusterMode,
        seedChat: wakeChat,
      });
      return true;
    }
  );

  const handleBackgroundRunWakeFailed = useMemoizedFn(
    (conversationId: string, data: AgentAnswerEnvelope) => {
      const resultMap = data.resultMap || {};
      const requestId = String(resultMap.requestId || data.reqId || "");
      if (!requestId) {
        return true;
      }
      const snapshot = planWakeFailedSnapshot({
        conversationId,
        requestId,
        snapshots: conversationSnapshotsRef.current,
        currentConversation: conversationRef.current,
      });
      if (!snapshot) {
        return false;
      }
      if (!(snapshot.chatList || []).some((item) => item.requestId === requestId)) {
        return true;
      }
      commitConversation(conversationId, {
        ...snapshot,
        id: conversationId,
        chatList: (snapshot.chatList || []).filter((item) => item.requestId !== requestId),
      });
      if (conversationRef.current.id === conversationId) {
        setLoading(false);
      }
      return true;
    }
  );

  applySessionObservationRef.current = (conversationId, chats) => {
    const plan = planSessionObservation({
      conversationId,
      chats,
      live: [...liveStreamsRef.current.values()].map((entry) => ({
        conversationId: entry.conversationId,
        aborted: entry.controller.signal.aborted,
      })),
      disconnectTip: CONNECTION_LOST_HINT,
    });
    plan.abortConversationIds.forEach((id) => {
      releaseLiveObservation(id);
    });
    if (plan.clearDisconnectTip) {
      const base =
        conversationRef.current.id === conversationId
          ? conversationRef.current
          : conversationSnapshotsRef.current.get(conversationId) ||
            conversationRef.current;
      const chatList = (base.chatList || []).map((chat) =>
        chat.tip === CONNECTION_LOST_HINT ? {
          ...chat,
          tip: ""
        } : chat
      );
      const next = {
        ...base,
        id: conversationId,
        chatList,
      };
      if (conversationRef.current.id === conversationId) {
        conversationRef.current = next;
      }
      commitConversation(conversationId, next);
    }
    if (plan.followRequestId) {
      followActiveRun(plan.followRequestId);
    }
  };

  const scheduleFollowReconnect = useMemoizedFn((
    conversationId: string,
    requestId: string,
    delay?: number
  ) => {
    if (followReconnectTimersRef.current.has(requestId)) {
      return;
    }
    if (hasConversationLiveStream(conversationId)) {
      return;
    }

    const attempt = followReconnectAttemptsRef.current.get(requestId) ?? 0;
    /**
     * 次数用尽：不再续绑，直接按账本终态收口。
     *
     * 后端已无投影时每次重挂都会立刻 EOF，若无限重试就会把会话钉在「工作中」
     * （`loading` 恒为 true），且永远不会再回查账本。这里用账本做最后一次裁决：
     * 终态就收口，仍在跑也停掉转圈——总比让用户看一个永远不停的球要好。
     */
    if (attempt >= FOLLOW_RECONNECT_ATTEMPT_CAP) {
      clearFollowReconnectTimer(requestId);
      followReconnectAttemptsRef.current.delete(requestId);
      followReconnectContextsRef.current.delete(requestId);
      const settle = followReconnectSettleRef.current.get(requestId);
      if (settle) {
        followReconnectSettleRef.current.delete(requestId);
        void settle();
        return;
      }
      clearActiveRun(requestId);
      return;
    }
    const retryDelay =
      delay ??
      Math.min(
        FOLLOW_RECONNECT_BASE_DELAY * 2 ** Math.min(attempt, 6),
        FOLLOW_RECONNECT_MAX_DELAY
      );
    followReconnectAttemptsRef.current.set(
      requestId,
      Math.min(attempt + 1, FOLLOW_RECONNECT_ATTEMPT_CAP)
    );
    const timer = window.setTimeout(() => {
      followReconnectTimersRef.current.delete(requestId);
      if (hasConversationLiveStream(conversationId)) {
        return;
      }
      // 前台/后台均可续绑：用 reconnect context，不依赖当前 conversationRef
      const reconnectCtx = followReconnectContextsRef.current.get(requestId);
      followActiveRun(requestId, reconnectCtx);
    }, retryDelay);
    followReconnectTimersRef.current.set(requestId, timer);
  });

  useEffect(() => {
    if (readOnly || !runningFollowKey) {
      return;
    }
    const [conversationId, requestId] = runningFollowKey.split("::");
    if (!requestId || !conversationId) {
      return;
    }
    // 同会话已有活流时不要再 follow。
    if (hasConversationLiveStream(conversationId)) {
      return;
    }
    followActiveRun(requestId);
  }, [followActiveRun, hasConversationLiveStream, readOnly, runningFollowKey]);

  const resumeHitlRun = useMemoizedFn((
    detail: AskUserResumeEventDetail | PlanApprovalResumeEventDetail | DesktopControlResumeEventDetail,
    options: {
      submit: (resumeRequestId: string) => Promise<unknown>;
      markDecided: (
        chat: CHAT.ChatItem,
        questionId?: string,
        answers?: Record<string, string>,
        approved?: boolean
      ) => CHAT.ChatItem;
      errorLabel: string;
    }
  ) => {
    const resumeRequestId = String(detail?.resumeRequestId || "").trim();
    if (!resumeRequestId) {
      return;
    }
    const baseConversation = conversationRef.current;
    const conversationId = baseConversation.id;
    const sessionId = detail.sessionId || baseConversation.sessionId;
    const seedChat =
      [...baseConversation.chatList].reverse().find(
        (chat) =>
          chat.loading ||
          String(chat.metrics?.status || "").toUpperCase() === "WAITING_INPUT"
      ) || baseConversation.chatList[baseConversation.chatList.length - 1];
    const seedRequestId = seedChat?.requestId;
    if (!seedChat || !seedRequestId) {
      console.warn(`${options.errorLabel} resume skipped: empty chatList`);
      return;
    }
    if (hasLiveStream(conversationId, resumeRequestId)) {
      return;
    }

    const previous = liveStreamsRef.current.get(conversationId);
    if (previous) {
      markObservationReleased(previous.controller);
      previous.controller.abort();
    }
    const abortController = new AbortController();
    bindForegroundStream(conversationId, resumeRequestId, abortController);
    saveActiveRun(sessionId, resumeRequestId);
    lastEventSeqRef.current.set(resumeRequestId, 0);
    setLoading(true);
    onPrepareStreamingWorkspace?.();

    // 续跑开始即把 HITL 卡片标为已决，避免仍被当成 WAITING_INPUT
    const questionId = "questionId" in detail ? detail.questionId : undefined;
    const approvalId = "approvalId" in detail ? detail.approvalId : undefined;
    const answers = "answers" in detail ? detail.answers : undefined;
    const approved = "approved" in detail ? detail.approved : undefined;
    let currentChat: CHAT.ChatItem = options.markDecided({
      ...seedChat,
      requestId: resumeRequestId,
      loading: true,
      tip: "正在推进任务…",
      metrics: {
        ...(seedChat.metrics || {}),
        status: "RUNNING",
      },
    }, questionId || approvalId, answers, approved);

    const draftController = createConversationDraftController<CHAT.ChatItem>(
      conversationId,
      {
        ...baseConversation,
        sessionId,
      },
      "chatList",
      commitConversation,
      () => conversationSnapshotsRef.current.get(conversationId)
    );
    draftController.commit(
      draftController.replaceItem({ ...currentChat }, seedRequestId)
    );

    const isActiveStream = () =>
      conversationRef.current.id === conversationId &&
      activeRequestIdRef.current === resumeRequestId;

    let resumeSettled = false;
    const settleResumeSuccess = () => {
      if (resumeSettled) {
        return;
      }
      resumeSettled = true;
      // 必须先读 isActiveStream，再 unbind（unbind 会清空 activeRequestIdRef）
      const streamStillActive = isActiveStream();
      clearActiveRun(resumeRequestId);
      followReconnectContextsRef.current.delete(resumeRequestId);
      clearFollowReconnectTimer(resumeRequestId);
      unbindLiveStream(conversationId, abortController);
      notifyTurnSettled(resumeRequestId);
      currentChat = {
        ...currentChat,
        loading: false,
        tip: "",
        metrics: {
          ...(currentChat.metrics || {}),
          status: "SUCCESS",
        },
      };
      if (streamStillActive) {
        setLoading(false);
      }
    };

    const parkResumeStream = (delay?: number) => {
      if (resumeSettled) {
        return;
      }
      const live = liveStreamsRef.current.get(conversationId);
      if (live && live.controller !== abortController) {
        return;
      }
      const streamStillActive = isActiveStream();
      unbindLiveStream(conversationId, abortController);
      currentChat = {
        ...currentChat,
        loading: true,
        tip: CONNECTION_LOST_HINT,
        metrics: {
          ...(currentChat.metrics || {}),
          status: "RUNNING",
        },
      };
      followReconnectContextsRef.current.set(resumeRequestId, {
        conversationId,
        sessionId,
        requestId: resumeRequestId,
        productType: baseConversation.productType,
        isClusterMode: baseConversation.collaborationMode === "cluster",
        seedChat: { ...currentChat },
      });
      if (streamStillActive) {
        setLoading(true);
      }
      draftController.commit(draftController.replaceLastItem({ ...currentChat }));
      scheduleFollowReconnect(conversationId, resumeRequestId, delay);
    };

    const commitResumeReplay = (
      history: CHAT.ConversationHistory,
      nextChat: CHAT.ChatItem
    ) => {
      draftController.commit({
        ...history,
        id: conversationId,
        sessionId,
        chatList: (history.chatList || []).map((item) =>
          item.requestId === resumeRequestId ? { ...nextChat } : item
        ),
      });
    };

    const settleResumeReplay = (
      history: CHAT.ConversationHistory,
      nextChat: CHAT.ChatItem,
      status: CHAT.RunStatus,
      tip = ""
    ) => {
      if (resumeSettled) {
        return;
      }
      const streamStillActive = isActiveStream();
      resumeSettled = true;
      clearActiveRun(resumeRequestId);
      followReconnectContextsRef.current.delete(resumeRequestId);
      clearFollowReconnectTimer(resumeRequestId);
      unbindLiveStream(conversationId, abortController);
      notifyTurnSettled(resumeRequestId);
      currentChat = {
        ...nextChat,
        loading: false,
        tip,
        metrics: {
          ...(nextChat.metrics || {}),
          status,
        },
      };
      if (streamStillActive) {
        setLoading(false);
      }
      commitResumeReplay(history, currentChat);
      if (streamStillActive) {
        const taskData = handleTaskData(
          currentChat,
          baseConversation.collaborationMode === "cluster",
          currentChat.multiAgent
        );
        setTaskList(taskData.taskList);
        setPlan(taskData.plan);
        setShowAction(
          resolveActionPanelVisibility({ taskList: taskData.taskList })
        );
        const latestTask = getLatestRenderableTask(taskData.currentChat);
        setWorkspaceStreamTask(latestTask ? cloneWorkspaceTask(latestTask) : undefined);
      }
    };

    let resumeReplayInFlight = false;
    let sawFollowIdle = false;
    const resyncAfterResumeDisconnect = async () => {
      if (resumeSettled || resumeReplayInFlight) {
        return;
      }
      const live = liveStreamsRef.current.get(conversationId);
      if (live && live.controller !== abortController) {
        return;
      }
      resumeReplayInFlight = true;
      idleResyncRequestIdsRef.current.add(resumeRequestId);
      try {
        const { replay, history, chat: hydrated, status } =
          await resyncAfterFollowIdle(
            conversationId,
            resumeRequestId,
            draftController.getSnapshot
          );
        if (resumeSettled) {
          return;
        }
        if (!hydrated) {
          parkResumeStream();
          return;
        }

        if (status === "WAITING_INPUT") {
          settleResumeReplay(
            history,
            applyWaitingUserInputState(hydrated),
            "WAITING_INPUT",
            WAITING_USER_HELP_HINT
          );
          return;
        }

        if (
          status === "SUCCESS" ||
          status === "FAILED" ||
          status === "STOPPED" ||
          status === "TIMEOUT"
        ) {
          const failureTip =
            replay.errorMsg || TERMINAL_FAILURE_TIPS[status] || "";
          settleResumeReplay(history, hydrated, status, failureTip);
          return;
        }

        // 未知状态不能擅自判定成功，继续观察同一个 Run B。
        parkResumeStream();
      } catch (error) {
        console.warn(`${options.errorLabel} replay resync failed`, error);
        parkResumeStream();
      } finally {
        resumeReplayInFlight = false;
        idleResyncRequestIdsRef.current.delete(resumeRequestId);
      }
    };

    const handleMessage = (data: AgentAnswerEnvelope) => {
      const live = liveStreamsRef.current.get(conversationId);
      if (!live || live.controller !== abortController) {
        return;
      }
      const eventSeq = Number(data.eventSeq || 0);
      const lastEventSeq = lastEventSeqRef.current.get(resumeRequestId) || 0;
      if (eventSeq > 0 && eventSeq <= lastEventSeq) {
        return;
      }
      if (eventSeq > 0) {
        lastEventSeqRef.current.set(resumeRequestId, eventSeq);
        updateActiveRunSeq(sessionId, eventSeq);
      }
      const { finished, resultMap, packageType } = data;
      if (applyWorkspaceFileControlFrame(data, sessionId)) {
        return;
      }
      const frameRequestId = String(data.reqId || "");
      if (
        !isSessionControlPackage(packageType) &&
        frameRequestId &&
        frameRequestId !== resumeRequestId
      ) {
        patchChatByRequestId(conversationId, frameRequestId, data);
        return;
      }
      followReconnectAttemptsRef.current.set(resumeRequestId, 0);
      if (packageType === "background_task_settled") {
        patchBackgroundTaskSettlement(conversationId, data);
        return;
      }
      if (packageType === "run_wake") {
        handleBackgroundRunWake(conversationId, data);
        return;
      }
      if (packageType === "run_wake_failed") {
        handleBackgroundRunWakeFailed(conversationId, data);
        return;
      }
      if (packageType === "follow_idle") {
        sawFollowIdle = true;
        void resyncAfterResumeDisconnect();
        return;
      }

      if (packageType === "follow_pending") {
        const retryMs = Number(data.retryMs);
        parkResumeStream(
          Number.isFinite(retryMs) && retryMs > 0 ? retryMs : undefined
        );
        return;
      }

      if (packageType === "heartbeat") {
        if (currentChat.loading && isActiveStream()) {
          const presence = resolveRunPresence({
            loading: true,
            chat: currentChat,
            isClusterMode: baseConversation.collaborationMode === "cluster",
            plan: currentChat.plan || currentChat.multiAgent?.plan,
          });
          if (presence.hint && currentChat.tip !== presence.hint) {
            currentChat = {
              ...currentChat,
              tip: presence.hint,
            };
            draftController.commit(draftController.replaceLastItem({ ...currentChat }));
          }
        }
        return;
      }

      const isTerminalGuardError =
        Boolean(finished) &&
        packageType === "result" &&
        Boolean(data.errorMsg) &&
        !resultMap?.eventData;
      if (isTerminalGuardError) {
        const streamStillActive = isActiveStream();
        clearActiveRun(resumeRequestId);
        followReconnectContextsRef.current.delete(resumeRequestId);
        clearFollowReconnectTimer(resumeRequestId);
        unbindLiveStream(conversationId, abortController);
        currentChat = applyGuardError(
          currentChat,
          data.errorMsg || "当前请求处理失败，请稍后重试"
        );
        if (streamStillActive) {
          setLoading(false);
        }
        draftController.commit(draftController.replaceLastItem({ ...currentChat }));
        return;
      }

      const eventData = normalizeEventData(resultMap?.eventData);
      if (eventData) {
        currentChat = applyStreamEventData(eventData, currentChat);
        // 与 sendMessage / followActiveRun 对齐：根 result 一到就收口主对话 loading。
        // 后台 run_in_background 子 Agent 未完成时后端会推迟 finished
        // （defer projection complete: background tasks still running），
        // 但终答已产出，UI 不能一直停在「工作中 X 秒」+ 转圈。
        const isRootResult =
          eventData.resultMap?.messageType === "result" &&
          canBecomeConclusion(
            normalizeAgentUiEvent({ eventData }),
            { frame: { ...data, reqId: eventData.resultMap?.requestId || "" } as unknown as ConversationReplayFrame }
          );
        if (isRootResult) {
          const conclusion = buildContentConclusion(eventData);
          if (conclusion) {
            currentChat.conclusion = conclusion;
          }
        }
        const rootResultLoadingPlan = planRootResultLoading({
          isRootResult,
          finished: Boolean(finished),
        });
        if (rootResultLoadingPlan === "settle") {
          ensureBackgroundControlStream(conversationId, baseConversation.sessionId);
          currentChat.loading = false;
          currentChat.tip = "";
          currentChat.metrics = {
            ...(currentChat.metrics || {}),
            status: currentChat.metrics?.status || "RUNNING",
          };
          if (isActiveStream()) {
            setLoading(false);
          }
        }
        if (isActiveStream() && shouldRefreshWorkspaceTask(eventData)) {
          scheduleWorkspaceStreamTask(currentChat, Boolean(finished));
        }
        if (!finished && !resumeSettled && rootResultLoadingPlan === "keep") {
          const presence = resolveRunPresence({
            loading: true,
            chat: currentChat,
            isClusterMode: baseConversation.collaborationMode === "cluster",
            plan: currentChat.plan || currentChat.multiAgent?.plan,
          });
          currentChat = {
            ...currentChat,
            tip: presence.hint,
          };
        }
      }

      // 与主链路一致：任意 finished 帧都应收口，不能只认 packageType=result
      // 业务 finished 后仍可能短暂保持 SSE（后端 markAnswered 后再关流），勿重复 settle。
      if (finished) {
        if (isHitlYieldEvent(eventData)) {
          resumeSettled = true;
          currentChat = applyWaitingUserInputState(currentChat);
          clearActiveRun(resumeRequestId);
          followReconnectContextsRef.current.delete(resumeRequestId);
          clearFollowReconnectTimer(resumeRequestId);
          const streamStillActive = isActiveStream();
          unbindLiveStream(conversationId, abortController);
          notifyTurnSettled(resumeRequestId);
          if (streamStillActive) {
            setLoading(false);
          }
        } else {
          settleResumeSuccess();
        }
      }

      const taskData = handleTaskData(
        currentChat,
        baseConversation.collaborationMode === "cluster",
        currentChat.multiAgent
      );
      if (isActiveStream()) {
        setTaskList(taskData.taskList);
      }
      draftController.commit(draftController.replaceLastItem({ ...currentChat }));
    };

    void (async () => {
      try {
        await options.submit(resumeRequestId);
      } catch (error) {
        const concurrent =
          error instanceof AgentQuerySubmitError && error.concurrent;
        const messageText = error instanceof Error ? error.message : CONCURRENT_RUN_HINT;
        if (concurrent) {
          toast.warning(messageText || CONCURRENT_RUN_HINT);
        }
        const streamStillActive = isActiveStream();
        clearActiveRun(resumeRequestId);
        followReconnectContextsRef.current.delete(resumeRequestId);
        clearFollowReconnectTimer(resumeRequestId);
        unbindLiveStream(conversationId, abortController);
        currentChat = applyGuardError(
          currentChat,
          concurrent ? CONCURRENT_RUN_HINT : messageText || "请求未能建立，请稍后重试"
        );
        if (streamStillActive) {
          setLoading(false);
        }
        draftController.commit(draftController.replaceLastItem({ ...currentChat }));
        return;
      }
      if (abortController.signal.aborted) {
        return;
      }
      lastEventSeqRef.current.set(resumeRequestId, readSessionCursor(sessionId));
      querySSE(
        {
          method: "GET",
          body: null,
          lastEventId: undefined,
          signal: abortController.signal,
          retryOnError: false,
          handleEventId: (eventId) => updateActiveRunEvent(sessionId, eventId),
          parser: parseAgentAnswer,
          handleMessage,
          handleError: (error) => {
            if (
              releasedObservationsRef.current.has(abortController) ||
              sawFollowIdle
            ) {
              return;
            }
            console.error(`${options.errorLabel} resume SSE error`, error);
            queueMicrotask(() => {
              if (
                releasedObservationsRef.current.has(abortController) ||
                sawFollowIdle ||
                resumeSettled
              ) {
                return;
              }
              void resyncAfterResumeDisconnect();
            });
          },
          handleClose: () => {
            if (
              releasedObservationsRef.current.has(abortController) ||
              sawFollowIdle
            ) {
              return;
            }
            queueMicrotask(() => {
              if (
                releasedObservationsRef.current.has(abortController) ||
                sawFollowIdle ||
                resumeSettled
              ) {
                return;
              }
              void resyncAfterResumeDisconnect();
            });
          },
        },
        buildAgentSessionStreamUrl({
          sessionId,
          lastEventSeq: readSessionCursor(sessionId),
        })
      );
    })();
  });

  const resumeAskUserRun = useMemoizedFn((detail: AskUserResumeEventDetail) => {
    resumeHitlRun(detail, {
      submit: submitAskUserResume,
      markDecided: markAskUserQuestionsAnswered,
      errorLabel: "ask-user",
    });
  });

  const resumePlanApprovalRun = useMemoizedFn((detail: PlanApprovalResumeEventDetail) => {
    resumeHitlRun(detail, {
      submit: submitPlanApprovalResume,
      markDecided: markPlanApprovalsDecided,
      errorLabel: "plan-approval",
    });
  });

  const resumeDesktopControlRun = useMemoizedFn((detail: DesktopControlResumeEventDetail) => {
    resumeHitlRun(detail, {
      submit: submitDesktopControlResume,
      markDecided: (chat) => markDesktopControlCompleted(chat, detail.controlId),
      errorLabel: "desktop-control",
    });
  });

  useEffect(() => {
    const onAskResume = (event: Event) => {
      const detail = (event as CustomEvent<AskUserResumeEventDetail>).detail;
      resumeAskUserRun(detail);
    };
    const onPlanResume = (event: Event) => {
      const detail = (event as CustomEvent<PlanApprovalResumeEventDetail>).detail;
      resumePlanApprovalRun(detail);
    };
    const onDesktopResume = (event: Event) => {
      const detail = (event as CustomEvent<DesktopControlResumeEventDetail>).detail;
      resumeDesktopControlRun(detail);
    };
    window.addEventListener(ASK_USER_RESUME_EVENT, onAskResume as EventListener);
    window.addEventListener(PLAN_APPROVAL_RESUME_EVENT, onPlanResume as EventListener);
    window.addEventListener(DESKTOP_CONTROL_RESUME_EVENT, onDesktopResume as EventListener);
    return () => {
      window.removeEventListener(ASK_USER_RESUME_EVENT, onAskResume as EventListener);
      window.removeEventListener(PLAN_APPROVAL_RESUME_EVENT, onPlanResume as EventListener);
      window.removeEventListener(DESKTOP_CONTROL_RESUME_EVENT, onDesktopResume as EventListener);
    };
  }, [resumeAskUserRun, resumePlanApprovalRun, resumeDesktopControlRun]);

  // 页签恢复 / 网络恢复时，立即对所有仍 RUNNING 的断流 run 触发 follow。
  useEffect(() => {
    if (readOnly) {
      return;
    }
    const kickReconnect = () => {
      followReconnectContextsRef.current.forEach((ctx, requestId) => {
        if (idleResyncRequestIdsRef.current.has(requestId)) {
          return;
        }
        if (hasConversationLiveStream(ctx.conversationId)) {
          return;
        }
        if (followReconnectTimersRef.current.has(requestId)) {
          clearFollowReconnectTimer(requestId);
        }
        scheduleFollowReconnect(ctx.conversationId, requestId, 0);
      });
    };
    const onVisibility = () => {
      if (document.visibilityState === "visible") {
        kickReconnect();
      }
    };
    window.addEventListener("online", kickReconnect);
    document.addEventListener("visibilitychange", onVisibility);
    return () => {
      window.removeEventListener("online", kickReconnect);
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, [
    clearFollowReconnectTimer,
    hasConversationLiveStream,
    readOnly,
    scheduleFollowReconnect,
  ]);

  const resolveActiveRequestId = useMemoizedFn((conversationId?: string) => {
    const id = conversationId || conversationRef.current.id;
    if (activeRequestIdRef.current) {
      return activeRequestIdRef.current;
    }
    const live = liveStreamsRef.current.get(id);
    if (live?.requestId) {
      return live.requestId;
    }
    const lastRunning = [...(conversationRef.current.chatList || [])]
      .reverse()
      .find((chat) => isChatItemRunning(chat) && chat.requestId);
    return lastRunning?.requestId || null;
  });

  const injectActiveRun = useMemoizedFn(async (text: string, clientMessageId?: string) => {
    const activeConversation = conversationRef.current;
    const requestId = resolveActiveRequestId(activeConversation.id);
    const trimmed = (text || "").trim();
    if (!requestId || !trimmed) {
      return false;
    }
    try {
      const { agentRunApi } = await import("@/services/agentRun");
      const data = await agentRunApi.inject({
        sessionId: activeConversation.sessionId,
        requestId,
        text: trimmed,
        clientMessageId: clientMessageId || getUniqId(),
      });
      if (data?.mode === "new_run") {
        return "new_run";
      }
      if (data?.held === true) {
        return "held";
      }
      if (!data || data.accepted !== true) {
        console.warn("inject run rejected", data);
        return false;
      }
      return true;
    } catch (error) {
      console.warn("inject run failed", error);
      return false;
    }
  });

  const sendMessage = useMemoizedFn((
    inputInfo: CHAT.TInputInfo,
    injectRetryDepth = 0,
    ingressRetry?: IngressRetry
  ) => {
    const liveConversation = conversationRef.current;
    const target = inputInfo.target;
    if (!target) {
      console.warn(
        "sendMessage missing conversation target; falling back to current conversation",
        {
          conversationId: liveConversation.id,
          sessionId: liveConversation.sessionId,
        }
      );
    }
    // 身份字段以提交快照为准，内容仍取当前视图，避免首条消息读到上一个会话。
    const baseConversation = target
      ? {
          ...liveConversation,
          id: target.conversationId,
          sessionId: target.sessionId,
          productType: target.productType,
          collaborationMode: target.collaborationMode,
          mainAgentKey: target.mainAgentKey,
        }
      : liveConversation;
    const conversationId = baseConversation.id;
    const { message, collaborationMode, agentKey } = inputInfo;
    const isClusterMode = collaborationMode === "cluster";
    const effectiveAgentKey = isClusterMode
      ? null
      : agentKey?.trim() || baseConversation.mainAgentKey || "general-purpose";

    const lastChat = (baseConversation.chatList || [])[baseConversation.chatList.length - 1];
    const parentLoopLive =
      !injectRetryDepth &&
      !skipInjectRef.current &&
      (isParentLoopLive(lastChat) ||
        [...followReconnectContextsRef.current.values()].some(
          (ctx) =>
            ctx.conversationId === conversationId && isParentLoopLive(ctx.seedChat)
        ));
    skipInjectRef.current = false;
    if (parentLoopLive) {
      void injectActiveRun(message).then((outcome) => {
        if (outcome === true) {
          toast.success("已作为指导发送");
          return;
        }
        if (outcome === "new_run") {
          // 后端持续应答 new_run 时必须有界：超过上限按并发冲突提示，不无限递归。
          if (injectRetryDepth >= MESSAGE_INJECT_RETRY_CAP) {
            console.warn("inject run new_run retry cap reached", injectRetryDepth);
            toast.warning(CONCURRENT_RUN_HINT);
            return;
          }
          skipInjectRef.current = true;
          sendMessage(inputInfo, injectRetryDepth + 1);
          return;
        }
        if (outcome === "held") {
          toast.warning(HELD_MESSAGE_HINT);
          return;
        }
        toast.warning(CONCURRENT_RUN_HINT);
      });
      return;
    }

    const requestId = ingressRetry?.requestId || getUniqId();
    const clientMessageId = requestId;
    if (!(baseConversation.chatList || []).length) {
      // 首条消息：sessionId 还是前端生成的草稿，等提交成功后再建控制流。
      unpersistedSessionIdsRef.current.add(baseConversation.sessionId);
    }
    clearFollowReconnectTimer(requestId);
    followReconnectAttemptsRef.current.delete(requestId);
    followReconnectContextsRef.current.delete(requestId);
    const previous = liveStreamsRef.current.get(conversationId);
    // 一个会话只保留一个前端观察连接；新 run 必须绑定新的 controller，
    // 否则旧回调会继续占用 activeRequestIdRef，导致 stop/inject 操作旧 run。
    if (previous) {
      markObservationReleased(previous.controller);
      previous.controller.abort();
    }
    const abortController = new AbortController();
    bindForegroundStream(conversationId, requestId, abortController);
    saveActiveRun(baseConversation.sessionId, requestId);
    lastEventSeqRef.current.set(requestId, 0);
    const isActiveStream = () =>
      conversationRef.current.id === conversationId &&
      activeRequestIdRef.current === requestId;
    const previousContextUsage = resolveLatestContextUsage(
      baseConversation.chatList || []
    );
    let currentChat = createRunningChat(
      inputInfo,
      baseConversation.sessionId,
      requestId,
      isClusterMode
    );
    if (previousContextUsage) {
      currentChat.contextUsage = previousContextUsage;
    }

    if (isClusterMode) {
      currentChat = {
        ...currentChat,
        tip: resolveRunPresence({
          loading: true,
          chat: currentChat,
          isClusterMode: isClusterMode,
        }).hint,
      };
    }

    followReconnectContextsRef.current.set(requestId, {
      conversationId,
      sessionId: baseConversation.sessionId,
      requestId,
      productType: baseConversation.productType,
      isClusterMode,
      seedChat: { ...currentChat },
    });

    if (isClusterMode) {
      setStreamingThoughtMap((previous) => ({
        ...previous,
        [requestId]: "",
      }));
    }

    const initialConversation = createDraftConversation(baseConversation, {
      chatTitle: message || "",
      productType: baseConversation.productType,
      collaborationMode: isClusterMode ? "cluster" : "normal",
      mainAgentKey: effectiveAgentKey,
      mainAgentDisplayName: isClusterMode
        ? "协调者"
        : effectiveAgentKey === baseConversation.mainAgentKey
          ? baseConversation.mainAgentDisplayName
          : effectiveAgentKey,
      chatList: [...baseConversation.chatList, { ...currentChat }],
    });
    const draftController = createConversationDraftController<CHAT.ChatItem>(
      conversationId,
      initialConversation,
      "chatList",
      commitConversation,
      () => conversationSnapshotsRef.current.get(conversationId)
    );

    draftController.commit(initialConversation);
    setLoading(true);
    onPrepareStreamingWorkspace?.();

    /**
     * 流式任务会先把原始事件累积在 multiAgent.tasks，再由 handleTaskData 派生出左侧时间线需要的 chat.tasks。
     * 这里在节流刷新任务视图时，把派生后的 chat 一并回写到会话快照，避免左侧对话区一直停留在旧数据。
     */
    const syncDerivedConversationSnapshot = (nextChat: CHAT.ChatItem) => {
      pendingConversation = draftController.replaceLastItem({ ...nextChat });
    };

    const params = buildAgentStreamRequest({
      sessionId: baseConversation.sessionId,
      requestId,
      message,
      collaborationMode: isClusterMode ? "cluster" : "normal",
      agentKey: effectiveAgentKey,
      outputStyle: inputInfo.outputStyle === "dataAgent" ? "dataAgent" : undefined,
      files: inputInfo.files,
      model: inputInfo.model,
      thinking: inputInfo.thinking,
      thinkingEffort: inputInfo.thinkingEffort,
      forcePlanMode: inputInfo.forcePlanMode,
    });
    let pendingConversation: CHAT.ConversationHistory | null = null;
    let pendingTaskData: ReturnType<typeof handleTaskData> | null = null;
    let taskDataDirty = false;
    /** 上一条事件是否为 llm_retry；心跳据此保留重试提示，避免依赖文案匹配。 */
    let llmRetryTipActive = false;
    // 原始事件先写入 currentChat.multiAgent，再由 handleTaskData 派生工作区/时间线；两类状态不能混为一谈。
    let pendingFlushFrame: number | null = null;
    let lastConversationFlushAt = 0;
    let lastTaskFlushAt = 0;
    const CONVERSATION_FLUSH_INTERVAL = 16;
    /** 工作区 taskList 可略节流；时间线 chat.tasks 必须随事件即时派生 */
    const TASK_FLUSH_INTERVAL = 96;

    const flushNonChatUpdates = (force = false) => {
      if (!pendingConversation && !pendingTaskData && !taskDataDirty) {
        return;
      }

      const now = performance.now();
      // 会话快照与任务面板使用不同刷新频率：前者保持响应，后者避免每个 SSE chunk 都触发重渲染。
      // 只要有新事件就重建 chat.tasks，避免 multiAgent 已更新但时间线仍停在旧快照
      if (taskDataDirty) {
        const derived = handleTaskData(
          currentChat,
          isClusterMode,
          currentChat.multiAgent
        );
        syncDerivedConversationSnapshot(derived.currentChat);
        taskDataDirty = false;
        if (force || now - lastTaskFlushAt >= TASK_FLUSH_INTERVAL) {
          pendingTaskData = derived;
        }
      }

      const shouldFlushConversation =
        !!pendingConversation &&
        (force || now - lastConversationFlushAt >= CONVERSATION_FLUSH_INTERVAL);
      const shouldFlushTask =
        !!pendingTaskData && (force || now - lastTaskFlushAt >= TASK_FLUSH_INTERVAL);
      const streamStillActive = isActiveStream();

      if (shouldFlushTask && pendingTaskData) {
        if (streamStillActive) {
          setTaskList(pendingTaskData.taskList);
          setPlan(pendingTaskData.plan);
          setShowAction(resolveActionPanelVisibility({ taskList: pendingTaskData.taskList }));
        }
        pendingTaskData = null;
        lastTaskFlushAt = now;
      }

      if (shouldFlushConversation && pendingConversation) {
        commitConversation(conversationId, pendingConversation);
        pendingConversation = null;
        lastConversationFlushAt = now;
      }
    };

    const scheduleNonChatFlush = (force = false) => {
      if (force) {
        if (pendingFlushFrame) {
          cancelAnimationFrame(pendingFlushFrame);
          pendingFlushFrame = null;
        }
        flushNonChatUpdates(true);
        return;
      }

      if (pendingFlushFrame) {
        return;
      }

      pendingFlushFrame = requestAnimationFrame(() => {
        pendingFlushFrame = null;
        flushNonChatUpdates(false);
        if (pendingConversation || pendingTaskData || taskDataDirty) {
          scheduleNonChatFlush(false);
        }
      });
    };

    const handleMessage = (data: AgentAnswerEnvelope) => {
      const live = liveStreamsRef.current.get(conversationId);
      if (!live || live.controller !== abortController) {
        return;
      }
      const eventSeq = Number(data.eventSeq || 0);
      const lastEventSeq = lastEventSeqRef.current.get(requestId) || 0;
      if (eventSeq > 0 && eventSeq <= lastEventSeq) {
        return;
      }
      if (eventSeq > 0) {
        lastEventSeqRef.current.set(requestId, eventSeq);
        updateActiveRunSeq(baseConversation.sessionId, eventSeq);
      }
      const { finished, resultMap, packageType, status } = data;
      if (applyWorkspaceFileControlFrame(data, baseConversation.sessionId)) {
        return;
      }
      const frameRequestId = String(data.reqId || "");
      if (
        !isSessionControlPackage(packageType) &&
        frameRequestId &&
        frameRequestId !== requestId
      ) {
        patchChatByRequestId(conversationId, frameRequestId, data);
        return;
      }
      // 收到任意有效帧说明主观察流正常，后续断开不应沿用旧的退避次数。
      followReconnectAttemptsRef.current.set(requestId, 0);
      if (packageType === "background_task_settled") {
        patchBackgroundTaskSettlement(conversationId, data);
        return;
      }
      if (packageType === "run_wake") {
        handleBackgroundRunWake(conversationId, data);
        return;
      }
      if (packageType === "run_wake_failed") {
        handleBackgroundRunWakeFailed(conversationId, data);
        return;
      }
      const streamStillActive = isActiveStream();
      const isTerminalGuardError =
        Boolean(finished) &&
        packageType === "result" &&
        Boolean(data.errorMsg) &&
        !resultMap?.eventData;

      // 结束错误、角色不可用、token 耗尽和普通事件是互斥处理分支；终态分支必须先停止 loading 再落快照。
      if (isTerminalGuardError) {
        const errorText = data.errorMsg || "当前请求处理失败，请稍后重试";
        clearActiveRun(requestId);
        unbindLiveStream(conversationId, abortController);
        if (streamStillActive) {
          setLoading(false);
        }

        currentChat = applyGuardError(currentChat, errorText);
        const taskData = handleTaskData(
          currentChat,
          isClusterMode,
          currentChat.multiAgent
        );
        if (streamStillActive) {
          setTaskList(taskData.taskList);
        }
        draftController.commit(
          draftController.replaceLastItem({ ...currentChat })
        );
        return;
      }

      if (status === "tokenUseUp") {
        clearActiveRun(requestId);
        unbindLiveStream(conversationId, abortController);
        if (streamStillActive) {
          onTokenUseUp?.();
        }
        const taskData = handleTaskData(
          currentChat,
          isClusterMode,
          currentChat.multiAgent
        );
        currentChat = {
          ...currentChat,
          loading: false,
          metrics: {
            ...(currentChat.metrics || {}),
            status: "FAILED",
          },
        };
        if (streamStillActive) {
          setLoading(false);
          setTaskList(taskData.taskList);
        }
        draftController.commit(
          draftController.replaceLastItem({ ...currentChat })
        );
        return;
      }

      if (packageType === "heartbeat") {
        if (streamStillActive && currentChat.loading) {
          const presence = resolveRunPresence({
            loading: true,
            chat: currentChat,
            isClusterMode: isClusterMode,
            plan: currentChat.plan || currentChat.multiAgent?.plan,
          });
          // 重试等待期间心跳不要冲掉「正在重试」提示
          if (presence.hint && !llmRetryTipActive && currentChat.tip !== presence.hint) {
            currentChat = {
              ...currentChat,
              tip: presence.hint,
            };
            pendingConversation = draftController.replaceLastItem({ ...currentChat });
            scheduleNonChatFlush(false);
          }
        }
        return;
      }

      const eventData = normalizeEventData(resultMap?.eventData);
      if (!eventData) {
        // stream_settle / 空 eventData 仍可能带 finished=true，必须收口 loading。
        if (finished) {
          clearActiveRun(requestId);
          followReconnectContextsRef.current.delete(requestId);
          followReconnectAttemptsRef.current.delete(requestId);
          clearFollowReconnectTimer(requestId);
          unbindLiveStream(conversationId, abortController);
          notifyTurnSettled(requestId);
          if (hasPendingAskUserQuestion(currentChat)) {
            currentChat = applyWaitingUserInputState(currentChat);
          } else {
            currentChat = {
              ...currentChat,
              loading: false,
              tip: "",
              metrics: {
                ...(currentChat.metrics || {}),
                status: "SUCCESS",
              },
            };
          }
          if (streamStillActive) {
            setLoading(false);
          }
          pendingConversation = draftController.replaceLastItem({ ...currentChat });
          scheduleNonChatFlush(true);
        }
        return;
      }

      const isPlanThoughtEvent = eventData.messageType === "plan_thought";
      const isPlanThoughtFinal = Boolean(eventData.resultMap?.isFinal || finished);
      // combineData 只负责把事件合并进原始会话，后续再根据事件类型触发工作区同步和最终结论覆盖。
      currentChat = applyStreamEventData(eventData, currentChat);
      llmRetryTipActive = isLlmRetryEvent(eventData);
      // 根 result 收口：结论区已有流式正文时只并元数据、不覆盖正文（ZCode 行模型）；
      // 没有流式段才用 result 建结论。$$$ 点名由 ConclusionSection 剥离并映射会话文件。
      // 子 Agent result 带 parentToolUseId，只挂工作区，不能覆盖主对话终答。
      // 有后台任务时后端会推迟 finished；这里仍收口主对话 loading，SSE 继续接收结算事件。
      const isRootResult =
        eventData.resultMap?.messageType === "result" &&
        canBecomeConclusion(
          normalizeAgentUiEvent({ eventData }),
          { frame: { ...data, reqId: eventData.resultMap?.requestId || "" } as unknown as ConversationReplayFrame }
        );
      if (isRootResult) {
        if (!settleRootResultConclusion(currentChat, eventData)) {
          const conclusion = buildContentConclusion(eventData);
          if (conclusion) {
            currentChat.conclusion = conclusion;
          }
        }
      }
      const rootResultLoadingPlan = planRootResultLoading({
        isRootResult,
        finished: Boolean(finished),
      });
      if (rootResultLoadingPlan === "settle") {
        ensureBackgroundControlStream(conversationId, baseConversation.sessionId);
        currentChat.loading = false;
        currentChat.tip = "";
        currentChat.metrics = {
          ...(currentChat.metrics || {}),
          status: currentChat.metrics?.status || "RUNNING",
        };
        if (streamStillActive) {
          setLoading(false);
        }
      }
      if (streamStillActive && shouldRefreshWorkspaceTask(eventData)) {
        scheduleWorkspaceStreamTask(currentChat, finished);
      }
      if (streamStillActive && isClusterMode && isPlanThoughtEvent) {
        const latestThought = currentChat.thought || currentChat.multiAgent.plan_thought || "";
        scheduleStreamingThought(currentChat.requestId, latestThought, isPlanThoughtFinal);
      }
      if (!isPlanThoughtEvent) {
        taskDataDirty = true;
      }
      if (finished) {
        clearActiveRun(requestId);
        followReconnectContextsRef.current.delete(requestId);
        followReconnectAttemptsRef.current.delete(requestId);
        clearFollowReconnectTimer(requestId);
        unbindLiveStream(conversationId, abortController);
        notifyTurnSettled(requestId);
        // plan_approval / ask_user_question 让步后的 finished 必须进 WAITING_INPUT，不能标 SUCCESS
        if (isHitlYieldEvent(eventData) || hasPendingAskUserQuestion(currentChat)) {
          currentChat = applyWaitingUserInputState(currentChat);
        } else {
          currentChat.loading = false;
          currentChat.tip = "";
          currentChat.metrics = {
            ...(currentChat.metrics || {}),
            status: "SUCCESS",
          };
        }
        if (streamStillActive) {
          setLoading(false);
        }
        if (streamStillActive && isClusterMode) {
          const finalThought = currentChat.thought || currentChat.multiAgent.plan_thought || "";
          scheduleStreamingThought(currentChat.requestId, finalThought, true);
        }
      } else if (isLlmRetryEvent(eventData)) {
        // combineData 已写入重试 tip，此处保持原样，勿被 presence 覆盖
        followReconnectContextsRef.current.set(requestId, {
          conversationId,
          sessionId: baseConversation.sessionId,
          requestId,
          productType: baseConversation.productType,
          isClusterMode,
          seedChat: { ...currentChat },
        });
      } else if (isHitlYieldEvent(eventData) || hasPendingAskUserQuestion(currentChat)) {
        currentChat = {
          ...currentChat,
          tip: WAITING_USER_HELP_HINT,
        };
        followReconnectContextsRef.current.set(requestId, {
          conversationId,
          sessionId: baseConversation.sessionId,
          requestId,
          productType: baseConversation.productType,
          isClusterMode,
          seedChat: { ...currentChat },
        });
      } else {
        const presence = resolveRunPresence({
          loading: true,
          chat: currentChat,
          isClusterMode: isClusterMode,
          plan: currentChat.plan || currentChat.multiAgent?.plan,
        });
        currentChat = {
          ...currentChat,
          tip: presence.hint,
        };
        followReconnectContextsRef.current.set(requestId, {
          conversationId,
          sessionId: baseConversation.sessionId,
          requestId,
          productType: baseConversation.productType,
          isClusterMode,
          seedChat: { ...currentChat },
        });
      }

      draftController.replaceLastItem({ ...currentChat });
      if (!isPlanThoughtEvent || isPlanThoughtFinal) {
        pendingConversation = draftController.getSnapshot();
        // 过程文 / 工具占位 / 工具结果：强制刷新，避免等工具跑完才整块冒泡
        scheduleNonChatFlush(shouldForceTimelineFlush(eventData, finished));
      }
    };

    const shouldKeepObserving = () => {
      if (currentChat.loading) return true;
      if (followReconnectContextsRef.current.has(requestId)) return true;
      const runStatus = String(currentChat.metrics?.status || "").toUpperCase();
      if (runStatus === "RUNNING") return true;
      return false;
    };

    let streamOpened = false;
    /**
     * 409 兜底改成指导后，撤回本地乐观壳：注入内容不进入时间线（与本地 inject 一致）。
     */
    const rollbackBeforeStreamOpened = () => {
      const streamStillActive = isActiveStream();
      clearActiveRun(requestId);
      followReconnectContextsRef.current.delete(requestId);
      clearFollowReconnectTimer(requestId);
      unbindLiveStream(conversationId, abortController);
      if (streamStillActive) {
        setLoading(false);
      }
      const latest =
        conversationSnapshotsRef.current.get(conversationId) ||
        conversationRef.current;
      draftController.commit({
        ...latest,
        chatList: latest.chatList.filter((chat) => chat.requestId !== requestId),
      });
    };

    const failBeforeStreamOpened = (messageText?: string) => {
      const streamStillActive = isActiveStream();
      clearActiveRun(requestId);
      followReconnectContextsRef.current.delete(requestId);
      clearFollowReconnectTimer(requestId);
      unbindLiveStream(conversationId, abortController);
      currentChat = applyGuardError(
        currentChat,
        messageText || "请求未能建立，请稍后重试"
      );
      if (streamStillActive) {
        setLoading(false);
      }
      pendingConversation = draftController.replaceLastItem({ ...currentChat });
      scheduleNonChatFlush(true);
    };

    const handleError = (error: unknown) => {
      if (releasedObservationsRef.current.has(abortController)) {
        return;
      }
      console.error("SSE stream error", error);
      // HTTP 绑定/网关错误发生在 SSE 建立前，后端尚未创建 session/run，不能进入 follow。
      if (!streamOpened) {
        failBeforeStreamOpened();
        return;
      }
      if (!shouldKeepObserving()) {
        unbindLiveStream(conversationId, abortController);
        return;
      }
      const live = liveStreamsRef.current.get(conversationId);
      if (live && live.controller !== abortController) {
        return;
      }
      const streamStillActive = isActiveStream();
      unbindLiveStream(conversationId, abortController);
      // AskUserQuestion / ExitPlanMode 让步后 SSE 正常结束：进入等待输入，不要当成断线 follow
      if (hasPendingAskUserQuestion(currentChat)) {
        currentChat = applyWaitingUserInputState(currentChat);
        clearActiveRun(requestId);
        followReconnectContextsRef.current.delete(requestId);
        clearFollowReconnectTimer(requestId);
        if (streamStillActive) {
          setLoading(false);
        }
        pendingConversation = draftController.replaceLastItem({ ...currentChat });
        scheduleNonChatFlush(true);
        return;
      }
      // 原始 POST 断开后不能重发 query，否则会创建第二个 Agent；先释放旧观察流，
      // 再通过 follow 接口续绑同一个 requestId。
      currentChat = {
        ...currentChat,
        tip: CONNECTION_LOST_HINT,
      };
      followReconnectContextsRef.current.set(requestId, {
        conversationId,
        sessionId: baseConversation.sessionId,
        requestId,
        productType: baseConversation.productType,
        isClusterMode,
        seedChat: { ...currentChat },
      });
      pendingConversation = draftController.replaceLastItem({ ...currentChat });
      scheduleNonChatFlush(false);
      scheduleFollowReconnect(conversationId, requestId);
    };

    const handleClose = () => {
      if (releasedObservationsRef.current.has(abortController)) {
        return;
      }
      scheduleNonChatFlush(true);
      queueMicrotask(() => {
        if (releasedObservationsRef.current.has(abortController)) {
          return;
        }
        if (!shouldKeepObserving()) {
          unbindLiveStream(conversationId, abortController);
          return;
        }
        const live = liveStreamsRef.current.get(conversationId);
        if (live && live.controller !== abortController) {
          return;
        }
        const streamStillActive = isActiveStream();
        unbindLiveStream(conversationId, abortController);
        // AskUserQuestion / ExitPlanMode 让步后 SSE 正常结束：进入等待输入，不要当成断线 follow
        if (hasPendingAskUserQuestion(currentChat)) {
          currentChat = applyWaitingUserInputState(currentChat);
          clearActiveRun(requestId);
          followReconnectContextsRef.current.delete(requestId);
          clearFollowReconnectTimer(requestId);
          if (streamStillActive) {
            setLoading(false);
          }
          pendingConversation = draftController.replaceLastItem({ ...currentChat });
          scheduleNonChatFlush(true);
          return;
        }
        // 服务端/代理可能以 EOF 结束响应但没有触发 onerror，同样切到 follow。
        currentChat = {
          ...currentChat,
          tip: CONNECTION_LOST_HINT,
        };
        followReconnectContextsRef.current.set(requestId, {
          conversationId,
          sessionId: baseConversation.sessionId,
          requestId,
          productType: baseConversation.productType,
          isClusterMode,
          seedChat: { ...currentChat },
        });
        pendingConversation = draftController.replaceLastItem({ ...currentChat });
        scheduleNonChatFlush(false);
        scheduleFollowReconnect(conversationId, requestId, 300);
      });
    };

    lastEventSeqRef.current.set(requestId, readSessionCursor(baseConversation.sessionId));

    void (async () => {
      try {
        const submitted = await submitAgentQuery(params);
        // POST 返回即代表服务端已 upsert session 行，可以安全建常驻控制流。
        unpersistedSessionIdsRef.current.delete(baseConversation.sessionId);
        setSessionReadyVersion((version) => version + 1);
        if (isAgentGuidanceMode(submitted.mode)) {
          rollbackBeforeStreamOpened();
          toast.success(
            submitted.mode === "queued" ? "已作为指导排队" : "已作为指导发送"
          );
          if (
            submitted.activeRequestId &&
            !hasConversationLiveStream(conversationId)
          ) {
            followActiveRun(submitted.activeRequestId);
          }
          return;
        }
        if (isAgentHeldMode(submitted.mode)) {
          rollbackBeforeStreamOpened();
          toast.warning(HELD_MESSAGE_HINT);
          return;
        }
      } catch (error) {
        const submitError = error instanceof AgentQuerySubmitError ? error : null;
        if (submitError?.concurrent) {
          // 409 说明服务端已有同一会话的活跃 run，session 行必然存在。
          unpersistedSessionIdsRef.current.delete(baseConversation.sessionId);
          setSessionReadyVersion((version) => version + 1);
        }
        if (
          shouldRetryInjectFailed({
            status: submitError?.status,
            mode: submitError?.mode,
            retryable: submitError?.retryable,
            retryCount: ingressRetry?.count ?? 0,
          })
        ) {
          rollbackBeforeStreamOpened();
          sendMessage(inputInfo, injectRetryDepth + 1, {
            requestId,
            count: (ingressRetry?.count ?? 0) + 1,
          });
          return;
        }
        const concurrent = submitError?.concurrent === true;
        const messageText = error instanceof Error ? error.message : CONCURRENT_RUN_HINT;
        const activeRequestId = submitError?.activeRequestId ?? null;
        // 轮询还没追上 QQ 侧 run 时，服务端会以 409 + activeRequestId 拒绝；
        // 把这条消息改投成指导，而不是让用户手动重发。重试过的提交不再二次注入。
        const canInjectFallback =
          concurrent &&
          injectRetryDepth === 0 &&
          !!activeRequestId &&
          (!submitError?.activeSessionId ||
            submitError.activeSessionId === baseConversation.sessionId);
        if (canInjectFallback && activeRequestId) {
          try {
            const { agentRunApi } = await import("@/services/agentRun");
            const data = await agentRunApi.inject({
              sessionId: baseConversation.sessionId,
              requestId: activeRequestId,
              text: message,
              clientMessageId,
            });
            if (data?.mode === "new_run") {
              // 旧 run 已结束：撤回乐观壳，有界重试一次正常提交。
              rollbackBeforeStreamOpened();
              skipInjectRef.current = true;
              sendMessage(inputInfo, injectRetryDepth + 1);
              return;
            }
            if (data?.held === true) {
              rollbackBeforeStreamOpened();
              toast.warning(HELD_MESSAGE_HINT);
              return;
            }
            if (data && data.accepted === true) {
              rollbackBeforeStreamOpened();
              toast.success("已作为指导发送");
              return;
            }
          } catch (injectError) {
            console.warn("concurrent run inject fallback failed", injectError);
          }
          rollbackBeforeStreamOpened();
          toast.warning(messageText || CONCURRENT_RUN_HINT);
          return;
        }
        if (concurrent) {
          toast.warning(messageText || CONCURRENT_RUN_HINT);
        }
        failBeforeStreamOpened(
          concurrent ? CONCURRENT_RUN_HINT : messageText || "请求未能建立，请稍后重试"
        );
        return;
      }
      // POST 已确认：run 行已落库，此时才允许 timeline 流订阅。
      currentChat = { ...currentChat, requestAccepted: true };
      pendingConversation = draftController.replaceLastItem({ ...currentChat });
      scheduleNonChatFlush(true);
      streamOpened = true;
      querySSE(
        {
          method: "GET",
          body: null,
          lastEventId: undefined,
          signal: abortController.signal,
          retryOnError: false,
          handleOpen: () => {
            streamOpened = true;
          },
          handleEventId: (eventId) =>
            updateActiveRunEvent(baseConversation.sessionId, eventId),
          parser: parseAgentAnswer,
          handleMessage,
          handleError,
          handleClose,
        },
        buildAgentSessionStreamUrl({
          sessionId: baseConversation.sessionId,
          lastEventSeq: readSessionCursor(baseConversation.sessionId),
        })
      );
    })();
  });

  const regenerateLastMessage = useMemoizedFn(() => {
    const last = conversation.chatList[conversation.chatList.length - 1];
    if (!last || loading || isChatItemRunning(last)) {
      return;
    }

    sendMessage({
      message: last.query,
      collaborationMode: conversation.collaborationMode,
      agentKey: conversation.mainAgentKey,
    });
  });

  /** Kimi 式 Undo：删除末轮对话，返回 user query 供回填输入框 */
  const undoLastUserTurn = useMemoizedFn((): string | null => {
    const lastChat = conversationRef.current.chatList?.[conversationRef.current.chatList.length - 1];
    if (loading || isChatItemRunning(lastChat)) {
      return null;
    }
    const activeConversation = conversationRef.current;
    const chatList = activeConversation.chatList || [];
    const last = chatList[chatList.length - 1];
    if (!last?.query) {
      return null;
    }
    const query = last.query;
    onConversationChange(activeConversation.id, {
      ...activeConversation,
      chatList: chatList.slice(0, -1),
      updatedAt: Date.now(),
    });
    return query;
  });

  const stopActiveRun = useMemoizedFn(async () => {
    const activeConversation = conversationRef.current;
    const requestId = resolveActiveRequestId(activeConversation.id);
    if (!requestId) {
      return;
    }
    clearFollowReconnectTimer(requestId);
    followReconnectAttemptsRef.current.delete(requestId);
    followReconnectSettleRef.current.delete(requestId);
    // 先解绑旧实时流，再发停止请求。后端停止会立即 complete 流并补发终态帧；
    // 如果等 API 返回后再 abort，迟到的 finished 帧会把账本 STOPPED 覆盖成 SUCCESS。
    const live = liveStreamsRef.current.get(activeConversation.id);
    if (live && live.requestId === requestId) {
      markObservationReleased(live.controller);
      live.controller.abort();
      unbindLiveStream(activeConversation.id, live.controller);
    }
    const markStopTip = (tip: string) => {
      const chatList = activeConversation.chatList || [];
      const last = chatList[chatList.length - 1];
      if (last && last.requestId === requestId) {
        last.tip = tip;
        onConversationChange(activeConversation.id, {
          ...activeConversation,
          chatList: [...chatList],
          updatedAt: Date.now(),
        });
      }
    };
    markStopTip("正在停止…");
    try {
      const { agentRunApi } = await import("@/services/agentRun");
      await agentRunApi.stop({
        sessionId: activeConversation.sessionId,
        requestId,
      });
    } catch (error) {
      console.warn("stop run failed", error);
      markStopTip("停止请求失败，正在等待账本状态…");
      followActiveRun(requestId);
      return;
    }

    // 停止请求已被后端接受：直接用账本终态水合，不能等流传输层再猜一次。
    // 后端 stop 同步完成整棵树结算；回放里同时带有根状态、Agent tool_result
    // 的 cancelled 语义和子工具终态，三处投影因此可以同一帧收口。
    const settled = await applyTerminalRunReplay(
      activeConversation.id,
      requestId
    );
    if (!settled) {
      // 账本可见性有极短竞态时，继续观察同一 requestId；下一次 follow_idle
      // 仍会走 replay，而不会在这里伪写 SUCCESS/STOPPED。
      markStopTip("正在等待账本结算…");
      followActiveRun(requestId);
    }
  });

  const workspaceCaption = useMemo(() => {
    return resolveWorkspaceCaption(workspaceStreamTask, loading);
  }, [loading, workspaceStreamTask]);

  return {
    taskList,
    workspaceStreamTask,
    workspaceCaption,
    activeRunState,
    setActiveRunState,
    plan,
    showAction,
    changeActionStatus,
    loading,
    streamingThoughtMap,
    sendMessage,
    stopActiveRun,
    injectActiveRun,
    regenerateLastMessage,
    undoLastUserTurn,
  };
}
