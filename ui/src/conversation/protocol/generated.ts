/**
 * 本文件由 ui/scripts/generate-conversation-protocol.mjs 从 Java DTO 生成，
 * 请勿手改。改协议先改 Java，再跑 `pnpm protocol:generate`；
 * CI 的 `pnpm protocol:check` 会校验本文件与 Java 源一致。
 *
 * 真相源：
 *   Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationFrame.java
 *   Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationDelta.java
 *   Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSnapshot.java
 *   Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSessionState.java
 *   Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationFramePayload.java
 *   Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRow.java
 *   Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowKind.java
 *   Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowStatus.java
 *   Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowPayload.java
 *   Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsageBreakdownItem.java
 */

export const CONVERSATION_PROTOCOL_VERSION = "3.0";
export const CONVERSATION_PROTOCOL_MAJOR = 3;

export const CONVERSATION_FRAME_TYPES = [
  "hello",
  "snapshot",
  "delta",
  "heartbeat",
  "notice",
  "error",
] as const;
export type ConversationFrameType =
  (typeof CONVERSATION_FRAME_TYPES)[number];

export const CONVERSATION_DELTA_OPS = [
  "upsertRow",
  "appendText",
  "updateStatus",
  "removeRow",
  "updateState",
] as const;
export type ConversationDeltaOp =
  (typeof CONVERSATION_DELTA_OPS)[number];

export const CONVERSATION_ROW_KINDS = [
  "turnHeader",
  "userInput",
  "assistantText",
  "reasoning",
  "toolCall",
  "artifact",
  "plan",
  "hitl",
  "subagent",
  "systemNotice",
] as const;
export type ConversationRowKind =
  (typeof CONVERSATION_ROW_KINDS)[number];

export const CONVERSATION_ROW_STATUSES = [
  "RUNNING",
  "WAITING_INPUT",
  "COMPLETED",
  "FAILED",
  "CANCELLED",
] as const;
export type ConversationRowStatus =
  (typeof CONVERSATION_ROW_STATUSES)[number];

