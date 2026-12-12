/**
 * HITL Dock ← canonical 会话行。
 *
 * dock 是否还在等用户，必须由行自己说明；`chat.tasks` 只作为投影未到时的
 * 本地兜底。否则历史任务树里一条旧的 pending 卡会在本轮
 * 已经回答后把输入框重新顶掉，或者行已经收口、dock 却还是空态。
 */

import { TASK_STATUS } from "@/components/Dialogue/taskStatus";
import type { ConversationRow } from "@/conversation/protocol/rows";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import {
  toHitlCardModel,
  type AskUserHitlCardModel,
  type DesktopHitlCardModel,
  type HitlCardModel,
  type PlanApprovalHitlCardModel,
} from "@/conversation/render/hitlCardModel";

import type { HitlDockSlot } from "./hitlDockModel";

const HITL_MESSAGE_TYPES = new Set([
  "ask_user_question",
  "desktop_control",
  "plan_approval",
]);

const PENDING_INTERACTION_STATUSES = new Set([
  "pending",
  "waiting",
  "waiting_input",
  "running",
  "in_progress",
]);

const SETTLED_INTERACTION_STATUSES = new Set([
  "answered",
  "resuming",
  "resume_pending",
  "success",
  "completed",
  "approved",
  "rejected",
  "decided",
  "cancelled",
  "timeout",
]);

export type HitlDockFromRows = {
  slot: HitlDockSlot;
  /** 行里出现过的全部 HITL 任务，按发生顺序；供计划条复用同一份事实。 */
  tasks: CHAT.Task[];
  models: HitlCardModel[];
  desktopModel?: DesktopHitlCardModel;
  askModel?: AskUserHitlCardModel;
  approvalModel?: PlanApprovalHitlCardModel;
  desktopTool?: CHAT.Task;
  askTool?: CHAT.Task;
  approvalTool?: CHAT.Task;
};

function readInteractionStatus(payload: Record<string, unknown>): string {
  return String(payload.hitlStatus ?? "")
    .trim()
    .toLowerCase();
}

/**
 * 行状态在 run 收口时会被强制改成终态，不能单独用来判断“还在等用户”。
 * 优先认卡片自己的状态；只有卡片没给状态时才回落行状态。
 */
function resolveInteractionState(
  payload: Record<string, unknown>,
  rowStatus: ConversationRow["status"]
): "pending" | "settled" {
  if (payload.resolved === true) {
    return "settled";
  }
  const status = readInteractionStatus(payload);
  if (status) {
    // 用户没回答、但 run 已经失败/取消：这张卡不可能再被回答。
    if (rowStatus === "FAILED" || rowStatus === "CANCELLED") {
      return "settled";
    }
    return PENDING_INTERACTION_STATUSES.has(status) ? "pending" : "settled";
  }
  return rowStatus === "WAITING_INPUT" || rowStatus === "RUNNING"
    ? "pending"
    : "settled";
}

/** 卡片只认自己的状态词表，落库行里的 success/completed 要翻译一次。 */
function resolveCardStatus(
  interactionType: string,
  payload: Record<string, unknown>,
  state: "pending" | "settled"
): string {
  if (state === "pending") {
    return TASK_STATUS.pending;
  }
  const raw = readInteractionStatus(payload);
  if (interactionType === "plan_approval") {
    if (payload.approved === true) return "approved";
    if (payload.approved === false) return "rejected";
    if (raw === "approved" || raw === "rejected") return raw;
    return "decided";
  }
  if (interactionType === "desktop_control") {
    return TASK_STATUS.completed;
  }
  return SETTLED_INTERACTION_STATUSES.has(raw) ? raw : TASK_STATUS.answered;
}

function toolIdentity(row: ConversationRow): string {
  // 行 id 是 hitl:<toolCallId>；卡片回退 messageId 时要还原成协议 id。
  return row.rowId.startsWith("hitl:") ? row.rowId.slice(5) : row.rowId;
}

export function conversationRowToHitlTask(
  row: ConversationRow
): CHAT.Task | null {
  if (row.kind !== "hitl") {
    return null;
  }
  const payload = row.payload || {};
  const interactionType = String(payload.interactionType || "").trim();
  if (!HITL_MESSAGE_TYPES.has(interactionType)) {
    return null;
  }
  const state = resolveInteractionState(payload, row.status);
  const settled = state === "settled";
  const status = resolveCardStatus(interactionType, payload, state);

  return {
    messageTime: row.createdAt,
    taskId: row.rowId,
    messageType: interactionType,
    // 行 payload 就是卡片需要的全部事实，直接扁平展开。
    ...payload,
    status,
    requestId: row.runId,
    messageId: toolIdentity(row),
    finish: settled,
    isFinal: settled,
    id: row.rowId,
  } as unknown as CHAT.Task;
}

