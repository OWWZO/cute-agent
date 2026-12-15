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
import { normalizeEventData } from "@/utils/chat";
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
} from "@/services/agentConversation";
import { dispatchSessionRunWake } from "@/events/sessionEvents";
import { isContentlessRunChat } from "@/utils/conversationHistory";
import { pendingCommandRegistry } from "@/conversation/data/pendingCommandRegistry";
import { useConversationProjectionStore } from "@/conversation/data/conversationProjectionStore";
import { sessionInboxApi } from "@/services/sessionInbox";
import { resyncSessionConnection } from "@/conversation/data/sessionConnection";
import {
  isCanonicalStreamOnly,
  shouldOpenFollowStream,
} from "@/conversation/data/canonicalStreamMode";
import {
  emitSessionNotice,
  subscribeSessionNotice,
  type SessionNotice,
} from "@/conversation/data/sessionNoticeBus";
import {
  AgentQuerySubmitError,
  buildAgentSessionStreamUrl,
  submitAgentQuery,
} from "@/services/agentRun";
import {
  isAmbiguousSubmitStatus,
  isAgentGuidanceMode,
  isAgentHeldMode,
  shouldRetryInjectFailed,
  shouldRetryUnconfirmedSubmit,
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
import type { ActiveRunState } from "./chatView.types";
import {
  applyWaitingUserInputState,
  hasPendingAskUserQuestion,
  isChatItemFollowable,
  isChatItemRunning,
  isChatItemTerminal,
  isHitlYieldEvent,
  planSessionObservation,
  resolveLatestRunState,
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
  shouldMarkStreamGap,
} from "./stream/plans";
import {
  applyGuardError,
  applyStopAcceptedToChatList,
  claimTurnSettledRefresh,
  createConversationDraftController,
  createDraftConversation,
  isChatSettledByCanonical,
  planWakeFailedSnapshot,
  readContextUsage,
  replaceChatAtIndex,
  resolveLatestContextUsage,
  settleContextUsage,
  shouldOpenSessionControlStream,
} from "./stream/streamStateHelpers";

export {
  applyGuardError,
  applyStopAcceptedToChatList,
  claimTurnSettledRefresh,
  createConversationDraftController,
  createDraftConversation,
  isChatSettledByCanonical,
  planWakeFailedSnapshot,
  readContextUsage,
  replaceChatAtIndex,
  resolveLatestContextUsage,
  settleContextUsage,
  shouldOpenSessionControlStream,
};

export { isContentlessRunChat };

function isLlmRetryEvent(eventData?: MESSAGE.EventData | null): boolean {
  return eventData?.messageType === "llm_retry";
}

const SESSION_CONTROL_PACKAGES = new Set([
  "heartbeat",
  "follow_idle",
  "follow_pending",
  "background_task_settled",
  "run_wake",
  "run_wake_failed",
  "workspace_file",
  "session_title",
]);

const SESSION_CARD_PATCH_PACKAGES = new Set([
  "background_task_settled",
  "run_wake",
  "run_wake_failed",
]);

export function isSessionControlPackage(packageType?: string): boolean {
  return SESSION_CONTROL_PACKAGES.has(String(packageType || ""));
}

/** 只更新卡片/新 run 的会话帧；主 SSE 关闭后仍需要接收。 */
function isSessionCardPatchFrame(data: AgentAnswerEnvelope): boolean {
  return SESSION_CARD_PATCH_PACKAGES.has(String(data.packageType || ""));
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
  onWorkspaceFilesChanged?: (
    sessionId: string,
    files: CHAT.TFile[],
    paths?: string[]
  ) => void;
  /** 控制流重连/首次建立时强制与服务端 /files 对齐，补偿漏帧。 */
  onWorkspaceFilesSync?: (sessionId: string) => void;
  /** AI 生成或用户手动重命名后，服务端通过 notice 推送最新标题与来源。 */
  onSessionTitleChanged?: (
    sessionId: string,
    title: string,
    titleSource: import("@/services/agentConversation").SessionTitleSource
  ) => void;
  /**
   * canonical 行已经确认当前 run 终态。控制流可能还停在 follow 观察流上，
   * 这个信号用来收口 `loading`，避免终答之后又冒出一个“工作中”的幽灵轮。
   */
  canonicalRunSettled?: boolean;
  /** canonical 轮次终态；follow 退役后用它回写旧 chatList，避免下一轮被误判成注入。 */
  canonicalRunStatus?: CHAT.RunStatus;
  /** canonical 已收口轮次包含的 requestId，用于身份级防串轮。 */
  canonicalRequestIds?: readonly string[];
};

type UseConversationStreamResult = {
  activeRunState?: ActiveRunState;
  setActiveRunState: Dispatch<SetStateAction<ActiveRunState | undefined>>;
  loading: boolean;
  /** 新 run 投影到达前的本次提交文本；按 requestId 取，不能用上一轮 query 推导。 */
  pendingSubmitText: (requestId: string) => string;
  sendMessage: (inputInfo: CHAT.TInputInfo) => void;
  stopActiveRun: () => Promise<void>;
  /** 向进行中的 run 注入用户指导（不开新 SSE） */
  injectActiveRun: (text: string, clientMessageId?: string) => Promise<boolean | "new_run" | "held">;
  regenerateLastMessage: () => void;
};

const CONNECTION_LOST_HINT = "连接暂时断开，任务仍在后台执行";
const CONCURRENT_RUN_HINT =
  "已有任务在进行中，请等待完成或先停止后再试";
const HELD_MESSAGE_HINT = "消息已保留，发送新消息后继续";

function emitWorkspaceChangedNotice(
  rootSessionId: string,
  files: CHAT.TFile[]
): void {
  if (!rootSessionId) {
    return;
  }
  const paths = files
    .map((file) => file.relativePath || file.originFileName || "")
    .map((path) => path.trim())
    .filter(Boolean);
  emitSessionNotice(rootSessionId, {
    kind: "workspace.changed",
    payload: {
      kind: "workspace.changed",
      rootSessionId,
      ...(paths.length ? { paths } : {}),
    },
  });
}

type IngressRetry = {
  requestId: string;
  commandId: string;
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

/** 把 canonical 通知还原成旧 handler 认识的信封形状。 */
function noticeEnvelope(notice: SessionNotice): AgentAnswerEnvelope {
  return {
    status: "success",
    packageType:
      notice.kind === "background.wake"
        ? "run_wake"
        : notice.kind === "background.wake_failed"
          ? "run_wake_failed"
          : "background_task_settled",
    finished: false,
    errorMsg: "",
    resultMap: notice.payload,
  };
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
    onSessionTitleChanged,
    canonicalRunSettled = false,
    canonicalRunStatus,
    canonicalRequestIds,
  } = options;

  const [activeRunState, setActiveRunState] = useState<ActiveRunState>();
  const [loading, setLoading] = useState(false);
  const [pendingSubmissions, setPendingSubmissions] = useState<Record<string, string>>({});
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

  useEffect(() => {
    setPendingSubmissions((previous) => {
      const liveRequestIds = new Set(
        (conversation.chatList || [])
          .map((chat) => chat.requestId)
          .filter((requestId): requestId is string => Boolean(requestId))
      );
      const canonicalIds = new Set(canonicalRequestIds || []);
      let changed = false;
      const next: Record<string, string> = { ...previous };
      for (const requestId of Object.keys(next)) {
        if (!liveRequestIds.has(requestId) || canonicalIds.has(requestId)) {
          delete next[requestId];
          changed = true;
        }
      }
      return changed ? next : previous;
    });
  }, [canonicalRequestIds, conversation.chatList]);

  const pendingSubmitText = useMemoizedFn((requestId: string) => {
    return requestId ? pendingSubmissions[requestId] || "" : "";
  });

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
      if (workspaceEvent) {
        const rootSessionId =
          workspaceEvent.rootSessionId || conversation.sessionId;
        onWorkspaceFilesChanged?.(
          rootSessionId,
          workspaceEvent.files
        );
        emitWorkspaceChangedNotice(rootSessionId, workspaceEvent.files);
      }
      const contextUsage = settleContextUsage(
        currentChat.contextUsage,
        readContextUsage(eventData)
      );
      if (contextUsage !== currentChat.contextUsage) {
        return { ...currentChat, contextUsage };
      }
      return currentChat;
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
        normalizeEventData(data.resultMap?.eventData ?? data.resultMap)
      );
      if (workspaceEvent) {
        const rootSessionId =
          workspaceEvent.rootSessionId || fallbackSessionId;
        onWorkspaceFilesChanged?.(
          rootSessionId,
          workspaceEvent.files
        );
        emitWorkspaceChangedNotice(rootSessionId, workspaceEvent.files);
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

  const commitConversation = useMemoizedFn(
    (conversationId: string, nextConversation: CHAT.ConversationHistory) => {
      const stamped: CHAT.ConversationHistory = {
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
    if (isCanonicalStreamOnly()) {
      // canonical 通知已经覆盖工作区失效、后台唤醒与结算；
      // 再开一条 per-session 常驻流只会多占浏览器连接槽位。
      return;
    }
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
        streamMeta: { kind: "control", sessionId },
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
            const parentRequestId = String(
              (data.resultMap as Record<string, unknown> | undefined)
                ?.parentRequestId || ""
            );
            if (parentRequestId) {
              notifyTurnSettled(parentRequestId);
            }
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

  /**
   * 用账本回放给单个 run 做终态水合。
   *
   * <p>可见内容只由 canonical 行负责；这里只收口控制状态，避免再把
   * run replay 重新组装成第二套展示事实。</p>
   */
  const applyTerminalRunReplay = useMemoizedFn(
    async (conversationId: string, requestId: string): Promise<boolean> => {
      const replay = await requestRunReplay(requestId);
      const status = String(replay.status || "").toUpperCase();
      if (!["SUCCESS", "FAILED", "STOPPED", "TIMEOUT"].includes(status)) {
        return false;
      }
      const baseConversation =
        conversationSnapshotsRef.current.get(conversationId) ||
        conversationRef.current;
      const nextHistory: CHAT.ConversationHistory = {
        ...baseConversation,
        id: conversationId,
        chatList: (baseConversation.chatList || []).map((item) =>
          item.requestId === requestId
            ? {
                ...item,
                loading: false,
                tip: status === "FAILED" ? replay.errorMsg || "" : "",
                metrics: {
                  ...(item.metrics || {}),
                  status: status as CHAT.RunStatus,
                },
              }
            : item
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
      }
      return true;
    }
  );

  useEffect(() => {
    conversationSnapshotsRef.current.set(conversation.id, conversation);
  }, [conversation]);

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
    if (canonicalRunSettled) {
      setLoading(false);
    }
  }, [canonicalRunSettled]);

  /**
   * follow 退役后，旧 chatList 的终态必须由 canonical 收口。
   *
   * <p>不收敛会留下 `loading=true` / `RUNNING` 的旧壳，下一次发送会被
   * `isParentLoopLive` 误判成“父循环还活着”，把新消息当成指导注入。</p>
   */
  useEffect(() => {
    if (!isCanonicalStreamOnly() || !canonicalRunSettled) {
      return;
    }
    const snapshot =
      conversationSnapshotsRef.current.get(conversation.id) ||
      conversationRef.current;
    const chatList = snapshot.chatList || [];
    const last = chatList[chatList.length - 1];
    if (!last?.requestId) {
      return;
    }
    const requestId = last.requestId;
    const settledStatus: CHAT.RunStatus =
      canonicalRunStatus && canonicalRunStatus !== "RUNNING"
        ? canonicalRunStatus
        : "SUCCESS";
    const needsConverge =
      last.loading ||
      String(last.metrics?.status || "").toUpperCase() === "RUNNING";
    if (!needsConverge && activeRequestIdRef.current !== requestId) {
      // 历史已完成轮次不需要每次打开会话都回写一遍。
      return;
    }
    if (needsConverge) {
      commitConversation(conversation.id, {
        ...snapshot,
        chatList: chatList.map((item) =>
          item.requestId === requestId
            ? {
                ...item,
                loading: false,
                tip: "",
                metrics: { ...(item.metrics || {}), status: settledStatus },
              }
            : item
        ),
      });
    }
    clearActiveRun(requestId);
    const live = liveStreamsRef.current.get(conversation.id);
    if (live?.requestId === requestId) {
      markObservationReleased(live.controller);
      live.controller.abort();
      unbindLiveStream(conversation.id, live.controller);
    }
    if (conversationRef.current.id === conversation.id) {
      activeRequestIdRef.current = null;
      streamAbortControllerRef.current = null;
      setLoading(false);
    }
    notifyTurnSettled(requestId);
  }, [
    canonicalRunSettled,
    canonicalRunStatus,
    commitConversation,
    conversation.id,
    markObservationReleased,
    notifyTurnSettled,
    unbindLiveStream,
  ]);

  useEffect(() => {
    // 切会话只清理结算去重记录；同一会话内重复 finished 仍只刷新一次。
    if (conversationIdRef.current !== conversation.id) {
      turnSettledRefreshRef.current.clear();
      conversationIdRef.current = conversation.id;
    }
    // 切会话只保留当前这一条观察流；断线或仍在跑则先拆再 follow。
    setActiveRunState(undefined);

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
  }, [conversation.id]);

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
        canonicalOnly: isCanonicalStreamOnly(),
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
    };
  }, [clearFollowReconnectTimer, markObservationReleased]);

  /**
   * 历史 hydrate 出 RUNNING 后，续绑服务端仍在执行的 run（不重发 query）。
   * 与 sendMessage 共用同一套 canonical 行投影语义。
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

    if (isCanonicalStreamOnly()) {
      // canonical 行流是唯一实时来源：这里只恢复本地控制态，不再开 follow GET。
      if (conversationRef.current.id === conversationId) {
        activeRequestIdRef.current = requestId;
        if (seedChat.loading) {
          setLoading(true);
        }
        onPrepareStreamingWorkspace?.();
      }
      return;
    }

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
    // 账本快照提供已落库的过去，实时帧继续叠加；同 itemId 由行投影幂等去重。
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
      commitConversation,
      () => conversationSnapshotsRef.current.get(conversationId)
    );

    const syncRunningConversation = () => {
      draftController.commit(draftController.replaceLastItem({ ...currentChat }));
    };

    let pendingConversation: CHAT.ConversationHistory | null = null;
    let pendingFlushFrame: number | null = null;
    let lastConversationFlushAt = 0;
    const CONVERSATION_FLUSH_INTERVAL = 16;

    const flushNonChatUpdates = (force = false) => {
      if (!pendingConversation) {
        return;
      }
      const now = performance.now();
      const shouldFlushConversation =
        !!pendingConversation &&
        (force || now - lastConversationFlushAt >= CONVERSATION_FLUSH_INTERVAL);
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
        if (pendingConversation) {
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
        const replay = await requestRunReplay(requestId);
        const status = String(replay.status || "").toUpperCase();
        if (allowReconnect && planFollowIdleReplay(status) === "reconnect") {
          const reconnectContext = followReconnectContextsRef.current.get(requestId);
          currentChat = {
            ...currentChat,
            loading: true,
            tip: CONNECTION_LOST_HINT,
            metrics: {
              ...(currentChat.metrics || {}),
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
            ...draftController.getSnapshot(),
            id: conversationId,
            chatList: (draftController.getSnapshot().chatList || []).map((item) =>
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
        followReconnectSettleRef.current.delete(requestId);
        clearActiveRun(requestId);
        const settledStatus: CHAT.RunStatus =
          status === "WAITING_INPUT" ||
          status === "SUCCESS" ||
          status === "FAILED" ||
          status === "STOPPED" ||
          status === "TIMEOUT"
            ? (status as CHAT.RunStatus)
            : status === "RUNNING"
              ? "RUNNING"
              : "FAILED";
        currentChat = {
          ...currentChat,
          loading: false,
          tip:
            settledStatus === "WAITING_INPUT"
              ? WAITING_USER_HELP_HINT
              : settledStatus === "RUNNING"
                ? CONNECTION_LOST_HINT
                : settledStatus === "FAILED"
                  ? replay.errorMsg || ""
                  : "",
          metrics: {
            ...(currentChat.metrics || {}),
            status: settledStatus,
          },
        };
        const snapshot = draftController.getSnapshot();
        const nextList = (snapshot.chatList || []).map((item) =>
          item.requestId === requestId ? { ...currentChat } : item
        );
        commitConversation(conversationId, {
          ...snapshot,
          id: conversationId,
          chatList: nextList,
        });
        if (streamStillActive) {
          setLoading(false);
        }
        if (settledStatus !== "RUNNING") {
          notifyTurnSettled(requestId);
        }
      } catch (error) {
        console.warn("resync after follow_idle failed", error);
        markFollowEnded();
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
        const parentRequestId = String(
          (data.resultMap as Record<string, unknown> | undefined)?.parentRequestId
          || ""
        );
        if (parentRequestId) {
          notifyTurnSettled(parentRequestId);
        }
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

      const eventData = normalizeEventData(resultMap?.eventData ?? resultMap);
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
      currentChat = applyStreamEventData(eventData, currentChat);
      const isRootResult =
        eventData.messageType === "result";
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
      if (finished) {
        clearActiveRun(requestId);
        followReconnectContextsRef.current.delete(requestId);
        followReconnectAttemptsRef.current.delete(requestId);
        clearFollowReconnectTimer(requestId);
        unbindLiveStream(conversationId, abortController);
        notifyTurnSettled(requestId);
        if (isHitlYieldEvent(eventData)) {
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
      } else if (isLlmRetryEvent(eventData)) {
        // 重试提示由控制帧维护，保持原样。
      } else if (isHitlYieldEvent(eventData)) {
        currentChat = {
          ...currentChat,
          tip: WAITING_USER_HELP_HINT,
        };
      }
      draftController.replaceLastItem({ ...currentChat });
      pendingConversation = draftController.getSnapshot();
      scheduleNonChatFlush(finished);
    };

    querySSE(
      {
        method: "GET",
        body: null,
        lastEventId: initialEventSeq > 0 ? String(initialEventSeq) : undefined,
        signal: abortController.signal,
        retryOnError: false,
        streamMeta: { kind: "follow", sessionId },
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

  /**
   * canonical 通知的宿主消费点：旧常驻控制流退役后，后台唤醒、结算和
   * 工作区失效都由同一条 rows 流送进来，不能再靠第二条 SSE。
   */
  useEffect(() => {
    if (!isCanonicalStreamOnly()) {
      return;
    }
    const sessionId = conversation.sessionId;
    if (!sessionId) {
      return;
    }
    return subscribeSessionNotice(sessionId, (notice) => {
      if (notice.kind === "workspace.changed") {
        const rootSessionId = String(
          notice.payload.rootSessionId || sessionId
        );
        const paths = Array.isArray(notice.payload.paths)
          ? notice.payload.paths
              .map((path) => String(path || "").trim())
              .filter(Boolean)
          : [];
        onWorkspaceFilesChanged?.(rootSessionId, [], paths);
        return;
      }
      if (notice.kind === "session.title") {
        const title = String(notice.payload.title || "").trim();
        const titleSource = String(
          notice.payload.titleSource || "generated"
        ) as import("@/services/agentConversation").SessionTitleSource;
        if (title) {
          onSessionTitleChanged?.(sessionId, title, titleSource);
        }
        return;
      }
      if (notice.kind === "background.wake") {
        handleBackgroundRunWake(conversation.id, noticeEnvelope(notice));
        return;
      }
      if (notice.kind === "background.wake_failed") {
        handleBackgroundRunWakeFailed(conversation.id, noticeEnvelope(notice));
        return;
      }
      if (notice.kind === "background.settled") {
        const parentRequestId = String(notice.payload.parentRequestId || "");
        if (parentRequestId) {
          notifyTurnSettled(parentRequestId);
        }
      }
    });
  }, [
    conversation.id,
    conversation.sessionId,
    handleBackgroundRunWake,
    handleBackgroundRunWakeFailed,
    notifyTurnSettled,
    onWorkspaceFilesChanged,
    onSessionTitleChanged,
  ]);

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

    let currentChat: CHAT.ChatItem = {
      ...seedChat,
      requestId: resumeRequestId,
      loading: true,
      tip: "正在推进任务…",
      metrics: {
        ...(seedChat.metrics || {}),
        status: "RUNNING",
      },
    };

    const draftController = createConversationDraftController<CHAT.ChatItem>(
      conversationId,
      {
        ...baseConversation,
        sessionId,
      },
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
        const replay = await requestRunReplay(resumeRequestId);
        const status = String(replay.status || "").toUpperCase();
        if (resumeSettled) {
          return;
        }

        if (status === "WAITING_INPUT") {
          settleResumeReplay(
            draftController.getSnapshot(),
            currentChat,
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
          settleResumeReplay(
            draftController.getSnapshot(),
            currentChat,
            status as CHAT.RunStatus,
            failureTip
          );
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
        const parentRequestId = String(
          (data.resultMap as Record<string, unknown> | undefined)?.parentRequestId
          || ""
        );
        if (parentRequestId) {
          notifyTurnSettled(parentRequestId);
        }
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

      const eventData = normalizeEventData(resultMap?.eventData ?? resultMap);
      if (eventData) {
        currentChat = applyStreamEventData(eventData, currentChat);
        const isRootResult =
          eventData.messageType === "result";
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

      draftController.commit(draftController.replaceLastItem({ ...currentChat }));
    };

    /**
     * resume 的 ACK 可能丢失。resumeRequestId 本身就是账本身份：
     * 先按它确认服务端是否已经开了这一轮，再决定「继续观察」还是「恢复待决卡片」。
     * 0005（RUN_PENDING）是 run 行尚未创建的合法中间态，短窗口内重试。
     */
    const confirmResumeRunPersisted = async () => {
      for (let attempt = 0; attempt < 4; attempt += 1) {
        try {
          await requestRunReplay(resumeRequestId);
          return true;
        } catch (error) {
          if ((error as { code?: string } | null)?.code !== "0005") {
            return false;
          }
        }
        if (attempt < 3) {
          await new Promise((resolve) =>
            window.setTimeout(resolve, 350 * (attempt + 1))
          );
        }
      }
      return false;
    };

    void (async () => {
      try {
        await options.submit(resumeRequestId);
      } catch (error) {
        const concurrent =
          error instanceof AgentQuerySubmitError && error.concurrent;
        const messageText = error instanceof Error ? error.message : CONCURRENT_RUN_HINT;
        const ambiguous =
          !(error instanceof AgentQuerySubmitError) ||
          isAmbiguousSubmitStatus(error.status);
        if (ambiguous && (await confirmResumeRunPersisted())) {
          // 服务端已接受，只是 ACK 丢了：按成功路径继续订阅，不把卡片恢复成待决。
        } else {
          const streamStillActive = isActiveStream();
          clearActiveRun(resumeRequestId);
          followReconnectContextsRef.current.delete(resumeRequestId);
          clearFollowReconnectTimer(resumeRequestId);
          unbindLiveStream(conversationId, abortController);
          if (streamStillActive) {
            setLoading(false);
          }
          // 提交确实失败：把源 run 的待决卡片还回去，用户才能重试。
          draftController.commit(
            draftController.replaceLastItem(applyWaitingUserInputState(seedChat))
          );
          toast.warning(
            concurrent ? CONCURRENT_RUN_HINT : messageText || "请求未能建立，请稍后重试"
          );
          return;
        }
      }
      if (abortController.signal.aborted) {
        return;
      }
      if (!shouldOpenFollowStream()) {
        // canonical 行流接管 resume run 的展示；follow 不再建连。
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
          streamMeta: { kind: "follow", sessionId },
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
      errorLabel: "ask-user",
    });
  });

  const resumePlanApprovalRun = useMemoizedFn((detail: PlanApprovalResumeEventDetail) => {
    resumeHitlRun(detail, {
      submit: submitPlanApprovalResume,
      errorLabel: "plan-approval",
    });
  });

  const resumeDesktopControlRun = useMemoizedFn((detail: DesktopControlResumeEventDetail) => {
    resumeHitlRun(detail, {
      submit: submitDesktopControlResume,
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

  const settleOptimisticCommand = useMemoizedFn(
    (sessionId: string, commandId: string, accepted: boolean) => {
      if (accepted) {
        pendingCommandRegistry.resolveAccepted(sessionId, commandId);
      } else {
        pendingCommandRegistry.resolveRejected(sessionId, commandId);
      }
      useConversationProjectionStore
        .getState()
        .dropOptimisticCommand(commandId);
    }
  );

  const injectActiveRun = useMemoizedFn(async (text: string, clientMessageId?: string) => {
    const activeConversation = conversationRef.current;
    const requestId = resolveActiveRequestId(activeConversation.id);
    const trimmed = (text || "").trim();
    if (!requestId || !trimmed) {
      return false;
    }
    const idempotencyKey = clientMessageId || getUniqId();
    const commandId = getUniqId();
    const issuedAt = pendingCommandRegistry.add({
      commandId,
      requestId: idempotencyKey,
      sessionId: activeConversation.sessionId,
      text: trimmed,
    });
    useConversationProjectionStore.getState().addOptimisticCommand({
      commandId,
      requestId: idempotencyKey,
      sessionId: activeConversation.sessionId,
      text: trimmed,
      createdAt: issuedAt,
    });
    try {
      const { agentRunApi } = await import("@/services/agentRun");
      const data = await agentRunApi.inject({
        sessionId: activeConversation.sessionId,
        requestId,
        text: trimmed,
        clientMessageId: idempotencyKey,
      });
      if (data?.mode === "new_run") {
        settleOptimisticCommand(
          activeConversation.sessionId,
          commandId,
          false
        );
        return "new_run";
      }
      if (data?.held === true) {
        settleOptimisticCommand(
          activeConversation.sessionId,
          commandId,
          false
        );
        toast.warning(HELD_MESSAGE_HINT);
        return "held";
      }
      if (!data || data.accepted !== true) {
        settleOptimisticCommand(
          activeConversation.sessionId,
          commandId,
          false
        );
        console.warn("inject run rejected", data);
        const rejectedMessage =
          typeof data?.message === "string" && data.message.trim()
            ? data.message
            : "消息未被接受，请重试";
        toast.warning(rejectedMessage);
        return false;
      }
      settleOptimisticCommand(
        activeConversation.sessionId,
        commandId,
        true
      );
      return true;
    } catch (error) {
      settleOptimisticCommand(
        activeConversation.sessionId,
        commandId,
        false
      );
      console.warn("inject run failed", error);
      toast.error("消息注入失败，请重试");
      return false;
    }
  });

  const sendMessage = useMemoizedFn((
    inputInfo: CHAT.TInputInfo,
    injectRetryDepth = 0,
    ingressRetry?: IngressRetry,
    routingChoice?: "clear" | "keep"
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

    /*
     * 停止后队列里还留着 HELD 消息时，服务端返回 choice。
     * 这里只负责把选择权交给用户：清空后发送 / 保留并发送。
     */
    const routing =
      useConversationProjectionStore.getState().sessions[
        baseConversation.sessionId
      ]?.state?.inputRouting;
    if (routing?.mode === "choice" && !routingChoice) {
      const heldIds =
        useConversationProjectionStore
          .getState()
          .sessions[baseConversation.sessionId]?.state?.queue.items
          .filter((item) => item.state === "HELD")
          .map((item) => item.itemId) ?? [];
      toast("队列里还有已暂停的消息", {
        description: `共 ${routing.queueSize} 条。发送前请选择如何处理。`,
        duration: 15000,
        action: {
          label: "清空后发送",
          onClick: () => {
            void (async () => {
              try {
                for (const itemId of heldIds) {
                  const result = await sessionInboxApi.cancel(
                    baseConversation.sessionId,
                    itemId
                  );
                  if (result?.accepted === false) {
                    throw new Error(result.message || "清空队列失败");
                  }
                }
              } catch (error) {
                toast.error(
                  error instanceof Error ? error.message : "清空队列失败"
                );
                return;
              }
              sendMessage(inputInfo, injectRetryDepth, undefined, "clear");
            })();
          },
        },
        cancel: {
          label: "保留并发送",
          onClick: () => {
            void (async () => {
              try {
                const result = await sessionInboxApi.resume(
                  baseConversation.sessionId
                );
                if (result?.accepted === false) {
                  throw new Error(result.message || "恢复队列失败");
                }
              } catch (error) {
                toast.error(
                  error instanceof Error ? error.message : "恢复队列失败"
                );
                return;
              }
              sendMessage(inputInfo, injectRetryDepth, undefined, "keep");
            })();
          },
        },
      });
      return;
    }

    // 入站路由由服务端裁决：运行中提交同一接口，后端按 inputRouting 决定
    // guide / enqueue / new run。前端不再用 isParentLoopLive 预判 inject。
    skipInjectRef.current = false;

    const requestId = ingressRetry?.requestId || getUniqId();
    const commandId = ingressRetry?.commandId || getUniqId();
    const clientMessageId = requestId;
    setPendingSubmissions((previous) => ({
      ...previous,
      [requestId]: message,
    }));
    if (!ingressRetry) {
      if (
        pendingCommandRegistry.hasInflightText(
          baseConversation.sessionId,
          message
        )
      ) {
        // ACK 还没回来时不重复发同一条命令；刷新后由命令对账收口。
        return;
      }
      const issuedAt = pendingCommandRegistry.add({
        commandId,
        requestId,
        sessionId: baseConversation.sessionId,
        text: message,
      });
      useConversationProjectionStore.getState().addOptimisticCommand({
        commandId,
        requestId,
        sessionId: baseConversation.sessionId,
        text: message,
        createdAt: issuedAt,
      });
    }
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
        tip: "正在制定计划…",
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
      commitConversation,
      () => conversationSnapshotsRef.current.get(conversationId)
    );

    draftController.commit(initialConversation);
    setLoading(true);
    onPrepareStreamingWorkspace?.();

    const params = buildAgentStreamRequest({
      sessionId: baseConversation.sessionId,
      requestId,
      commandId,
      message,
      collaborationMode: isClusterMode ? "cluster" : "normal",
      agentKey: effectiveAgentKey,
      files: inputInfo.files,
      model: inputInfo.model,
      thinking: inputInfo.thinking,
      thinkingEffort: inputInfo.thinkingEffort,
      forcePlanMode: inputInfo.forcePlanMode,
    });
    let pendingConversation: CHAT.ConversationHistory | null = null;
    /** 上一条事件是否为 llm_retry；心跳据此保留重试提示，避免依赖文案匹配。 */
    let pendingFlushFrame: number | null = null;
    let lastConversationFlushAt = 0;
    const CONVERSATION_FLUSH_INTERVAL = 16;

    const flushNonChatUpdates = (force = false) => {
      if (!pendingConversation) {
        return;
      }

      const now = performance.now();
      const shouldFlushConversation =
        !!pendingConversation &&
        (force || now - lastConversationFlushAt >= CONVERSATION_FLUSH_INTERVAL);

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
        if (pendingConversation) {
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
        const parentRequestId = String(
          (data.resultMap as Record<string, unknown> | undefined)?.parentRequestId
          || ""
        );
        if (parentRequestId) {
          notifyTurnSettled(parentRequestId);
        }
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
        }
        draftController.commit(
          draftController.replaceLastItem({ ...currentChat })
        );
        return;
      }

      if (packageType === "heartbeat") {
        return;
      }

      const eventData = normalizeEventData(resultMap?.eventData ?? resultMap);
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

      currentChat = applyStreamEventData(eventData, currentChat);
      const isRootResult =
        eventData.messageType === "result";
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
      if (finished) {
        clearActiveRun(requestId);
        followReconnectContextsRef.current.delete(requestId);
        followReconnectAttemptsRef.current.delete(requestId);
        clearFollowReconnectTimer(requestId);
        unbindLiveStream(conversationId, abortController);
        notifyTurnSettled(requestId);
        if (isHitlYieldEvent(eventData)) {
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
      } else if (isLlmRetryEvent(eventData)) {
        followReconnectContextsRef.current.set(requestId, {
          conversationId,
          sessionId: baseConversation.sessionId,
          requestId,
          productType: baseConversation.productType,
          isClusterMode,
          seedChat: { ...currentChat },
        });
      } else if (isHitlYieldEvent(eventData)) {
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
      pendingConversation = draftController.getSnapshot();
      scheduleNonChatFlush(finished);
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
        const guidanceMode = isAgentGuidanceMode(submitted.mode)
          || isAgentHeldMode(submitted.mode);
        // 新会话首条消息前 rows 流鉴权必然失败；POST 成功后立刻重连，
        // 否则只能等退避重试，首个 token 会明显变慢。guidance/held 不新开 run，
        // 全量快照重连会用旧快照覆盖刚保留的乐观行；队列状态由 inbox 增量推送。
        if (!guidanceMode) {
          resyncSessionConnection(baseConversation.sessionId);
        }
        if (isAgentGuidanceMode(submitted.mode)) {
          settleOptimisticCommand(
            baseConversation.sessionId,
            commandId,
            true
          );
          rollbackBeforeStreamOpened();
          toast.success(
            submitted.mode === "queued" ? "已加入队列，等待 Agent 处理" : "已送达 Agent"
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
          settleOptimisticCommand(
            baseConversation.sessionId,
            commandId,
            false
          );
          rollbackBeforeStreamOpened();
          toast.warning(HELD_MESSAGE_HINT);
          return;
        }
        pendingCommandRegistry.resolveAccepted(
          baseConversation.sessionId,
          commandId
        );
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
            commandId,
            count: (ingressRetry?.count ?? 0) + 1,
          });
          return;
        }
        // ACK 丢失（网络错误 / 5xx）：复用同一个 requestId 有界重发。
        // 服务端按账本幂等，已接受的重发只会拿到 accepted，不会产生第二轮 run。
        if (
          shouldRetryUnconfirmedSubmit({
            status: submitError?.status,
            mode: submitError?.mode,
            retryCount: ingressRetry?.count ?? 0,
          })
        ) {
          rollbackBeforeStreamOpened();
          sendMessage(inputInfo, injectRetryDepth + 1, {
            requestId,
            commandId,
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
              settleOptimisticCommand(
                baseConversation.sessionId,
                commandId,
                false
              );
              // 旧 run 已结束：撤回乐观壳，有界重试一次正常提交。
              rollbackBeforeStreamOpened();
              skipInjectRef.current = true;
              sendMessage(inputInfo, injectRetryDepth + 1);
              return;
            }
            if (data?.held === true) {
              settleOptimisticCommand(
                baseConversation.sessionId,
                commandId,
                false
              );
              rollbackBeforeStreamOpened();
              toast.warning(HELD_MESSAGE_HINT);
              return;
            }
            if (data && data.accepted === true) {
              settleOptimisticCommand(
                baseConversation.sessionId,
                commandId,
                true
              );
              rollbackBeforeStreamOpened();
              toast.success("已加入队列，等待 Agent 处理");
              return;
            }
            settleOptimisticCommand(
              baseConversation.sessionId,
              commandId,
              false
            );
          } catch (injectError) {
            settleOptimisticCommand(
              baseConversation.sessionId,
              commandId,
              false
            );
            console.warn("concurrent run inject fallback failed", injectError);
          }
          rollbackBeforeStreamOpened();
          toast.warning(messageText || CONCURRENT_RUN_HINT);
          return;
        }
        if (concurrent) {
          settleOptimisticCommand(
            baseConversation.sessionId,
            commandId,
            false
          );
          toast.warning(messageText || CONCURRENT_RUN_HINT);
        } else {
          settleOptimisticCommand(
            baseConversation.sessionId,
            commandId,
            false
          );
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
      if (shouldOpenFollowStream()) {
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
            streamMeta: { kind: "follow", sessionId: baseConversation.sessionId },
          },
          buildAgentSessionStreamUrl({
            sessionId: baseConversation.sessionId,
            lastEventSeq: readSessionCursor(baseConversation.sessionId),
          })
        );
      }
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
    /**
     * 停止请求一旦被接受，先按“已停止”收掉本地的 busy 态。
     * 账本回放随后会校正真正终态；不能因为行投影/回放失败，把停止按钮永久留在界面上。
     */
    const markStopAccepted = () => {
      const snapshot =
        conversationSnapshotsRef.current.get(activeConversation.id) ||
        conversationRef.current;
      const chatList = applyStopAcceptedToChatList(
        snapshot.chatList || [],
        requestId
      );
      if (chatList) {
        commitConversation(activeConversation.id, {
          ...snapshot,
          chatList,
        });
      }
      setLoading(false);
    };
    markStopTip("正在停止…");
    try {
      const { agentRunApi } = await import("@/services/agentRun");
      const stopResult = await agentRunApi.stop({
        sessionId: activeConversation.sessionId,
        requestId,
      });
      if (stopResult?.stopped === false) {
        markStopTip(
          String(stopResult.message || "停止请求未被接受，正在等待账本状态…")
        );
        followActiveRun(requestId);
        return;
      }
      useConversationProjectionStore
        .getState()
        .markOptimisticInterrupted(activeConversation.sessionId, requestId);
    } catch (error) {
      console.warn("stop run failed", error);
      markStopTip("停止请求失败，正在等待账本状态…");
      followActiveRun(requestId);
      return;
    }

    markStopAccepted();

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

  return {
    activeRunState,
    setActiveRunState,
    loading,
    pendingSubmitText,
    sendMessage,
    stopActiveRun,
    injectActiveRun,
    regenerateLastMessage,
  };
}