/** 各 wire 形状的字段清单（声明序）。前端手写富类型的键必须落在清单内。 */
export const CONVERSATION_WIRE_FIELDS = {
  "frame": [
    "protocolVersion",
    "frameType",
    "topic",
    "sessionId",
    "logEpoch",
    "seq",
    "fromSeq",
    "toSeq",
    "sentAt",
    "payload"
  ],
  "delta": [
    "op",
    "row",
    "rowId",
    "text",
    "field",
    "inputTruncated",
    "inputLength",
    "inputBodyLength",
    "inputLineCount",
    "status",
    "state"
  ],
  "snapshot": [
    "sessionId",
    "logEpoch",
    "seq",
    "watermark",
    "status",
    "state",
    "rows",
    "hasOlder",
    "oldestCursor",
    "latestRequestId",
    "eventSeq"
  ],
  "row": [
    "protocolVersion",
    "rowId",
    "entityId",
    "sessionId",
    "runId",
    "turnId",
    "assistantResponseId",
    "kind",
    "status",
    "orderKey",
    "parentRowId",
    "createdAt",
    "updatedAt",
    "payload"
  ],
  "sessionState": [
    "control",
    "queue",
    "inputRouting",
    "pendingInteractions",
    "subagents",
    "backgroundWorks",
    "plan",
    "contextUsage"
  ],
  "sessionInputRouting": [
    "mode",
    "reasonCode",
    "queueSize"
  ],
  "sessionContextUsage": [
    "max",
    "used",
    "promptTokens",
    "completionTokens",
    "sys",
    "tools",
    "history",
    "source",
    "breakdown",
    "method",
    "confidence",
    "tokenizer"
  ],
  "sessionControl": [
    "phase",
    "canStop",
    "stopState",
    "lastError"
  ],
  "sessionQueue": [
    "items",
    "autoDrain",
    "pauseReason"
  ],
  "sessionQueueItem": [
    "itemId",
    "clientMessageId",
    "state",
    "preview",
    "createdAt",
    "canCancel",
    "canResume",
    "canRetry",
    "attemptCount",
    "lastErrorCode",
    "lastErrorMsg"
  ],
  "sessionPendingInteraction": [
    "rowId",
    "interactionType",
    "runId",
    "turnId",
    "createdAt"
  ],
  "sessionSubagents": [
    "revision",
    "childSessionIds",
    "running",
    "endedTotal",
    "degraded"
  ],
  "sessionRunningSubagent": [
    "childSessionId",
    "agentId",
    "toolCallId",
    "subagentType",
    "title",
    "summary",
    "status",
    "startedAt"
  ],
  "sessionBackgroundWork": [
    "workId",
    "kind",
    "title",
    "status",
    "startedAt",
    "endedAt",
    "cancellable",
    "blocked",
    "anchorRowId",
    "childSessionId"
  ],
  "sessionPlan": [
    "title",
    "steps",
    "status",
    "updatedAt"
  ],
  "contextUsageBreakdownItem": [
    "source",
    "chars",
    "tokens",
    "tokenMethod",
    "confidence",
    "tokenizer"
  ],
  "helloPayload": [
    "connectionId",
    "heartbeatMillis"
  ],
  "errorPayload": [
    "message",
    "code"
  ],
  "payloads": {
    "turnHeader": [
      "title",
      "startedAt",
      "state",
      "status",
      "runOutcome",
      "runKind",
      "origin",
      "originMeta",
      "closed",
      "conclusionRowId",
      "runIds",
      "toolCount",
      "stepCount",
      "hasTrajectory",
      "hasToolFailure",
      "workSegments",
      "endedAt",
      "activeMs",
      "durationMs"
    ],
    "userInput": [
      "text",
      "attachments",
      "accepted"
    ],
    "assistantText": [
      "text",
      "phase",
      "format"
    ],
    "reasoning": [
      "text"
    ],
    "toolCall": [
      "toolCallId",
      "streamToolKey",
      "toolName",
      "status",
      "inputText",
      "inputTruncated",
      "inputLength",
      "inputBodyLength",
      "inputLineCount",
      "input",
      "output",
      "error",
      "artifacts",
      "childSessionId",
      "childRequestId"
    ],
    "artifact": [
      "path",
      "title",
      "mime",
      "previewUrl",
      "downloadUrl",
      "size",
      "resourceKey",
      "toolName",
      "fileListOnly"
    ],
    "plan": [
      "title",
      "stages",
      "steps",
      "stepStatus",
      "text"
    ],
    "hitl": [
      "interactionType",
      "prompt",
      "options",
      "questionId",
      "questions",
      "answers",
      "controlId",
      "reason",
      "streamUrl",
      "sessionId",
      "approvalId",
      "planContent",
      "planFilePath",
      "approved",
      "feedback",
      "hitlStatus",
      "resolved"
    ],
    "subagent": [
      "childSessionId",
      "childRequestId",
      "input",
      "agentId",
      "agentName",
      "description",
      "summary",
      "state",
      "subAgentPhase",
      "subAgentElapsedMs",
      "subAgentLiveText",
      "subAgentProgressLines",
      "toolCallId",
      "backgroundTaskId",
      "totalTokens",
      "errorMsg"
    ],
    "systemNotice": [
      "messageType",
      "stage",
      "level",
      "message",
      "code"
    ]
  }
} as const;

export type WireTurnHeaderPayload = {
  title?: string | null;
  startedAt?: string | null;
  state?: string | null;
  status?: string | null;
  runOutcome?: string | null;
  runKind?: string | null;
  origin?: string | null;
  originMeta?: WireTurnHeaderOriginMeta | null;
  closed?: boolean | null;
  conclusionRowId?: string | null;
  runIds?: string[] | null;
  toolCount?: number | null;
  stepCount?: number | null;
  hasTrajectory?: boolean | null;
  hasToolFailure?: boolean | null;
  workSegments?: WireTurnWorkSegmentPayload[] | null;
  endedAt?: string | null;
  activeMs?: number | null;
  durationMs?: number | null;
};

export type WireTurnWorkSegmentPayload = {
  runId?: string | null;
  state?: string | null;
  startedAt?: string | null;
  endedAt?: string | null;
};

export type WireTurnHeaderOriginMeta = {
  backgroundSource?: string | null;
  workId?: string | null;
  title?: string | null;
};

