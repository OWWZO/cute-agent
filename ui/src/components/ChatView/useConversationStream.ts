import { useEffect, useRef, useState } from "react";
import type { Dispatch, SetStateAction } from "react";
import { useMemoizedFn } from "ahooks";
import { toast } from "sonner";
import { getUniqId } from "@/utils";
import { buildAgentStreamRequest } from "@/utils/agentRequest";
import { parseAssetPlaceholders } from "@/components/GeneralInput/assetTokens";
import {
  clearActiveRun,
  saveActiveRun,
} from "@/utils/activeRunStorage";
import { applySettledRunStatus } from "@/utils/runStatus";
import type { AgentAnswerEnvelope } from "@/utils/sseParsers";
import { conversationProjectionApi } from "@/services/conversationProjection";
import { dispatchSessionRunWake } from "@/events/sessionEvents";
import { pendingCommandRegistry } from "@/conversation/data/pendingCommandRegistry";
import { useConversationProjectionStore } from "@/conversation/data/conversationProjectionStore";
import { sessionInboxApi } from "@/services/sessionInbox";
import { resyncSessionConnection } from "@/conversation/data/sessionConnection";
import { normalizeConversationSnapshot } from "@/conversation/protocol/snapshot";
import { type ConversationRowStatus } from "@/conversation/protocol/rows";
import {
  subscribeSessionNotice,
  type SessionNotice,
} from "@/conversation/data/sessionNoticeBus";
import {
  AgentQuerySubmitError,
  submitAgentQuery,
} from "@/services/agentRun";
import {
  ackStatusOf,
  isSettledAckStatus,
  type AgentCommandAckStatus,
} from "@/services/agentIngressProtocol";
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
const TURN_SETTLED_REFRESH_MAX = 128;

