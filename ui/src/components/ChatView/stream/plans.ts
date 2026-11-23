import { mergeRunReplayIntoConversation } from "@/utils/conversationHistory";
import { normalizeRunStatus } from "@/utils/runStatus";
import type { ConversationRunReplay } from "@/services/agentConversation";

export type ObservationClosePlan = {
  writeDisconnectHint: boolean;
  reconnect: boolean;
};

export function planObservationClose(input: {
  released: boolean;
  sawFollowIdle: boolean;
  chatRunning: boolean;
}): ObservationClosePlan {
  if (input.released || input.sawFollowIdle || !input.chatRunning) {
    return {
      writeDisconnectHint: false,
      reconnect: false
    };
  }
  return {
    writeDisconnectHint: true,
    reconnect: true
  };
}

export type EmptyStreamClosePlan = "replay" | "reconnect";

/**
 * 一条帧都没收到的「空流」断开后的收口策略。
 *
 * 空流拿不到任何 run 状态（`follow_idle` 也没收到），此时盲目重连是错的：
 * 后端已无投影时每次重挂都会立刻 EOF，前端会按退避无限重挂，且永不回查账本，
 * UI 会永久停在「工作中」（`loading` 恒为 true）。空流必须走账本回放收口，
 * 由账本终态决定去留。
 */
export function planEmptyStreamClose(input: {
  sawAnyFrame: boolean;
}): EmptyStreamClosePlan {
  return input.sawAnyFrame ? "reconnect" : "replay";
}

/**
 * 全量回放期间不能把序号跳档当成丢包。
 *
 * 服务端回放缓冲按「落库边界」压缩：同一组流式内容只保留末帧全文快照，
 * 中间 delta 会被移除，因此回放出来的 seq 天然不连续。真正的丢包只可能发生在
 * 实时连接上；回放窗口内跳号是预期行为，不能触发账本重同步。
 */
export function shouldMarkStreamGap(input: {
  acceptReplayedHistory: boolean;
  isTargetFrame: boolean;
  lastEventSeq: number;
  eventSeq: number;
}): boolean {
  if (input.acceptReplayedHistory) {
    return false;
  }
  return (
    input.isTargetFrame &&
    input.lastEventSeq > 0 &&
    input.eventSeq > input.lastEventSeq + 1
  );
}

/**
 * 续接起点：本次连接实际应用到的帧优先于刷新前保存的旧水位。
 *
 * 全量重放中途断线时，旧水位可能远高于真正补出来的位置；继续用旧水位续接，
 * 会把服务端回放缓冲里尚未补到的历史帧全部跳过。
 */
export function resolveFollowInitialEventSeq(input: {
  acceptReplayedHistory: boolean;
  appliedCursor?: number;
  storedCursor: number;
}): number {
  if (input.acceptReplayedHistory) {
    return 0;
  }
  return input.appliedCursor ?? input.storedCursor;
}

export type FollowIdleReplayPlan = "stop" | "reconnect";

export function planFollowIdleReplay(status?: string): FollowIdleReplayPlan {
  const normalized = String(status || "").toUpperCase();
  if (
    ["SUCCESS", "FAILED", "STOPPED", "TIMEOUT", "WAITING_INPUT"].includes(
      normalized
    )
  ) {
    return "stop";
  }
  // follow_idle 只说明当前进程没有可挂载的投影，不等于 run 已经结束。
  // Ledger 落终态和投影注销可能存在短暂顺序差，RUNNING/未知状态必须继续观察。
  return "reconnect";
}

/** follow 流收口时的终态：显式状态优先，其次沿用已有结论 / STOPPED，否则判失败。 */
export function resolveFollowEndedStatus(
  chat: CHAT.ChatItem,
  nextStatus?: string
): CHAT.RunStatus {
  if (nextStatus) {
    return normalizeRunStatus(nextStatus);
  }
  if (chat.conclusion || chat.metrics?.status === "SUCCESS") {
    return "SUCCESS";
  }
  return chat.metrics?.status === "STOPPED" ? "STOPPED" : "FAILED";
}

/**
 * 根 result 帧（主对话终答）到达时的 `loading` 收口策略。
 *
 * 关键背景：主 Agent 派发 `run_in_background` 子 Agent 后，后端
 * `AgentSessionPrinter` 在 `SessionBackgroundTaskHub.hasRunning()` 为真时
 * **不会**给 result 帧打 `finish`（日志见
 * `GptQueryApplicationService - defer projection complete: background tasks still running`），
 * 要等 `BackgroundSubAgentExecutor.emitBackgroundSettlement` 发 `stream_settle`
 * 才关流（实测可差 6 分钟以上）。
 *
 * 因此「收到根 result 但 finished 未到」是后台任务在飞的正常中间态：
 * - `settle`：终答已产出，必须收口 `loading`（否则 UI 一直「工作中 X 秒」+ 转圈），
 *   但 `metrics.status` 保持 RUNNING，让 `tool_result` / `stream_settle`
 *   结算帧继续走完收口；
 * - `keep`：还没到终答，继续等。
 */
export function planRootResultLoading(input: {
  isRootResult: boolean;
  finished: boolean;
}): "settle" | "keep" {
  if (!input.isRootResult) {
    return "keep";
  }
  return input.finished ? "keep" : "settle";
}

export type RunReplayState = {
  history: CHAT.ConversationHistory;
  chat?: CHAT.ChatItem;
  status: CHAT.RunStatus;
};

/** 将单 run rich replay 统一转换成当前会话快照和目标 chat。 */
export function resolveRunReplayState(
  conversation: CHAT.ConversationHistory,
  replay: ConversationRunReplay
): RunReplayState {
  const history = mergeRunReplayIntoConversation(conversation, replay);
  const chat = (history.chatList || []).find(
    (item) => item.requestId === replay.requestId
  );
  return {
    history,
    chat,
    status: normalizeRunStatus(chat?.metrics?.status || replay.status),
  };
}