function hitlIdentity(task: CHAT.Task): string {
  const resultMap = (task) as Record<string, unknown>;
  const explicit = String(
    resultMap.questionId ||
      resultMap.approvalId ||
      resultMap.controlId ||
      ""
  ).trim();
  return `${task.messageType}:${explicit || task.messageId || task.id}`;
}

/**
 * 一行一次交互。续跑 run 可能把同一条 HITL 重新投影一次：
 * 后到的行才是最新状态，所以按身份覆盖并保留最后出现的位置。
 */
function collectHitlTasks(turns: TurnRenderUnit[]): CHAT.Task[] {
  const byIdentity = new Map<string, CHAT.Task>();
  for (const turn of turns || []) {
    for (const row of turn.rows || []) {
      const task = conversationRowToHitlTask(row);
      if (!task) continue;
      const identity = hitlIdentity(task);
      byIdentity.delete(identity);
      byIdentity.set(identity, task);
    }
  }
  return [...byIdentity.values()];
}

function collectHitlModels(turns: TurnRenderUnit[]): HitlCardModel[] {
  const byIdentity = new Map<string, HitlCardModel>();
  for (const turn of turns || []) {
    for (const row of turn.rows || []) {
      if (row.kind !== "hitl") continue;
      const model = toHitlCardModel(row);
      byIdentity.delete(model.identity);
      byIdentity.set(model.identity, model);
    }
  }
  return [...byIdentity.values()];
}

/**
 * Dock 决策槽：desktop > ask > approval > composer，与 kimi ChatDock 顺序一致。
 */
export function resolveHitlDockFromRows(
  turns: TurnRenderUnit[],
  /**
   * 服务端 state.pendingInteractions 的 rowId 索引。传入时以它为准：
   * 不在集合里的行即使行状态还是 WAITING_INPUT，也不能再顶掉输入框。
   */
  pendingRowIds?: ReadonlySet<string>
): HitlDockFromRows {
  const tasks = collectHitlTasks(turns);
  const models = collectHitlModels(turns);
  let desktopTool: CHAT.Task | undefined;
  let askTool: CHAT.Task | undefined;
  let approvalTool: CHAT.Task | undefined;
  let desktopModel: DesktopHitlCardModel | undefined;
  let askModel: AskUserHitlCardModel | undefined;
  let approvalModel: PlanApprovalHitlCardModel | undefined;

  for (let index = tasks.length - 1; index >= 0; index -= 1) {
    let task = tasks[index];
    const statePending = pendingRowIds
      ? pendingRowIds.has(task.id || "")
      : undefined;
    const pending =
      statePending === undefined
        ? task.status === TASK_STATUS.pending
        : statePending;
    if (!pending) continue;
    if (
      statePending === true &&
      task.status !== TASK_STATUS.pending
    ) {
      task = {
        ...task,
        status: TASK_STATUS.pending,
      };
      tasks[index] = task;
    }
    if (task.messageType === "desktop_control") {
      desktopTool ??= task;
    } else if (task.messageType === "ask_user_question") {
      askTool ??= task;
    } else if (task.messageType === "plan_approval") {
      approvalTool ??= task;
    }
  }

  for (let index = models.length - 1; index >= 0; index -= 1) {
    const model = models[index];
    const statePending = pendingRowIds
      ? pendingRowIds.has(model.rowId)
      : undefined;
    const pending = statePending === undefined ? model.pending : statePending;
    if (!pending) continue;
    const effective =
      statePending === true && !model.pending
        ? {
            ...model,
            pending: true,
            settled: false,
            status: TASK_STATUS.pending,
          }
        : model;
    models[index] = effective;
    if (effective.kind === "desktop_control") {
      desktopModel ??= effective;
    } else if (effective.kind === "ask_user") {
      askModel ??= effective;
    } else {
      approvalModel ??= effective;
    }
  }

  const slot: HitlDockSlot = desktopModel || desktopTool
    ? "desktop"
    : askModel || askTool
      ? "ask"
      : approvalModel || approvalTool
        ? "approval"
        : "composer";

  return {
    slot,
    tasks,
    models,
    desktopModel,
    askModel,
    approvalModel,
    desktopTool,
    askTool,
    approvalTool,
  };
}
