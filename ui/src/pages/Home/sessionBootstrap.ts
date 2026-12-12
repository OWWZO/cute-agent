import type {
  ConversationHistoryPage,
  ConversationRunReplay,
  ConversationSessionItem,
} from "@/services/agentConversation";
import {
  collectPendingReplayIds,
} from "@/lib/turnGroups";
import {
  hydrateConversationFromSummaryPage,
  mergeRunReplayIntoConversation,
} from "@/utils/conversationHistory";

export type SessionRestoreReason = "reload" | "cold_start";

/**
 * 会话是否已经落库。
 *
 * 首轮消息的写入顺序是“先建 session 行，再建 run 行”，因此 `runs=[]`
 * 只代表首轮还没可见，不代表会话不存在。恢复判定只看 sessionId。
 */
export function isRestorableSessionDetail(
  detail: ConversationHistoryPage | null | undefined
): detail is ConversationHistoryPage {
  return Boolean(detail?.sessionId?.trim());
}

/**
 * 刷新恢复的是“用户上次正在看的会话”，不是“仍在运行的会话”。
 *
 * 已完成 / 失败 / 停止 / 等待输入都允许恢复；只有冷启动不恢复，
 * 否则新开应用会直接跳进上一次旧会话。
 */
export function resolveInitialSessionId(params: {
  recentSessions: ConversationSessionItem[];
  storedSessionId?: string | null;
  restoreReason?: SessionRestoreReason;
}) {
  if (params.restoreReason === "cold_start") {
    return null;
  }
  const storedSessionId = params.storedSessionId?.trim();
  if (!storedSessionId) {
    return null;
  }
  const storedSession = params.recentSessions.find(
    (session) => session.sessionId === storedSessionId
  );
  return storedSession?.sessionId || null;
}

export async function resolveInitialSession(params: {
  recentSessions: ConversationSessionItem[];
  storedSessionId?: string | null;
  allowRemoteLookup?: boolean;
  restoreReason?: SessionRestoreReason;
  loadSessionDetail: (
    sessionId: string
  ) => Promise<ConversationHistoryPage | null>;
}): Promise<{
  sessionId: string | null;
  detail: ConversationHistoryPage | null;
}> {
  if (params.restoreReason === "cold_start") {
    return {
      sessionId: null,
      detail: null,
    };
  }
  const storedSessionId = params.storedSessionId?.trim();
  if (!storedSessionId) {
    return {
      sessionId: null,
      detail: null,
    };
  }

  const storedSession = params.recentSessions.find(
    (session) => session.sessionId === storedSessionId
  );
  if (storedSession) {
    return {
      sessionId: storedSession.sessionId,
      detail: null,
    };
  }

  // “当前查看会话”指针只会在会话真正存在后写入；首批列表没覆盖到的
  // 旧会话仍允许通过详情接口补查一次。
  if (!params.allowRemoteLookup) {
    return {
      sessionId: null,
      detail: null,
    };
  }

  const detail = await params.loadSessionDetail(storedSessionId);
  if (detail?.sessionId) {
    return {
      sessionId: storedSessionId,
      detail,
    };
  }
  return {
    sessionId: null,
    detail: null,
  };
}

/**
 * 把 bootstrap 内联回放的 replay 合并进会话。
 *
 * 顺序必须与并行补拉版一致：按 requestId 逐个整块替换 chat。
 * `mergeRunReplayIntoConversation` 是幂等的（同 requestId 替换而非追加），
 * 所以调用方不必先判断哪些 run 已经带 replay。
 */
export function applyInlineReplays(
  conversation: CHAT.ConversationHistory,
  replays:
    | Record<string, ConversationRunReplay | null | undefined>
    | null
    | undefined
): CHAT.ConversationHistory {
  if (!replays) {
    return conversation;
  }
  let next = conversation;
  for (const replay of Object.values(replays)) {
    if (!replay) {
      continue;
    }
    try {
      next = mergeRunReplayIntoConversation(next, replay);
    } catch (error) {
      console.warn(`合并内联回放失败 (requestId=${replay.requestId})`, error);
    }
  }
  return next;
}

