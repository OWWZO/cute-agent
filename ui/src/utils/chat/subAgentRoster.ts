import type { DockTaskItem } from "@/types/agentRuntime";
import type {
  RunningSubagent,
  SubagentRoster,
} from "@/conversation/protocol/rows";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import {
  toAgentToolCardModel,
  toToolCardModel,
} from "@/conversation/render/toolCardModel";

/**
 * 子智能体名册（会话内聚合）。
 *
 * <p>唯一事实来源是 canonical `subagent` 行；服务端 `sessionState.subagents`
 * 只负责校正「是否有、有几个」，不再遍历旧任务树。</p>
 */
export type SubAgentRosterItem = DockTaskItem & {
  /** 条目所属宿主会话；点击下钻时作为回放/预览的来源会话。 */
  hostSessionId: string;
  /** 运行中但在等输入/被阻塞：比普通运行更需要人，排序与计数单独露出。 */
  attention?: "waiting" | "blocked";
  /** 父卡身份：宿主按它在 canonical 行里回找实时卡。 */
  toolCallId: string;
  childRequestId?: string;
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

function rosterState(
  status: "running" | "completed" | "failed" | "cancelled" | "unknown"
): DockTaskItem["state"] {
  switch (status) {
    case "running":
      return "run";
    case "failed":
      return "fail";
    case "cancelled":
      return "stopped";
    default:
      return "done";
  }
}

/**
 * 名册排序：待处理 > 失败 > 运行 > 已结束，同档保持出现顺序（稳定排序）。
 * 需要人介入的排最前，扫一眼就知道先点哪个。
 */
export function sortSubAgentRoster(
  items: SubAgentRosterItem[]
): SubAgentRosterItem[] {
  const rank = (item: SubAgentRosterItem) =>
    item.attention ? 0 : item.state === "fail" ? 1 : item.state === "run" ? 2 : 3;
  return items
    .map((item, index) => ({ item, index }))
    .sort((a, b) => rank(a.item) - rank(b.item) || a.index - b.index)
    .map(({ item }) => item);
}

/**
 * 用服务端会话投影校正名册。
 *
 * <p>名册仍负责「这一行长什么样」，但**是否有子 Agent、有几个**由投影决定：
 * 历史行未加载完整时，入口不能因此消失或少数。</p>
 */
export function mergeSubAgentProjection(
  items: SubAgentRosterItem[],
  projection: SubAgentProjection | null | undefined,
  hostSessionId: string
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
      merged.push({
        ...existing,
        name: runningEntry?.title?.trim() || existing.name,
        meta: existing.meta ?? runningEntry?.subagentType,
        state: nextState,
        summary: existing.summary ?? runningEntry?.summary ?? undefined,
        attention:
          runningEntry?.status === "waiting" ||
          runningEntry?.status === "blocked"
            ? runningEntry.status
            : undefined,
        ...(startedAtMs != null ? { startedAtMs } : {}),
      });
      continue;
    }
    if (!hostSessionId) {
      continue;
    }
    const startedAtMs = parseTimeMs(runningEntry?.startedAt);
    merged.push({
      id: runningEntry?.toolCallId || childId,
      toolCallId: runningEntry?.toolCallId || childId,
      name: runningEntry?.title?.trim() || `子 Agent ${childId.slice(-6)}`,
      kind: "subagent",
      state: runningEntry ? "run" : "done",
      timing: "",
      meta: runningEntry?.subagentType,
      summary: runningEntry?.summary ?? undefined,
      attention:
        runningEntry?.status === "waiting" ||
        runningEntry?.status === "blocked"
          ? runningEntry.status
          : undefined,
      childSessionId: childId,
      ...(startedAtMs != null ? { startedAtMs } : {}),
      hostSessionId,
    });
  }
  return sortSubAgentRoster(merged);
}

/**
 * 聚合当前会话的全部子智能体条目（同步 + 后台）。
 *
 * <p>排序：运行中优先，其余保持出现顺序（同一会话内按时间线先后）。</p>
 */
export function collectSubAgentRoster(
  turns?: TurnRenderUnit[] | null,
  hostSessionId = ""
): SubAgentRosterItem[] {
  const seen = new Set<string>();
  const items: SubAgentRosterItem[] = [];
  for (const turn of turns || []) {
    for (const row of turn.rows) {
      if (row.kind !== "subagent") {
        continue;
      }
      const model = toAgentToolCardModel(toToolCardModel(row));
      if (!model) {
        continue;
      }
      const view = model.presentation.view;
      const id = model.toolCallId || model.rowId;
      if (!id || seen.has(id)) {
        continue;
      }
      seen.add(id);
      const startedAtMs = parseTimeMs(row.createdAt);
      const state = rosterState(view.status);
      items.push({
        id,
        toolCallId: id,
        name: view.description || view.subagentType || "子智能体",
        kind: "subagent",
        state,
        timing: "",
        meta: view.subagentType || undefined,
        runInBackground: view.runInBackground,
        backgroundTaskId: view.backgroundTaskId,
        childSessionId: view.childSessionId || undefined,
        childRequestId: view.childRequestId || undefined,
        totalTokens: view.totalTokens,
        summary: view.summary || view.content || undefined,
        ...(startedAtMs != null ? { startedAtMs } : {}),
        ...(state !== "run"
          ? { endedAtMs: parseTimeMs(row.updatedAt) ?? startedAtMs }
          : {}),
        hostSessionId,
      });
    }
  }
  return sortSubAgentRoster(items);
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
