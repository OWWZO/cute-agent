import {
  type ConversationRowStatus,
  type ConversationSnapshot,
  isConversationRowStatus,
  normalizeConversationSessionState,
} from "../protocol/rows";
import { normalizeConversationSnapshot } from "../protocol/snapshot";

export type TurnReplayMeta = {
  truncated: boolean;
  omittedSubSessionIds: string[];
  missingSubSessionIds: string[];
};

export type TurnReplaySubSession = {
  childSessionId: string;
  childRequestId: string | null;
  parentToolCallId: string | null;
  subAgentType: string | null;
  description: string | null;
  status: ConversationRowStatus;
  snapshot: ConversationSnapshot;
  subSessions: TurnReplaySubSession[];
};

export type TurnReplayBundle = {
  protocolVersion: string;
  sessionId: string;
  turnId: string;
  requestId: string | null;
  root: ConversationSnapshot;
  subSessions: TurnReplaySubSession[];
  meta: TurnReplayMeta;
};

export type ReplayTreeNode = {
  sessionId: string;
  requestId: string | null;
  parentToolCallId: string | null;
  subAgentType: string | null;
  description: string | null;
  status: ConversationRowStatus;
  snapshot: ConversationSnapshot;
  children: ReplayTreeNode[];
};

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function textValue(value: unknown): string | null {
  if (typeof value !== "string") {
    return null;
  }
  const trimmed = value.trim();
  return trimmed ? trimmed : null;
}

function stringList(value: unknown): string[] {
  if (!Array.isArray(value)) {
    return [];
  }
  const result: string[] = [];
  for (const item of value) {
    if (typeof item === "string" && item.trim()) {
      result.push(item.trim());
    }
  }
  return result;
}

function normalizeSubSession(raw: unknown): TurnReplaySubSession | null {
  const source = asRecord(raw);
  if (!source) {
    return null;
  }
  const childSessionId = textValue(source.childSessionId);
  if (!childSessionId) {
    return null;
  }
  const snapshotRaw =
    asRecord(source.snapshot) ??
    ({
      sessionId: childSessionId,
      rows: source.rows,
      state: source.state ?? normalizeConversationSessionState(source.sessionState),
      status: source.status,
    } as Record<string, unknown>);
  const snapshot = normalizeConversationSnapshot(snapshotRaw);
  if (!snapshot) {
    return null;
  }
  snapshot.sessionId = childSessionId;
  const subSessions: TurnReplaySubSession[] = [];
  if (Array.isArray(source.subSessions)) {
    for (const item of source.subSessions) {
      const child = normalizeSubSession(item);
      if (child) {
        subSessions.push(child);
      }
    }
  }
  const status = isConversationRowStatus(source.status)
    ? source.status
    : snapshot.status;
  return {
    childSessionId,
    childRequestId: textValue(source.childRequestId),
    parentToolCallId: textValue(source.parentToolCallId),
    subAgentType: textValue(source.subAgentType),
    description: textValue(source.description),
    status,
    snapshot,
    subSessions,
  };
}

export function normalizeTurnReplayBundle(raw: unknown): TurnReplayBundle | null {
  const source = asRecord(raw);
  if (!source) {
    return null;
  }
  const root = normalizeConversationSnapshot(source.root);
  if (!root) {
    return null;
  }
  const sessionId = textValue(source.sessionId) ?? root.sessionId;
  const turnId = textValue(source.turnId);
  if (!sessionId || !turnId) {
    return null;
  }
  root.sessionId = sessionId;

  const subSessions: TurnReplaySubSession[] = [];
  if (Array.isArray(source.subSessions)) {
    for (const item of source.subSessions) {
      const child = normalizeSubSession(item);
      if (child) {
        subSessions.push(child);
      }
    }
  }
  const metaSource = asRecord(source.meta) ?? {};
  return {
    protocolVersion:
      textValue(source.protocolVersion) ?? root.rows[0]?.protocolVersion ?? "3.0",
    sessionId,
    turnId,
    requestId: textValue(source.requestId) ?? root.latestRequestId ?? null,
    root,
    subSessions,
    meta: {
      truncated: metaSource.truncated === true,
      omittedSubSessionIds: stringList(metaSource.omittedSubSessionIds),
      missingSubSessionIds: stringList(metaSource.missingSubSessionIds),
    },
  };
}

export function buildReplayTree(bundle: TurnReplayBundle): ReplayTreeNode {
  const convert = (node: TurnReplaySubSession): ReplayTreeNode => ({
    sessionId: node.childSessionId,
    requestId: node.childRequestId,
    parentToolCallId: node.parentToolCallId,
    subAgentType: node.subAgentType,
    description: node.description,
    status: node.status,
    snapshot: node.snapshot,
    children: node.subSessions.map(convert),
  });
  return {
    sessionId: bundle.sessionId,
    requestId: bundle.requestId,
    parentToolCallId: null,
    subAgentType: null,
    description: null,
    status: bundle.root.status,
    snapshot: bundle.root,
    children: bundle.subSessions.map(convert),
  };
}