function claimTurnSettledRefresh(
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

const SESSION_CONTROL_PACKAGES = new Set([
  "heartbeat",
  "follow_idle",
  "follow_pending",
  "background_task_settled",
  "run_wake",
  "run_wake_failed",
  "session_title",
]);

export function isSessionControlPackage(packageType?: string): boolean {
  return SESSION_CONTROL_PACKAGES.has(String(packageType || ""));
}

type UseConversationStreamOptions = {
  conversation: CHAT.ConversationHistory;
  readOnly?: boolean;
  onConversationChange: (
    conversationId: string,
    nextConversation: CHAT.ConversationHistory
  ) => void;
  onPrepareStreamingWorkspace?: () => void;
  onTurnSettled?: () => void;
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
  /** canonical 轮次终态；用于收口 loading 与本地 active run。 */
  canonicalRunStatus?: CHAT.RunStatus;
  /**
   * 消息没发出去（held/失败）时把原文交回输入框，别让用户重打。
   * 调用方决定直接回填还是给恢复按钮（已有草稿时不能覆盖）。
   */
  onRestoreDraft?: (text: string, reason: string) => void;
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
  /** 已点停止、终态还没落定：停止按钮禁用并显示「停止中…」。 */
  stopping: boolean;
  /** 向进行中的 run 注入用户指导（不开新 SSE） */
  injectActiveRun: (text: string, clientMessageId?: string) => Promise<boolean | "new_run" | "held">;
  /**
   * 停止后队列还有 HELD 消息、发送前要用户拍板时的常驻选择状态。
   * 不用瞬时 toast：过期就丢输入、破坏性清空也不该挤在 toast 里。
   */
  pendingRoutingChoice: {
    queueSize: number;
    messagePreview: string;
  } | null;
  resolveRoutingChoice: (action: "clear" | "keep" | "cancel") => void;
};

const CONCURRENT_RUN_HINT =
  "已有任务在进行中，请等待完成或先停止后再试";
const HELD_MESSAGE_HINT = "消息已保留，发送新消息后继续";

type IngressRetry = {
  requestId: string;
  commandId: string;
  count: number;
};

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
    onConversationChange,
    onPrepareStreamingWorkspace,
    onTurnSettled,
    onSessionTitleChanged,
    canonicalRunSettled = false,
    canonicalRunStatus,
    onRestoreDraft,
    canonicalRequestIds,
  } = options;

  const [activeRunState, setActiveRunState] = useState<ActiveRunState>();
  const [loading, setLoading] = useState(false);
  const [stopping, setStopping] = useState(false);
  const stoppingRef = useRef(false);
  const stoppingTimerRef = useRef<number | undefined>(undefined);
  const [pendingSubmissions, setPendingSubmissions] = useState<Record<string, string>>({});
  const [pendingRoutingChoice, setPendingRoutingChoice] = useState<{
    inputInfo: CHAT.TInputInfo;
    heldIds: string[];
    queueSize: number;
    sessionId: string;
  } | null>(null);
  /** 首条消息被服务端接受后自增，触发常驻控制流重新评估建连时机。 */
  const conversationIdRef = useRef(conversation.id);
  const conversationRef = useRef(conversation);
  const activeRequestIdRef = useRef<string | null>(null);
  /** 各会话最新快照，供命令层与后台事件写回历史状态。 */
  const conversationSnapshotsRef = useRef<Map<string, CHAT.ConversationHistory>>(
    new Map()
  );
  const runStatusRequestsRef = useRef<Map<string, Promise<ConversationRowStatus | null>>>(
    new Map()
  );
  const skipInjectRef = useRef(false);
  const turnSettledRefreshRef = useRef(new Set<string>());

  useEffect(() => {
    setPendingSubmissions((previous) => {
      const canonicalIds = new Set(canonicalRequestIds || []);
      let changed = false;
      const next: Record<string, string> = { ...previous };
      for (const requestId of Object.keys(next)) {
        if (canonicalIds.has(requestId)) {
          delete next[requestId];
          changed = true;
        }
      }
      return changed ? next : previous;
    });
  }, [canonicalRequestIds]);

  const pendingSubmitText = useMemoizedFn((requestId: string) => {
    return requestId ? pendingSubmissions[requestId] || "" : "";
  });

  const notifyTurnSettled = useMemoizedFn((requestId: string): boolean => {
    if (claimTurnSettledRefresh(requestId, turnSettledRefreshRef.current)) {
      onTurnSettled?.();
      return true;
    }
    return false;
  });

  /**
   * 读一轮的账本终态。
   *
   * <p>只读 canonical 快照里的行状态，不再走 run 级 replay 端点；
   * 展示内容仍只由 canonical 行负责。</p>
   */
  const requestRunStatus = useMemoizedFn(
    (sessionId: string, requestId: string): Promise<ConversationRowStatus | null> => {
      if (!sessionId || !requestId) {
        return Promise.resolve(null);
      }
      const key = `${sessionId}:${requestId}`;
      const inFlight = runStatusRequestsRef.current.get(key);
      if (inFlight) {
        return inFlight;
      }

      const request = conversationProjectionApi
        .getSnapshot(sessionId, 8, "summary")
        .then((raw) => {
          const snapshot = normalizeConversationSnapshot(raw);
          if (!snapshot) {
            return null;
          }
          const turn = snapshot.rows.find(
            (candidate) =>
              candidate.kind === "turnHeader" &&
              (candidate.payload.runIds ?? []).includes(requestId)
          );
          if (!turn || turn.kind !== "turnHeader") {
            return null;
          }
          return turn.payload.state ?? turn.payload.status ?? turn.status;
        })
        .finally(() => {
          runStatusRequestsRef.current.delete(key);
        });
      runStatusRequestsRef.current.set(key, request);
      return request;
    }
  );

  /**
   * 用账本回放给单个 run 做终态水合。
   *
   * <p>可见内容只由 canonical 行负责；这里只收口控制状态，避免再把
   * run replay 重新组装成第二套展示事实。</p>
   */
  const applyTerminalRunStatus = useMemoizedFn(
    async (
      conversationId: string,
      sessionId: string,
      requestId: string
    ): Promise<boolean> => {
      const status = await requestRunStatus(sessionId, requestId);
      if (!status || !["COMPLETED", "FAILED", "CANCELLED"].includes(status)) {
        return false;
      }
      clearActiveRun(requestId);
      if (
        conversationRef.current.id === conversationId &&
        activeRequestIdRef.current === requestId
      ) {
        activeRequestIdRef.current = null;
      }

      if (conversationRef.current.id === conversationId) {
        setLoading(false);
      }
      notifyTurnSettled(requestId);
      return true;
    }
  );

  useEffect(() => {
    conversationSnapshotsRef.current.set(conversation.id, conversation);
  }, [conversation]);

  useEffect(() => {
    conversationRef.current = conversation;
  }, [conversation]);

  useEffect(() => {
    if (canonicalRunSettled) {
      setLoading(false);
      stoppingRef.current = false;
      setStopping(false);
      if (stoppingTimerRef.current !== undefined) {
        window.clearTimeout(stoppingTimerRef.current);
        stoppingTimerRef.current = undefined;
      }
    }
  }, [canonicalRunSettled]);

  useEffect(() => {
    if (canonicalRunStatus === "RUNNING") {
      setLoading(true);
    }
  }, [canonicalRunStatus]);

  useEffect(() => {
    if (!canonicalRunSettled) {
      return;
    }
    // 终态身份：优先本页发送时记下的 activeRequestId；刷新恢复 / 后台唤醒
    // 没有发送动作，ref 为空，此时用 canonical 最后一轮的 requestIds 兜底，
    // 否则 onTurnSettled（工作区清单同步 + 侧栏刷新）永远不触发。
    const activeRequestId = activeRequestIdRef.current;
    const settledRequestIds = (canonicalRequestIds ?? []).filter(Boolean);
    if (settledRequestIds.length === 0) {
      // 没有 canonical 身份就无法去重认领；此时若刚发出新一轮，误认领
      // 会把新轮的 loading / ref 一起收掉。侧栏与图片另有兜底链。
      return;
    }
    const notifyRequestId =
      activeRequestId && settledRequestIds.includes(activeRequestId)
        ? activeRequestId
        : settledRequestIds[0];
    // 去重即闸门：同一轮终态只收口一次。canonicalRequestIds 数组身份随
    // 投影更新变化，effect 会重跑；已认领的轮次直接跳过，避免把刚发出
    // 的下一轮 loading 误关。
    if (!notifyTurnSettled(notifyRequestId)) {
      return;
    }
    for (const requestId of settledRequestIds) {
      clearActiveRun(requestId);
    }
    clearActiveRun(notifyRequestId);
    if (conversationRef.current.id === conversation.id) {
      const settledConversation = applySettledRunStatus(
        conversationRef.current,
        canonicalRunStatus
      );
      if (settledConversation !== conversationRef.current) {
        onConversationChange(conversation.id, settledConversation);
      }
      if (
        activeRequestIdRef.current === notifyRequestId ||
        settledRequestIds.includes(activeRequestIdRef.current ?? "")
      ) {
        activeRequestIdRef.current = null;
      }
      setLoading(false);
    }
  }, [
    canonicalRequestIds,
    canonicalRunSettled,
    canonicalRunStatus,
    conversation.id,
    notifyTurnSettled,
    onConversationChange,
  ]);

  useEffect(() => {
    // 切会话只清理结算去重记录；同一会话内重复 finished 仍只刷新一次。
    if (conversationIdRef.current !== conversation.id) {
      turnSettledRefreshRef.current.clear();
      conversationIdRef.current = conversation.id;
    }
    setActiveRunState(undefined);
    activeRequestIdRef.current = null;
    setLoading(false);
    stoppingRef.current = false;
    setStopping(false);
  }, [conversation.id]);

  /**
   * 历史 hydrate 出 RUNNING 后，续绑服务端仍在执行的 run（不重发 query）。
   * 与 sendMessage 共用同一套 canonical 行投影语义。
   * reconnectContext 用于后台会话断流后续绑（不依赖前台 conversationRef）。
   */
  /** 后台任务唤醒：后端已派发新 run，重新同步 canonical 行并通知观察者。 */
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
      const sourceRunId = String(
        resultMap.sourceRunId
        || resultMap.parentRequestId
        || resultMap.previousRequestId
        || ""
      );
      const triggerSource = String(resultMap.triggerSource || "background_task");
      const wakeQuery = String(resultMap.query || "");
      const sessionId = String(resultMap.sessionId || snapshot.sessionId || "");
      if (conversationRef.current.id === conversationId) {
        // 后台唤醒的新 run 同样要能停止 / 注入 / 终态收口；不在当前视图时
        // 不抢 ref，靠 canonical 兜底（resolveActiveRequestId / 终态 effect）。
        activeRequestIdRef.current = requestId;
        onPrepareStreamingWorkspace?.();
      }
      if (sessionId) {
        resyncSessionConnection(sessionId);
        dispatchSessionRunWake({
          sessionId,
          requestId,
          sourceRunId,
          triggerSource,
          query: wakeQuery,
        });
      }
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
      const sessionId = String(
        resultMap.sessionId || conversationRef.current.sessionId || ""
      );
      if (sessionId) {
        resyncSessionConnection(sessionId);
      }
      if (conversationRef.current.id === conversationId) {
        if (activeRequestIdRef.current === requestId) {
          activeRequestIdRef.current = null;
        }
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
    const sessionId = conversation.sessionId;
    if (!sessionId) {
      return;
    }
    return subscribeSessionNotice(sessionId, (notice) => {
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
    onSessionTitleChanged,
  ]);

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
    saveActiveRun(sessionId, resumeRequestId);
    activeRequestIdRef.current = resumeRequestId;
    setLoading(true);
    onPrepareStreamingWorkspace?.();

    const isActiveStream = () =>
      conversationRef.current.id === conversationId &&
      activeRequestIdRef.current === resumeRequestId;

    /**
     * resume 的 ACK 可能丢失。resumeRequestId 本身就是账本身份：
     * 先确认 canonical 快照里是否已经有这一轮，再决定「继续观察」
     * 还是「恢复待决卡片」。run 行落库有短暂延迟，短窗口内重试。
     */
    const confirmResumeRunPersisted = async () => {
      for (let attempt = 0; attempt < 4; attempt += 1) {
        try {
          if (await requestRunStatus(sessionId, resumeRequestId)) {
            return true;
          }
        } catch {
          return false;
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
          if (activeRequestIdRef.current === resumeRequestId) {
            activeRequestIdRef.current = null;
          }
          if (streamStillActive) {
            setLoading(false);
          }
          resyncSessionConnection(sessionId);
          toast.warning(
            concurrent ? CONCURRENT_RUN_HINT : messageText || "请求未能建立，请稍后重试"
          );
          return;
        }
      }
      resyncSessionConnection(sessionId);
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

  const resolveActiveRequestId = useMemoizedFn(() => {
    if (activeRequestIdRef.current) {
      return activeRequestIdRef.current;
    }
    // 刷新恢复 / 后台唤醒没有发送动作，ref 为空；canonical 最后一轮仍在
    // RUNNING 时，它的根 requestId 就是可停止 / 可注入的活跃 run。
    if (canonicalRunStatus === "RUNNING") {
      return canonicalRequestIds?.find(Boolean) ?? null;
    }
    return null;
  });

  const settleOptimisticCommand = useMemoizedFn(
    (
      sessionId: string,
      commandId: string,
      accepted: boolean,
      ackStatus?: AgentCommandAckStatus | null
    ) => {
      // duplicate/noop/stale 是已终局语义：按已接受回收，不当失败重试。
      // held/new_run 等需要恢复草稿的分支不传 ackStatus，保持原回收方式。
      if (accepted || isSettledAckStatus(ackStatus)) {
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
    const requestId = resolveActiveRequestId();
    const trimmed = (text || "").trim();
    if (!requestId || !trimmed) {
      return false;
    }
    if (parseAssetPlaceholders(trimmed).length > 0) {
      toast.warning("任务进行中暂不支持发送附件，请等待本轮结束后发送");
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
      const injectAckStatus = ackStatusOf(data);
      if (
        injectAckStatus === "duplicate" ||
        injectAckStatus === "noop" ||
        injectAckStatus === "stale"
      ) {
        // 重复注入或目标已换轮/已决议：回收乐观命令，不报错不重试。
        settleOptimisticCommand(
          activeConversation.sessionId,
          commandId,
          true,
          injectAckStatus
        );
        return true;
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
      // 常驻选择条（ChatView 渲染）：消息先扣在这里，用户不选就一直等，
      // 不会像 15 秒 toast 那样过期丢输入。
      setPendingRoutingChoice({
        inputInfo,
        heldIds,
        queueSize: routing.queueSize,
        sessionId: baseConversation.sessionId,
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
      const inflight = pendingCommandRegistry.findInflightText(
        baseConversation.sessionId,
        message
      );
      if (inflight) {
        // ACK 还没回来时不重复发同一条命令；但必须让用户看见为什么没发出去。
        // 旧实现静默 return，界面留一条 pending、用户以为卡死。
        setPendingSubmissions((previous) => {
          const next = { ...previous };
          delete next[requestId];
          return next;
        });
        toast.warning("上一条相同内容还在发送中，请稍候或修改后再发");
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
    saveActiveRun(baseConversation.sessionId, requestId);
    if (conversationRef.current.id === conversationId) {
      // 终态回调 / 停止 / 注入都靠这个 ref 认领本轮；此前从未赋值，
      // 三条链路恒空转（生图裂图、侧栏蓝点不消失、停止无效）。
      activeRequestIdRef.current = requestId;
    }
    const isActiveStream = () =>
      conversationRef.current.id === conversationId &&
      activeRequestIdRef.current === requestId;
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
    /**
     * 409 兜底改成指导后，撤回本地乐观壳：注入内容不进入时间线（与本地 inject 一致）。
     */
    const rollbackBeforeStreamOpened = () => {
      const streamStillActive = isActiveStream();
      clearActiveRun(requestId);
      if (activeRequestIdRef.current === requestId) {
        activeRequestIdRef.current = null;
      }
      if (streamStillActive) {
        setLoading(false);
      }
    };

    const failBeforeStreamOpened = () => {
      const streamStillActive = isActiveStream();
      clearActiveRun(requestId);
      if (activeRequestIdRef.current === requestId) {
        activeRequestIdRef.current = null;
      }
      if (streamStillActive) {
        setLoading(false);
      }
    };

    void (async () => {
      try {
        const submitted = await submitAgentQuery(params);
        const submittedAckStatus = ackStatusOf(submitted);
        if (submittedAckStatus === "noop" || submittedAckStatus === "stale") {
          // 目标已决议或已换轮：回收乐观命令并对齐 canonical，不重试不恢复草稿。
          settleOptimisticCommand(
            baseConversation.sessionId,
            commandId,
            true,
            submittedAckStatus
          );
          rollbackBeforeStreamOpened();
          resyncSessionConnection(baseConversation.sessionId);
          return;
        }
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
          resyncSessionConnection(baseConversation.sessionId);
          return;
        }
        if (isAgentHeldMode(submitted.mode)) {
          settleOptimisticCommand(
            baseConversation.sessionId,
            commandId,
            false
          );
          rollbackBeforeStreamOpened();
          onRestoreDraft?.(message, HELD_MESSAGE_HINT);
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
          !inputInfo.files?.length &&
          parseAssetPlaceholders(message).length === 0 &&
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
              onRestoreDraft?.(message, HELD_MESSAGE_HINT);
              return;
            }
            const fallbackAckStatus = ackStatusOf(data);
            if (
              fallbackAckStatus === "duplicate" ||
              fallbackAckStatus === "noop" ||
              fallbackAckStatus === "stale"
            ) {
              settleOptimisticCommand(
                baseConversation.sessionId,
                commandId,
                true,
                fallbackAckStatus
              );
              rollbackBeforeStreamOpened();
              resyncSessionConnection(baseConversation.sessionId);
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
          onRestoreDraft?.(message, messageText || CONCURRENT_RUN_HINT);
          return;
        }
        settleOptimisticCommand(
          baseConversation.sessionId,
          commandId,
          false
        );
        onRestoreDraft?.(
          message,
          concurrent
            ? messageText || CONCURRENT_RUN_HINT
            : "消息发送失败，已恢复到输入框"
        );
        failBeforeStreamOpened();
        return;
      }
      // POST 已确认：run 行已落库，canonical 行流接管展示。
    })();
  });

  const stopActiveRun = useMemoizedFn(async () => {
    const activeConversation = conversationRef.current;
    const requestId = resolveActiveRequestId();
    if (!requestId || stoppingRef.current) {
      return;
    }
    stoppingRef.current = true;
    setStopping(true);
    // 终态迟迟不落定就明说未生效并恢复按钮，不能让「停止中…」永久挂着，
    // 也不能假装已经停了。
    if (stoppingTimerRef.current !== undefined) {
      window.clearTimeout(stoppingTimerRef.current);
    }
    stoppingTimerRef.current = window.setTimeout(() => {
      stoppingTimerRef.current = undefined;
      if (!stoppingRef.current) {
        return;
      }
      stoppingRef.current = false;
      setStopping(false);
      toast.warning("停止未生效，任务可能仍在运行，可再次点击停止");
      resyncSessionConnection(activeConversation.sessionId);
    }, 12_000);
    const clearStopping = () => {
      stoppingRef.current = false;
      setStopping(false);
      if (stoppingTimerRef.current !== undefined) {
        window.clearTimeout(stoppingTimerRef.current);
        stoppingTimerRef.current = undefined;
      }
    };
    // 停止异常/未生效时不能只 resync 就走：账本可能已经终态（stream failed
    // 后停止、或停止其实已生效但响应丢了），拉一次 canonical 快照收口；
    // 快照仍 RUNNING 才 resync 等实时流，不伪造终态。
    const settleFromSnapshotOrResync = async (): Promise<boolean> => {
      try {
        const settled = await applyTerminalRunStatus(
          activeConversation.id,
          activeConversation.sessionId,
          requestId
        );
        if (settled) {
          return true;
        }
      } catch (snapshotError) {
        console.warn("stop snapshot settle failed", snapshotError);
      }
      resyncSessionConnection(activeConversation.sessionId);
      return false;
    };
    try {
      const { agentRunApi } = await import("@/services/agentRun");
      const stopResult = await agentRunApi.stop({
        sessionId: activeConversation.sessionId,
        requestId,
        // 点击时看到的前台执行编号：迟到 stop 不得误杀新一轮。
        expectedForegroundRequestId: requestId,
      });
      if (stopResult?.status === "stale") {
        // 该轮已结束且新一轮在跑：什么都没停，只对齐 canonical，不报失败。
        clearStopping();
        resyncSessionConnection(activeConversation.sessionId);
        toast.info("该轮已结束，未停止当前执行");
        return;
      }
      if (stopResult?.status === "noop" && stopResult?.stopped === false) {
        clearStopping();
        await settleFromSnapshotOrResync();
        return;
      }
      if (stopResult?.stopped === false) {
        const settledFromSnapshot = await settleFromSnapshotOrResync();
        if (settledFromSnapshot) {
          clearStopping();
          return;
        }
        if (stoppingRef.current) {
          clearStopping();
          toast.warning("停止未生效，任务可能仍在运行，可再次点击停止");
        }
        return;
      }
      useConversationProjectionStore
        .getState()
        .markOptimisticInterrupted(activeConversation.sessionId, requestId);
    } catch (error) {
      console.warn("stop run failed", error);
      const settledFromSnapshot = await settleFromSnapshotOrResync();
      if (settledFromSnapshot) {
        clearStopping();
        return;
      }
      if (stoppingRef.current) {
        clearStopping();
        toast.warning("停止请求失败，任务可能仍在运行，可再次点击停止");
      }
      return;
    }
    setLoading(false);

    // 停止请求已被后端接受：直接用 canonical 快照里的根 run 终态水合，
    // 不能等流传输层再猜一次。
    const settled = await applyTerminalRunStatus(
      activeConversation.id,
      activeConversation.sessionId,
      requestId
    );
    if (settled) {
      clearStopping();
    } else {
      // 已接受停止但终态还没落账：保持「停止中…」等 canonical 收口，
      // 超时由上面的定时器明说未生效。
      resyncSessionConnection(activeConversation.sessionId);
    }
  });

  const resolveRoutingChoice = useMemoizedFn(
    (action: "clear" | "keep" | "cancel") => {
      const choice = pendingRoutingChoice;
      if (!choice) {
        return;
      }
      setPendingRoutingChoice(null);
      if (action === "cancel") {
        onRestoreDraft?.(choice.inputInfo.message, "已取消发送，消息已恢复到输入框");
        return;
      }
      void (async () => {
        try {
          if (action === "clear") {
            for (const itemId of choice.heldIds) {
              const result = await sessionInboxApi.cancel(
                choice.sessionId,
                itemId
              );
              if (result?.accepted === false) {
                throw new Error(result.message || "清空队列失败");
              }
            }
          } else {
            const result = await sessionInboxApi.resume(choice.sessionId);
            if (result?.accepted === false) {
              throw new Error(result.message || "恢复队列失败");
            }
          }
        } catch (error) {
          onRestoreDraft?.(
            choice.inputInfo.message,
            error instanceof Error ? error.message : "处理队列失败，消息已恢复到输入框"
          );
          return;
        }
        sendMessage(choice.inputInfo, 0, undefined, action);
      })();
    }
  );

  return {
    activeRunState,
    setActiveRunState,
    loading,
    pendingSubmitText,
    sendMessage,
    stopActiveRun,
    stopping,
    injectActiveRun,
    pendingRoutingChoice: pendingRoutingChoice
      ? {
          queueSize: pendingRoutingChoice.queueSize,
          messagePreview: pendingRoutingChoice.inputInfo.message,
        }
      : null,
    resolveRoutingChoice,
  };
}