/**
 * 首屏补齐历史回放。
 *
 * 历史接口只返回**轻量摘要壳**（`tasks` 为空），过程数据必须按 run 单独拉回放。
 * 当前页所有可回放 run 都要补，包括 RUNNING run：
 * - 合并后的 `Dialogue` 会把 turn 内多个 run 合在一起，不能只补尾部 run；
 * - 左侧切到没有本地快照的子会话时，也需要拿到整个会话过程，而不是最后一个 turn；
 * - 实时 SSE 是观察增量，不保证从中途打开时重发已经落库的历史。
 *
 * 账本回放负责“已经确定的过去”，实时帧负责“正在发生的现在”；两者按
 * requestId 幂等合并，不能再用 RUNNING 状态二选一。
 */
export async function hydrateSessionWithRunningReplay(
  page: ConversationHistoryPage,
  loadReplay: (requestId: string) => Promise<ConversationRunReplay>,
  onReplayError?: (requestId: string, error: unknown) => void
): Promise<CHAT.ConversationHistory> {
  return hydrateConversationWithReplays(
    hydrateConversationFromSummaryPage(page),
    loadReplay,
    onReplayError
  );
}

/**
 * 给已经建好的会话补齐所有尚未加载的 run 回放。
 *
 * 分页加载、会话切换和首屏恢复共用这一入口，避免各自维护一套
 * “哪些 run 需要补回放”的规则。
 */
export async function hydrateConversationWithReplays(
  conversation: CHAT.ConversationHistory,
  loadReplay: (requestId: string) => Promise<ConversationRunReplay>,
  onReplayError?: (requestId: string, error: unknown) => void
): Promise<CHAT.ConversationHistory> {
  const replayIds = collectPendingReplayIds(conversation.chatList);
  if (!replayIds.length) {
    return conversation;
  }
  const replays = await Promise.all(
    replayIds.map((requestId) =>
      loadReplay(requestId).catch((error) => {
        onReplayError?.(requestId, error);
        return null;
      })
    )
  );
  let next = conversation;
  // 合并仍按 replayIds 原顺序，结果确定性与串行版一致。
  replayIds.forEach((requestId, index) => {
    const replay = replays[index];
    if (!replay) {
      return;
    }
    try {
      next = mergeRunReplayIntoConversation(next, replay);
    } catch (error) {
      onReplayError?.(requestId, error);
    }
  });
  return next;
}

/**
 * 打开会话时是否需要逐 run 补历史回放。
 *
 * 普通会话的可见轨迹已经由 canonical 行投影提供，摘要壳只承担停止、HITL
 * 和文件刷新需要的事实；再按 run 拉回放只会把首屏拖成 N 次往返。
 * 仍依赖旧任务树的集群会话保留回放补齐。
 */
export function shouldHydrateSessionReplay(
  detail: Pick<ConversationHistoryPage, "collaborationMode">
): boolean {
  return detail.collaborationMode === "cluster";
}

/**
 * 会话打开与历史翻页的统一入口：按会话类型决定是否补回放。
 */
export async function hydrateSessionForOpen(
  page: ConversationHistoryPage,
  loadReplay: (requestId: string) => Promise<ConversationRunReplay>,
  onReplayError?: (requestId: string, error: unknown) => void
): Promise<CHAT.ConversationHistory> {
  if (!shouldHydrateSessionReplay(page)) {
    return hydrateConversationFromSummaryPage(page);
  }
  return hydrateSessionWithRunningReplay(page, loadReplay, onReplayError);
}

/**
 * 语义更准确的别名；旧调用名继续保留，避免一次性改散所有入口。
 */
export const hydrateSessionWithReplay = hydrateSessionWithRunningReplay;
