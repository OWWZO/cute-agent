import type { ConversationRow } from "../protocol/rows";
import {
  normalizeAskQuestions,
  parseAskAnswersRecord,
  type AskOutput,
  type AskQuestion,
} from "@/components/Dialogue/tools/askUserToolParse";

export type AskUserHitlCardModel = {
  kind: "ask_user";
  rowId: string;
  identity: string;
  /** 行创建时间（ISO），供 dock 显示已等待时长。 */
  createdAt: string;
  pending: boolean;
  settled: boolean;
  questionId: string;
  isFinal: boolean;
  sessionId: string;
  questions: AskQuestion[];
  output: AskOutput;
  rawLines: string[];
  status: string;
  hasNoAnswer: boolean;
  noAnswerText: string;
};

export type PlanApprovalHitlCardModel = {
  kind: "plan_approval";
  rowId: string;
  identity: string;
  /** 行创建时间（ISO），供 dock 显示已等待时长。 */
  createdAt: string;
  pending: boolean;
  settled: boolean;
  approvalId: string;
  planContent: string;
  planFilePath: string;
  status: string;
  approved?: boolean;
  feedback: string;
  editedPlanContent: string;
  sessionId: string;
  isFinal: boolean;
};

export type DesktopHitlCardModel = {
  kind: "desktop_control";
  rowId: string;
  identity: string;
  /** 行创建时间（ISO），供 dock 显示已等待时长。 */
  createdAt: string;
  pending: boolean;
  settled: boolean;
  controlId: string;
  reason: string;
  streamUrl: string;
  status: string;
  sessionId: string;
  done: boolean;
};

export type HitlCardModel =
  | AskUserHitlCardModel
  | PlanApprovalHitlCardModel
  | DesktopHitlCardModel;

type HitlRow = Extract<ConversationRow, { kind: "hitl" }>;

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

const PENDING_STATUSES = new Set([
  "pending",
  "waiting",
  "waiting_input",
  "running",
  "in_progress",
]);

function resolveState(
  payload: HitlRow["payload"],
  rowStatus: ConversationRow["status"]
): "pending" | "settled" {
  if (payload.resolved === true) {
    return "settled";
  }
  const status = text(payload.hitlStatus).trim().toLowerCase();
  if (status) {
    if (rowStatus === "FAILED" || rowStatus === "CANCELLED") {
      return "settled";
    }
    return PENDING_STATUSES.has(status) ? "pending" : "settled";
  }
  return rowStatus === "WAITING_INPUT" || rowStatus === "RUNNING"
    ? "pending"
    : "settled";
}

/**
 * HITL 行 → 卡片只读模型。
 *
 * <p>三种交互共用同一个 `payload` 出口：`interactionType` 只决定卡片类型，
 * 字段已经由服务端摊平。组件不再各自从 task/resultMap 猜字段。</p>
 */
export function toHitlCardModel(row: HitlRow): HitlCardModel {
  const payload = row.payload;
  const interactionType = text(payload.interactionType) || "ask_user_question";
  const status =
    text(payload.hitlStatus) ||
    (payload.resolved === true ? "answered" : "pending");
  const state = resolveState(payload, row.status);
  const pending = state === "pending";
  const settled = !pending;

  if (interactionType === "plan_approval") {
    const approvalId = text(payload.approvalId) || row.rowId;
    return {
      kind: "plan_approval",
      rowId: row.rowId,
      identity: `${interactionType}:${approvalId}`,
      createdAt: row.createdAt,
      pending,
      settled,
      approvalId,
      planContent: text(payload.planContent),
      planFilePath: text(payload.planFilePath),
      status,
      approved:
        typeof payload.approved === "boolean" ? payload.approved : undefined,
      feedback: text(payload.feedback),
      editedPlanContent:
        text(payload.editedPlanContent) || text(payload.planContent),
      sessionId: text(payload.sessionId),
      isFinal: payload.resolved === true,
    };
  }

  if (interactionType === "desktop_control") {
    const desktopStatus = text(payload.hitlStatus) || "pending";
    const controlId = text(payload.controlId) || row.rowId;
    return {
      kind: "desktop_control",
      rowId: row.rowId,
      identity: `${interactionType}:${controlId}`,
      createdAt: row.createdAt,
      pending,
      settled,
      controlId,
      reason: text(payload.reason),
      streamUrl: text(payload.streamUrl),
      status: desktopStatus,
      sessionId: text(payload.sessionId),
      done: desktopStatus === "completed" || payload.resolved === true,
    };
  }

  const questions = normalizeAskQuestions(payload.questions);
  const output = parseAskAnswersRecord({
    answers: payload.answers,
  });
  const normalizedOutput = output;
  const rawLines: string[] = [];
  const questionId = text(payload.questionId) || row.rowId;
  const hasNoAnswer =
    normalizedOutput.recognized &&
    Object.keys(normalizedOutput.answers).length === 0;
  return {
    kind: "ask_user",
    rowId: row.rowId,
    identity: `${interactionType}:${questionId}`,
      createdAt: row.createdAt,
    pending,
    settled,
    questionId,
    isFinal: payload.resolved === true,
    sessionId: text(payload.sessionId),
    questions,
    output: normalizedOutput,
    rawLines,
    status,
    hasNoAnswer,
    noAnswerText: hasNoAnswer
      ? normalizedOutput.note || "未回答，已自动继续"
      : "未提供回答",
  };
}

export function toAskUserHitlCardModel(
  row: HitlRow
): AskUserHitlCardModel {
  const model = toHitlCardModel(row);
  if (model.kind !== "ask_user") {
    throw new Error("expected ask_user hitl card");
  }
  return model;
}
