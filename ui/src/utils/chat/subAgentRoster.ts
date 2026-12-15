import type { DockTaskItem } from "@/types/agentRuntime";
import type {
  RunningSubagent,
  SubagentRoster,
} from "@/conversation/protocol/rows";
import { projectSubAgentItems } from "./agentRuntimeProjector";
import { findAgentTaskByToolCallId } from "./taskIdentity";

/**
 * 子智能体名册（跨会话聚合）。
 *
 * 右上角「智能体」面板、右侧工作区「子智能体目录」tab、输入框徽标三处共用这一份，
 * 避免各自 walk 一遍 chatList 后出现「面板里有、目录里没有」的割裂。
 *
 * `hostChat` 是条目所属的真实会话：跨 chatList 去重时保留首次出现的宿主，
 * 点击下钻时用它去找 Agent 父卡（父卡可能在历史轮次里，不在 activeChat）。
 */
export type SubAgentRosterItem = DockTaskItem & {
  hostChat: CHAT.SessionTurnSummary;
};

export type SubAgentProjection = Pick<
  SubagentRoster,
  "childSessionIds" | "running" | "endedTotal"
> & {
  revision?: number;
  degraded?: boolean;
};

function parseTimeMs(value?: string): number | undefined {
  if (!value) {
    return undefined;
  }
  const parsed = Date.parse(value);
  return Number.isFinite(parsed) ? parsed : undefined;
}

/**
 * 用服务端会话投影校正名册。
 *
 * 名册仍负责“这一行长什么样”，但**是否有子 Agent、有几个**由投影决定：
 * 历史行未加载完整时，入口不能因此消失或少数。投影里存在、名册里暂时
 * 找不到的子会话用最小身份占位，点击下钻仍走真实 childSessionId。
 */
export function mergeSubAgentProjection(
  items: SubAgentRosterItem[],
  projection: SubAgentProjection | null | undefined,
  hostChat?: CHAT.SessionTurnSummary
): SubAgentRosterItem[] {
  if (!projection || projection.childSessionIds.length === 0) {
    return items;
  }
  const byChildId = new Map<string, SubAgentRosterItem>();
  for (const item of items) {
    const childId = item.childSessionId || item.id;
    if (childId && !byChildId.has(childId)) {
      byChildId.set(childId, item);
    }
  }
  const runningById = new Map<string, RunningSubagent>();
  for (const item of projection.running) {
    if (item.childSessionId && !runningById.has(item.childSessionId)) {
      runningById.set(item.childSessionId, item);
    }
  }
  const merged: SubAgentRosterItem[] = [];
  for (const childId of projection.childSessionIds) {
    const existing = byChildId.get(childId);
    const runningEntry = runningById.get(childId);
    if (existing) {
      const isRunning = Boolean(runningEntry);
      const nextState = isRunning
        ? "run"
        : existing.state === "run"
          ? "done"
          : existing.state;
      const startedAtMs =
        existing.startedAtMs ?? parseTimeMs(runningEntry?.startedAt);
      const next: SubAgentRosterItem = {
        ...existing,
        name: runningEntry?.title?.trim() || existing.name,
        meta: existing.meta ?? runningEntry?.subagentType,
        state: nextState,
        ...(startedAtMs != null ? { startedAtMs } : {}),
      };
      merged.push(next);
      continue;
    }
    if (!hostChat) {
      continue;
    }
    const startedAtMs = parseTimeMs(runningEntry?.startedAt);
    merged.push({
      id: runningEntry?.toolCallId || childId,
      name: runningEntry?.title?.trim() || `子 Agent ${childId.slice(-6)}`,
      kind: "subagent",
      state: runningEntry ? "run" : "done",
      timing: "",
      meta: runningEntry?.subagentType,
      childSessionId: childId,
      ...(startedAtMs != null ? { startedAtMs } : {}),
      hostChat,
    });
  }
  return merged.sort(
    (left, right) => Number(right.state === "run") - Number(left.state === "run")
  );
}

/**
 * 已完成的历史轮次不会继续追加子 Agent；按 chat 引用缓存投影结果，
 * 流式时只重算当前活动轮，避免每个 token 都重走全部历史任务树。
 */
const idleChatRosterCache = new WeakMap<CHAT.SessionTurnSummary, DockTaskItem[]>();

/**
 * 聚合全部子智能体条目（同步 + 后台）。
 *
 * 排序：**运行中优先**，其余保持出现顺序（同一会话内按时间线先后）。
 * 不做「已结束倒序」—— 目录的已结束分组自己按 `endedAtMs` 排，
 * 面板只关心运行中，两处诉求不同，排序策略留在各自消费点。
 */
export function collectSubAgentRoster(
  chats?: CHAT.SessionTurnSummary[] | null,
  activeChat?: CHAT.SessionTurnSummary
): SubAgentRosterItem[] {
  const host =
    activeChat ?? (chats && chats.length ? chats[chats.length - 1] : undefined);
  const sourceChats = host
    ? [host, ...(chats || []).filter((item) => item !== host)]
    : chats || [];

  const seen = new Set<string>();
  const items: SubAgentRosterItem[] = [];
  for (const chat of sourceChats) {
    const cached =
      chat !== host && !chat.loading ? idleChatRosterCache.get(chat) : undefined;
    const projected = cached ?? projectSubAgentItems(chat);
    if (!cached && chat !== host && !chat.loading) {
      idleChatRosterCache.set(chat, projected);
    }
    for (const task of projected) {
      if (!task.id || seen.has(task.id)) {
        continue;
      }
      seen.add(task.id);
      items.push({
        ...task,
        hostChat: chat,
      });
    }
  }
  return items.sort(
    (left, right) => Number(right.state === "run") - Number(left.state === "run")
  );
}

/** 名册里的运行中条目 */
export function selectRunningSubAgents(
  items: SubAgentRosterItem[]
): SubAgentRosterItem[] {
  return items.filter((item) => item.state === "run");
}

/** 名册里的已结束条目（失败也算结束），按结束时间倒序，缺时间戳的排最后 */
export function selectEndedSubAgents(
  items: SubAgentRosterItem[]
): SubAgentRosterItem[] {
  return items
    .filter((item) => item.state !== "run")
    .sort((left, right) => (right.endedAtMs ?? 0) - (left.endedAtMs ?? 0));
}

/**
 * 名册条目 → Agent 父卡（下钻详情用）。
 *
 * 优先取真实父卡（历史轮次里也可能有）；取不到时用名册条目合成一张
 * 只够渲染详情的卡 —— 后台子 Agent 的父卡可能已被历史裁剪，
 * 但 childSessionId 还在，此时详情面板仍能订阅真实子会话。
 */
export function resolveRosterAgentTool(item: SubAgentRosterItem): CHAT.Task {
  const found = findAgentTaskByToolCallId(item.hostChat, item.id);
  if (found) {
    return found;
  }
  return {
    messageType: "tool_call",
    messageId: item.id,
    toolCallId: item.id,
    toolName: "Agent",
    childSessionId: item.childSessionId,
    childRequestId: item.childRequestId,
    subAgentType: item.meta,
    subAgentDescription: item.name,
    runInBackground: Boolean(item.runInBackground),
    input: {
      description: item.name,
      subagent_type: item.meta,
      run_in_background: Boolean(item.runInBackground),
    },
  } as unknown as CHAT.Task;
}
