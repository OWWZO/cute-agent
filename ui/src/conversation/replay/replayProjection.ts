import {
  type ConversationDeltaWorkingState,
  type SessionProjectionState,
  applyConversationDeltaWork,
  createEmptySessionProjection,
} from "../data/conversationProjectionStore";
import type { ConversationProjectionView } from "../data/useConversationProjection";
import type { ConversationFrame } from "../protocol/delta";
import {
  type ConversationRow,
  compareConversationRows,
  isTerminalRowStatus,
} from "../protocol/rows";
import { buildTurnRenderUnits } from "../render/buildTurnRenderUnits";
import type { ReplayTimelineEvent } from "./replayScript";

const EMPTY_LOADING_TURN_IDS: ReadonlySet<string> = new Set();
const noop = () => undefined;
const noopAsync = async () => undefined;

export function createReplaySessionState(
  sessionId: string,
  instanceId: string
): SessionProjectionState {
  return {
    ...createEmptySessionProjection(sessionId),
    logEpoch: `replay:${instanceId}:${sessionId}`,
    connection: "live",
    activeConsumers: 1,
    lastAccessAt: Date.now(),
  };
}

function nextRevision(current: number | undefined): number {
  return (current ?? 0) + 1;
}

export function applyReplayEventToState(
  current: SessionProjectionState,
  event: ReplayTimelineEvent
): SessionProjectionState {
  if (event.kind === "delta") {
    const working: ConversationDeltaWorkingState = {
      seq: current.seq,
      rowsById: { ...current.rowsById },
      status: current.status,
      state: current.state,
      turnRevisions: { ...current.turnRevisions },
    };
    const frame: ConversationFrame = {
      protocolVersion: "3.0",
      frameType: "delta",
      topic: "conversation",
      sessionId: current.sessionId,
      logEpoch: current.logEpoch,
      seq: current.seq + 1,
      sentAt: new Date().toISOString(),
      payload: event.delta,
    };
    if (!applyConversationDeltaWork(working, frame, event.delta)) {
      return current;
    }
    return {
      ...current,
      seq: working.seq,
      watermark: Math.max(current.watermark, working.seq),
      status: working.status,
      state: working.state,
      rowsById: working.rowsById,
      turnRevisions: working.turnRevisions,
      lastAccessAt: Date.now(),
    };
  }

  const rowsById: Record<string, ConversationRow> = {};
  const turnRevisions = { ...current.turnRevisions };
  for (const row of event.snapshot.rows) {
    rowsById[row.rowId] = row;
    const turnId = row.turnId || row.runId || "turn:unknown";
    turnRevisions[turnId] = nextRevision(turnRevisions[turnId]);
  }
  return {
    ...current,
    seq: current.seq + 1,
    watermark: Math.max(current.watermark, current.seq + 1),
    status: event.snapshot.status,
    state: event.snapshot.state ?? current.state,
    rowsById,
    turnRevisions,
    latestRequestId:
      event.snapshot.latestRequestId ?? current.latestRequestId,
    lastAccessAt: Date.now(),
  };
}

export function buildReplayProjectionView(
  sessionId: string,
  state: SessionProjectionState
): ConversationProjectionView {
  const rows = Object.values(state.rowsById).sort(compareConversationRows);
  const turns = buildTurnRenderUnits(rows, {
    revisions: state.turnRevisions,
    namespace: `replay:${sessionId}`,
  });
  return {
    sessionId,
    rows,
    turns,
    state,
    sessionState: state.state,
    ready: true,
    hasRows: rows.length > 0,
    streaming: rows.some((row) => !isTerminalRowStatus(row.status)),
    connection: "live",
    error: null,
    hasOlder: false,
    loadingOlder: false,
    reload: noop,
    loadOlder: noop,
    loadingTurnIds: EMPTY_LOADING_TURN_IDS,
    loadTurnRows: noopAsync,
  };
}