export type WireUserInputPayload = {
  text?: string | null;
  attachments?: WireUserInputAttachment[] | null;
  accepted?: boolean | null;
};

export type WireUserInputAttachment = {
  id?: string | null;
  name?: string | null;
  url?: string | null;
  previewUrl?: string | null;
  downloadUrl?: string | null;
  type?: string | null;
  size?: number | null;
  relativePath?: string | null;
};

export type WireAssistantTextPayload = {
  text?: string | null;
  phase?: string | null;
  format?: string | null;
};

export type WireReasoningPayload = {
  text?: string | null;
};

export type WireToolCallPayload = {
  toolCallId?: string | null;
  streamToolKey?: string | null;
  toolName?: string | null;
  status?: string | null;
  inputText?: string | null;
  inputTruncated?: boolean | null;
  inputLength?: number | null;
  inputBodyLength?: number | null;
  inputLineCount?: number | null;
  input?: unknown | null;
  output?: WireToolCallOutput | null;
  error?: WireToolCallError | null;
  artifacts?: unknown | null;
  childSessionId?: string | null;
  childRequestId?: string | null;
};

export type WireToolCallOutput = {
  text?: string | null;
  display?: unknown | null;
  truncated?: boolean | null;
};

export type WireToolCallError = {
  code?: string | null;
  message?: string | null;
};

export type WireSubagentPayload = {
  childSessionId?: string | null;
  childRequestId?: string | null;
  input?: unknown | null;
  agentId?: string | null;
  agentName?: string | null;
  description?: string | null;
  summary?: string | null;
  state?: string | null;
  subAgentPhase?: string | null;
  subAgentElapsedMs?: number | null;
  subAgentLiveText?: string | null;
  subAgentProgressLines?: string[] | null;
  toolCallId?: string | null;
  backgroundTaskId?: string | null;
  totalTokens?: number | null;
  errorMsg?: string | null;
};

export type WireArtifactPayload = {
  path?: string | null;
  title?: string | null;
  mime?: string | null;
  previewUrl?: string | null;
  downloadUrl?: string | null;
  size?: number | null;
  resourceKey?: string | null;
  toolName?: string | null;
  fileListOnly?: boolean | null;
};

export type WireHitlPayload = {
  interactionType?: string | null;
  prompt?: string | null;
  options?: unknown | null;
  questionId?: string | null;
  questions?: unknown | null;
  answers?: unknown | null;
  controlId?: string | null;
  reason?: string | null;
  streamUrl?: string | null;
  sessionId?: string | null;
  approvalId?: string | null;
  planContent?: string | null;
  planFilePath?: string | null;
  approved?: boolean | null;
  feedback?: string | null;
  hitlStatus?: string | null;
  resolved?: boolean | null;
};

export type WirePlanPayload = {
  title?: string | null;
  stages?: unknown | null;
  steps?: unknown | null;
  stepStatus?: unknown | null;
  text?: string | null;
};

export type WireSystemNoticePayload = {
  messageType?: string | null;
  stage?: unknown | null;
  level?: string | null;
  message?: string | null;
  code?: string | null;
};

export type WireConversationRowPayload =
  | WireTurnHeaderPayload
  | WireUserInputPayload
  | WireAssistantTextPayload
  | WireReasoningPayload
  | WireToolCallPayload
  | WireArtifactPayload
  | WirePlanPayload
  | WireHitlPayload
  | WireSubagentPayload
  | WireSystemNoticePayload;

export type WireConversationRow = {
  protocolVersion?: string | null;
  rowId?: string | null;
  entityId?: string | null;
  sessionId?: string | null;
  runId?: string | null;
  turnId?: string | null;
  assistantResponseId?: string | null;
  kind?: ConversationRowKind | null;
  status?: ConversationRowStatus | null;
  orderKey: number;
  parentRowId?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
  payload: WireConversationRowPayload;
};

export type WireContextUsageBreakdownItem = {
  source?: string | null;
  chars: number;
  tokens: number;
  tokenMethod?: string | null;
  confidence?: string | null;
  tokenizer?: string | null;
};

export type WireConversationSessionInputRouting = {
  mode?: string | null;
  reasonCode?: string | null;
  queueSize?: number | null;
};

