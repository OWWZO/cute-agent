import type { ConversationRunSummary } from "@/services/agentConversation";

const ACTIVE_STATUSES = new Set(["RUNNING", "WAITING_INPUT"]);

export type ReviewTurn = {
  key: string;
  requestIds: string[];
  runs: ConversationRunSummary[];
  queryPreview: string;
  status: string;
  startedAt?: string;
  finishedAt?: string;
  durationMs: number;
  llmCallCount: number;
  toolCallCount: number;
  artifactCount: number;
  totalTokens: number;
};

function normalizeStatus(value?: string | null) {
  return String(value || "UNKNOWN").trim().toUpperCase();
}

function isContinuationRun(
  run: ConversationRunSummary,
  currentTurnId: string | null
) {
  const turnId = String(run.turnId || "").trim();
  if (turnId) {
    return currentTurnId !== null && turnId === currentTurnId;
  }
  return currentTurnId !== null && !String(run.queryPreview || "").trim();
}

function buildTurn(runs: ConversationRunSummary[]): ReviewTurn {
  const first = runs[0];
  const last = runs[runs.length - 1];
  const queryPreview =
    runs
      .map((run) => String(run.queryPreview || "").trim())
      .find(Boolean) || "";
  return {
    key: String(first.requestId || ""),
    requestIds: runs
      .map((run) => String(run.requestId || ""))
      .filter(Boolean),
    runs,
    queryPreview,
    status: normalizeStatus(last?.status),
    startedAt: first?.startedAt,
    finishedAt: last?.finishedAt,
    durationMs: runs.reduce(
      (total, run) => total + (Number(run.durationMs) || 0),
      0
    ),
    llmCallCount: runs.reduce(
      (total, run) => total + (Number(run.llmCallCount) || 0),
      0
    ),
    toolCallCount: runs.reduce(
      (total, run) => total + (Number(run.toolCallCount) || 0),
      0
    ),
    artifactCount: runs.reduce(
      (total, run) => total + (Number(run.artifactCount) || 0),
      0
    ),
    totalTokens: runs.reduce(
      (total, run) => total + (Number(run.totalTokens) || 0),
      0
    ),
  };
}

/** Conversation history pages are ordered oldest-first. */
export function groupReviewTurns(
  runs: readonly ConversationRunSummary[]
): ReviewTurn[] {
  const turns: ConversationRunSummary[][] = [];
  let currentTurnId: string | null = null;
  for (const run of runs) {
    if (turns.length > 0 && isContinuationRun(run, currentTurnId)) {
      turns[turns.length - 1].push(run);
      continue;
    }
    turns.push([run]);
    currentTurnId = String(run.turnId || run.requestId || "").trim() || null;
  }
  return turns.map(buildTurn);
}

export function canReviewTurn(turn: ReviewTurn | null | undefined) {
  if (!turn || turn.requestIds.length === 0 || turn.runs.length === 0) {
    return false;
  }
  // 审批让步的 Run 会停在 WAITING_INPUT，批准后同轮续跑 Run 接续完成；
  // 只要同轮末 Run 已终态，中间的 WAITING_INPUT 不再阻塞复盘。
  // WAITING_INPUT 为末 Run（或单独一轮）说明仍在等输入，继续阻塞；
  // 任一 Run 还在 RUNNING 同样阻塞。
  if (
    turn.runs.some((run) => normalizeStatus(run.status) === "RUNNING")
  ) {
    return false;
  }
  const last = turn.runs[turn.runs.length - 1];
  return !ACTIVE_STATUSES.has(normalizeStatus(last?.status));
}

export function findReviewTurn(
  turns: readonly ReviewTurn[],
  requestIds: readonly string[]
): ReviewTurn | null {
  if (!requestIds.length) return null;
  const target = new Set(requestIds);
  return (
    turns.find((turn) => turn.requestIds.some((requestId) => target.has(requestId))) ||
    null
  );
}

export function sameRequestIds(
  left: readonly string[],
  right: readonly string[]
) {
  if (left.length !== right.length) return false;
  const rightIds = new Set(right);
  return left.every((requestId) => rightIds.has(requestId));
}

export function mergeReviewRuns(
  current: readonly ConversationRunSummary[],
  incoming: readonly ConversationRunSummary[]
) {
  const merged = new Map<string, ConversationRunSummary>();
  for (const run of [...current, ...incoming]) {
    const requestId = String(run.requestId || "");
    if (requestId) merged.set(requestId, run);
  }
  return [...merged.values()];
}
