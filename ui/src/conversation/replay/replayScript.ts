import type { ConversationDelta } from "../protocol/delta";
import {
  type ConversationRow,
  type ConversationSnapshot,
  sortConversationRows,
} from "../protocol/rows";
import {
  type ReplayTreeNode,
  type TurnReplayBundle,
  buildReplayTree,
} from "./types";

export const REPLAY_TEXT_CHUNK_DELAY_MS = 110;
export const REPLAY_TEXT_FINALIZE_DELAY_MS = 220;
export const REPLAY_TOOL_RUNNING_DELAY_MS = 900;
export const REPLAY_SUBAGENT_RUNNING_DELAY_MS = 1000;
export const REPLAY_HITL_WAIT_DELAY_MS = 1000;
export const REPLAY_FINAL_SNAPSHOT_DELAY_MS = 240;
export const REPLAY_CHILD_START_OFFSET_MS = 100;

const MAX_TEXT_CHUNKS = 72;
const TARGET_CHARS_PER_CHUNK = 12;

export type ReplayDeltaStep = {
  kind: "delta";
  delayMs: number;
  delta: ConversationDelta;
  triggerSessionId?: string;
};

export type ReplayFinalStep = {
  kind: "final";
  delayMs: number;
  snapshot: ConversationSnapshot;
};

export type ReplaySessionStep = ReplayDeltaStep | ReplayFinalStep;

export type ReplayTimelineEvent =
  | {
      atMs: number;
      order: number;
      sessionId: string;
      kind: "delta";
      delta: ConversationDelta;
    }
  | {
      atMs: number;
      order: number;
      sessionId: string;
      kind: "final";
      snapshot: ConversationSnapshot;
    };

export type ReplayTimeline = {
  events: ReplayTimelineEvent[];
  durationMs: number;
  sessionIds: string[];
};

function plainPayload(row: ConversationRow): Record<string, unknown> {
  return { ...(row.payload as unknown as Record<string, unknown>) };
}

function rowWith(
  row: ConversationRow,
  status: ConversationRow["status"],
  payload: Record<string, unknown>
): ConversationRow {
  return {
    ...row,
    status,
    payload,
  } as ConversationRow;
}

function upsert(row: ConversationRow): ConversationDelta {
  return { op: "upsertRow", row };
}

function appendText(rowId: string, text: string): ConversationDelta {
  return { op: "appendText", rowId, text };
}

/**
 * 文本按有限块切分：回放只要求“像流式一样逐块出现”，不追求真实 token 边界。
 */
export function splitReplayText(text: string): string[] {
  if (!text) {
    return [];
  }
  const chars = Array.from(text);
  if (chars.length <= TARGET_CHARS_PER_CHUNK) {
    return [text];
  }
  const chunkCount = Math.min(
    MAX_TEXT_CHUNKS,
    Math.max(1, Math.ceil(chars.length / TARGET_CHARS_PER_CHUNK))
  );
  const chunkSize = Math.ceil(chars.length / chunkCount);
  const chunks: string[] = [];
  for (let index = 0; index < chars.length; index += chunkSize) {
    chunks.push(chars.slice(index, index + chunkSize).join(""));
  }
  return chunks;
}

function initialHeaderRow(row: ConversationRow): ConversationRow {
  const payload = plainPayload(row);
  payload.state = "RUNNING";
  payload.status = "RUNNING";
  payload.runOutcome = "running";
  payload.closed = false;
  payload.conclusionRowId = null;
  delete payload.workSegments;
  delete payload.endedAt;
  delete payload.activeMs;
  delete payload.durationMs;
  return rowWith(row, "RUNNING", payload);
}

function conclusionHeaderRow(
  row: ConversationRow,
  conclusionRowId: string
): ConversationRow {
  const payload = plainPayload(row);
  payload.state = "RUNNING";
  payload.status = "RUNNING";
  payload.runOutcome = "running";
  payload.closed = true;
  payload.conclusionRowId = conclusionRowId;
  delete payload.workSegments;
  delete payload.endedAt;
  delete payload.activeMs;
  delete payload.durationMs;
  return rowWith(row, "RUNNING", payload);
}

function initialTextRow(
  row: ConversationRow,
  firstChunk: string
): ConversationRow {
  const payload = plainPayload(row);
  payload.text = firstChunk;
  return rowWith(row, "RUNNING", payload);
}

function initialToolRow(row: ConversationRow): ConversationRow {
  const payload = plainPayload(row);
  delete payload.output;
  delete payload.error;
  delete payload.artifacts;
  delete payload.truncated;
  return rowWith(row, "RUNNING", payload);
}

function initialSubagentRow(row: ConversationRow): ConversationRow {
  const payload = plainPayload(row);
  delete payload.summary;
  delete payload.errorMsg;
  delete payload.subAgentLiveText;
  delete payload.subAgentProgressLines;
  delete payload.subAgentElapsedMs;
  delete payload.totalTokens;
  payload.state = "running";
  payload.subAgentPhase = "running";
  return rowWith(row, "RUNNING", payload);
}

function initialHitlRow(row: ConversationRow): ConversationRow {
  const payload = plainPayload(row);
  delete payload.answers;
  delete payload.approved;
  delete payload.feedback;
  payload.resolved = false;
  payload.hitlStatus = "waiting_input";
  return rowWith(row, "WAITING_INPUT", payload);
}

function findChildTrigger(
  node: ReplayTreeNode,
  row: Extract<ConversationRow, { kind: "subagent" }>
): string | undefined {
  const childSessionId = row.payload.childSessionId?.trim();
  if (
    childSessionId &&
    node.children.some((child) => child.sessionId === childSessionId)
  ) {
    return childSessionId;
  }
  const toolCallId = row.payload.toolCallId?.trim();
  if (!toolCallId) {
    return undefined;
  }
  return node.children.find((child) => child.parentToolCallId === toolCallId)
    ?.sessionId;
}