export type WireConversationSessionContextUsage = {
  max?: number | null;
  used?: number | null;
  promptTokens?: number | null;
  completionTokens?: number | null;
  sys?: number | null;
  tools?: number | null;
  history?: number | null;
  source?: string | null;
  breakdown?: WireContextUsageBreakdownItem[] | null;
  method?: string | null;
  confidence?: string | null;
  tokenizer?: string | null;
};

export type WireConversationSessionControl = {
  phase?: string | null;
  canStop: boolean;
  stopState?: string | null;
  lastError?: string | null;
};

export type WireConversationSessionQueue = {
  items?: WireConversationSessionQueueItem[] | null;
  autoDrain: boolean;
  pauseReason?: string | null;
};

export type WireConversationSessionQueueItem = {
  itemId?: string | null;
  clientMessageId?: string | null;
  state?: string | null;
  preview?: string | null;
  createdAt?: string | null;
  canCancel: boolean;
  canResume: boolean;
  canRetry: boolean;
  attemptCount?: number | null;
  lastErrorCode?: string | null;
  lastErrorMsg?: string | null;
};

export type WireConversationSessionPendingInteraction = {
  rowId?: string | null;
  interactionType?: string | null;
  runId?: string | null;
  turnId?: string | null;
  createdAt?: string | null;
};

export type WireConversationSessionSubagents = {
  revision: number;
  childSessionIds?: string[] | null;
  running?: WireConversationSessionRunningSubagent[] | null;
  endedTotal: number;
  degraded: boolean;
};

export type WireConversationSessionRunningSubagent = {
  childSessionId?: string | null;
  agentId?: string | null;
  toolCallId?: string | null;
  subagentType?: string | null;
  title?: string | null;
  summary?: string | null;
  status?: string | null;
  startedAt?: string | null;
};

export type WireConversationSessionBackgroundWork = {
  workId?: string | null;
  kind?: string | null;
  title?: string | null;
  status?: string | null;
  startedAt?: string | null;
  endedAt?: string | null;
  cancellable?: boolean | null;
  blocked?: boolean | null;
  anchorRowId?: string | null;
  childSessionId?: string | null;
};

export type WireConversationSessionPlan = {
  title?: string | null;
  steps?: unknown[] | null;
  status?: string | null;
  updatedAt?: string | null;
};

export type WireConversationSessionState = {
  control?: WireConversationSessionControl | null;
  queue?: WireConversationSessionQueue | null;
  inputRouting?: WireConversationSessionInputRouting | null;
  pendingInteractions?: WireConversationSessionPendingInteraction[] | null;
  subagents?: WireConversationSessionSubagents | null;
  backgroundWorks?: WireConversationSessionBackgroundWork[] | null;
  plan?: WireConversationSessionPlan | null;
  contextUsage?: WireConversationSessionContextUsage | null;
};

export type WireConversationSnapshot = {
  sessionId?: string | null;
  logEpoch?: string | null;
  seq: number;
  watermark: number;
  status?: ConversationRowStatus | null;
  state?: WireConversationSessionState | null;
  rows?: WireConversationRow[] | null;
  hasOlder: boolean;
  oldestCursor?: string | null;
  latestRequestId?: string | null;
  eventSeq: number;
};

export type WireConversationDelta = {
  op: ConversationDeltaOp;
  row?: WireConversationRow | null;
  rowId?: string | null;
  text?: string | null;
  field?: string | null;
  inputTruncated?: boolean | null;
  inputLength?: number | null;
  inputBodyLength?: number | null;
  inputLineCount?: number | null;
  status?: ConversationRowStatus | null;
  state?: WireConversationSessionState | null;
};

export type WireConversationHelloPayload = {
  connectionId?: string | null;
  heartbeatMillis: number;
};

export type WireConversationErrorPayload = {
  message?: string | null;
  code?: string | null;
};

export type WireConversationFrame = {
  protocolVersion?: string | null;
  frameType: ConversationFrameType;
  topic?: string | null;
  sessionId?: string | null;
  logEpoch?: string | null;
  seq: number;
  fromSeq?: number | null;
  toSeq?: number | null;
  sentAt?: string | null;
  payload: unknown;
};