function buildSessionSteps(node: ReplayTreeNode): ReplaySessionStep[] {
  const rows = sortConversationRows(node.snapshot.rows);
  const steps: ReplaySessionStep[] = [];
  let headerFinal: ConversationRow | undefined;
  let conclusionAnnounced = false;

  for (const row of rows) {
    if (row.kind === "turnHeader") {
      headerFinal = row;
      steps.push({
        kind: "delta",
        delayMs: 0,
        delta: upsert(initialHeaderRow(row)),
      });
      continue;
    }

    if (row.kind === "userInput") {
      steps.push({
        kind: "delta",
        delayMs: 0,
        delta: upsert(row),
      });
      continue;
    }

    if (
      row.kind === "assistantText" &&
      row.payload.phase === "final" &&
      headerFinal &&
      !conclusionAnnounced
    ) {
      conclusionAnnounced = true;
      steps.push({
        kind: "delta",
        delayMs: 0,
        delta: upsert(conclusionHeaderRow(headerFinal, row.rowId)),
      });
    }

    if (row.kind === "assistantText" || row.kind === "reasoning") {
      const fullText = String(row.payload.text ?? "");
      const chunks = splitReplayText(fullText);
      if (!chunks.length) {
        steps.push({
          kind: "delta",
          delayMs: 0,
          delta: upsert(row),
        });
        continue;
      }
      steps.push({
        kind: "delta",
        delayMs: 0,
        delta: upsert(initialTextRow(row, chunks[0])),
      });
      for (let index = 1; index < chunks.length; index += 1) {
        steps.push({
          kind: "delta",
          delayMs: REPLAY_TEXT_CHUNK_DELAY_MS,
          delta: appendText(row.rowId, chunks[index]),
        });
      }
      steps.push({
        kind: "delta",
        delayMs: REPLAY_TEXT_FINALIZE_DELAY_MS,
        delta: upsert(row),
      });
      continue;
    }

    if (row.kind === "toolCall") {
      steps.push({
        kind: "delta",
        delayMs: 0,
        delta: upsert(initialToolRow(row)),
      });
      steps.push({
        kind: "delta",
        delayMs: REPLAY_TOOL_RUNNING_DELAY_MS,
        delta: upsert(row),
      });
      continue;
    }

    if (row.kind === "subagent") {
      steps.push({
        kind: "delta",
        delayMs: 0,
        delta: upsert(initialSubagentRow(row)),
        triggerSessionId: findChildTrigger(node, row),
      });
      steps.push({
        kind: "delta",
        delayMs: REPLAY_SUBAGENT_RUNNING_DELAY_MS,
        delta: upsert(row),
      });
      continue;
    }

    if (row.kind === "hitl") {
      steps.push({
        kind: "delta",
        delayMs: 0,
        delta: upsert(initialHitlRow(row)),
      });
      steps.push({
        kind: "delta",
        delayMs: REPLAY_HITL_WAIT_DELAY_MS,
        delta: upsert(row),
      });
      continue;
    }

    steps.push({
      kind: "delta",
      delayMs: 0,
      delta: upsert(row),
    });
  }

  steps.push({
    kind: "final",
    delayMs: REPLAY_FINAL_SNAPSHOT_DELAY_MS,
    snapshot: node.snapshot,
  });
  return steps;
}

/**
 * 把回放树转换成一条确定性时间轴。根与子会话共享同一个播放时钟，
 * 父会话播到派发卡时按偏移量启动对应子会话。
 */
export function buildReplayTimeline(bundle: TurnReplayBundle): ReplayTimeline {
  const root = buildReplayTree(bundle);
  const events: ReplayTimelineEvent[] = [];
  const sessionIds: string[] = [];
  const scheduled = new Set<string>();
  let order = 0;
  let durationMs = 0;

  const scheduleNode = (node: ReplayTreeNode, startAtMs: number): void => {
    if (scheduled.has(node.sessionId)) {
      return;
    }
    scheduled.add(node.sessionId);
    sessionIds.push(node.sessionId);
    const steps = buildSessionSteps(node);
    const childrenBySession = new Map(
      node.children.map((child) => [child.sessionId, child])
    );
    const triggeredChildren = new Set<string>();
    let cursor = startAtMs;

    for (const step of steps) {
      cursor += step.delayMs;
      if (step.kind === "final") {
        events.push({
          atMs: cursor,
          order: order++,
          sessionId: node.sessionId,
          kind: "final",
          snapshot: step.snapshot,
        });
      } else {
        events.push({
          atMs: cursor,
          order: order++,
          sessionId: node.sessionId,
          kind: "delta",
          delta: step.delta,
        });
        if (
          step.triggerSessionId &&
          !triggeredChildren.has(step.triggerSessionId) &&
          childrenBySession.has(step.triggerSessionId)
        ) {
          triggeredChildren.add(step.triggerSessionId);
          scheduleNode(
            childrenBySession.get(step.triggerSessionId)!,
            cursor + REPLAY_CHILD_START_OFFSET_MS
          );
        }
      }
      durationMs = Math.max(durationMs, cursor);
    }

    for (const child of node.children) {
      if (!triggeredChildren.has(child.sessionId)) {
        scheduleNode(child, startAtMs);
      }
    }
  };

  scheduleNode(root, 0);
  events.sort((left, right) => left.atMs - right.atMs || left.order - right.order);
  return {
    events,
    durationMs: Math.max(durationMs, 1),
    sessionIds,
  };
}
