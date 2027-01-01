/**
 * 会话展示行 wire v1。
 *
 * 前端只消费这里定义的结构：一行必须自包含，不允许再读另一行或原始 SSE 帧
 * 来补事实。未知 kind 一律降级为 systemNotice，未知字段直接忽略。
 */

import {
  CONVERSATION_PROTOCOL_MAJOR,
  CONVERSATION_PROTOCOL_VERSION,
  CONVERSATION_ROW_KINDS,
  CONVERSATION_ROW_STATUSES,
  CONVERSATION_WIRE_FIELDS,
  type ConversationRowKind,
  type ConversationRowStatus,
} from "./generated";

// 协议版本与行 kind/status 枚举由 Java DTO 单源生成（generated.ts），
// 这里只转出口保持既有 import 路径不变，不再手写第二份。
export {
  CONVERSATION_PROTOCOL_MAJOR,
  CONVERSATION_PROTOCOL_VERSION,
  CONVERSATION_ROW_KINDS,
  type ConversationRowKind,
  type ConversationRowStatus,
};

/**
 * 主版本相同才兼容；缺省版本按当前版本处理。
 */
export function isConversationProtocolCompatible(version: unknown): boolean {
  if (version == null || version === "") {
    return true;
  }
  if (typeof version !== "string") {
    return false;
  }
  const value = version.trim();
  if (!value) {
    return true;
  }
  const major = value.split(".", 1)[0];
  if (!/^\d+$/.test(major)) {
    return false;
  }
  return Number(major) === CONVERSATION_PROTOCOL_MAJOR;
}

export type TurnWorkSegmentPayload = {
  runId?: string;
  state?: ConversationRowStatus;
  startedAt?: string;
  endedAt?: string;
};

export type TurnHeaderOrigin = "userInput" | "backgroundResult";

export type TurnHeaderOriginMeta = {
  backgroundSource: "subagent" | "bash" | "generic";
  workId: string;
  title: string;
};

export type TurnHeaderPayload = {
  title?: string;
  startedAt?: string;
  state?: ConversationRowStatus;
  status?: ConversationRowStatus;
  runOutcome?: string;
  runKind?: string;
  origin?: TurnHeaderOrigin;
  originMeta?: TurnHeaderOriginMeta;
  runIds?: string[];
  /** 轮次是否已收口；由服务端给出，前端不得自行推断。 */
  closed?: boolean;
  /** 本轮唯一终答行；closed=false 或没有可展示终答时为空。 */
  conclusionRowId?: string | null;
  toolCount?: number;
  stepCount?: number;
  hasTrajectory?: boolean;
  /** 本轮有工具失败（被终答吸收时 run 仍 success）；标题追加失败提示用。 */
  hasToolFailure?: boolean;
  workSegments?: TurnWorkSegmentPayload[];
  endedAt?: string;
  activeMs?: number;
  durationMs?: number;
};

export type RunningSubagentStatus = "running" | "waiting" | "blocked";

export type RunningSubagent = {
  childSessionId: string;
  agentId?: string;
  toolCallId?: string;
  subagentType: string;
  title: string;
  summary?: string;
  status: RunningSubagentStatus;
  startedAt?: string;
};

export type SubagentRoster = {
  revision: number;
  childSessionIds: string[];
  running: RunningSubagent[];
  endedTotal: number;
  degraded?: boolean;
};

export type BackgroundWorkKind = "subagent" | "bash" | "generic";
export type BackgroundWorkStatus =
  | "running"
  | "resultPending"
  | "failed"
  | "cancelled";

export type BackgroundWork = {
  workId: string;
  kind: BackgroundWorkKind;
  title: string;
  status: BackgroundWorkStatus;
  startedAt?: string;
  endedAt?: string;
  cancellable?: boolean;
  blocked?: boolean;
  anchorRowId?: string | null;
  childSessionId?: string;
};

export type UserInputAttachment = {
  id?: string;
  name?: string;
  url?: string;
  previewUrl?: string;
  downloadUrl?: string;
  type?: string;
  size?: number;
  relativePath?: string;
};

export type UserInputPayload = {
  text?: string;
  attachments?: UserInputAttachment[];
  accepted?: boolean;
  /** 提交这条消息的客户端命令身份；用于回收乐观占位，不是服务端必填字段。 */
  sourceCommandId?: string;
  /** 服务端快照尚未确认时由前端合成的临时行。 */
  provisional?: boolean;
};

export type AssistantTextPayload = {
  text?: string;
  phase?: string;
  format?: string;
};

export type ReasoningPayload = {
  text?: string;
};

export type ToolCallStatus =
  | "inputStreaming"
  | "pendingApproval"
  | "running"
  | "success"
  | "error"
  | "cancelled";

export type ToolDisplayFile = {
  name?: string;
  path?: string;
  relativePath?: string;
  mime?: string;
  size?: number;
  url?: string;
};

export type BrowserStep = {
  goal?: string;
  status?: string;
};

export type DeepSearchChapter = {
  chapterId?: string;
  title?: string;
  summary?: string;
  iterations?: DeepSearchIteration[];
  stopReason?: string;
  summaryVersion?: number;
};

export type DeepSearchIteration = {
  round?: number;
  sufficient?: boolean;
  gaps?: string[];
  queries?: string[];
  addedSources?: { id?: string; title?: string; url?: string }[];
  droppedSourceIds?: string[];
  applied?: boolean;
  baseVersion?: number;
  summaryVersion?: number;
  ops?: {
    action?: string;
    reason?: string;
    before?: string;
    after?: string;
  }[];
};

export type DeepSearchSource = {
  title?: string;
  link?: string;
  summary?: string;
  faviconUrl?: string;
  publishedDate?: string;
  author?: string;
};

export type TodoStepDisplay = {
  id?: string;
  title?: string;
  status: "pending" | "in_progress" | "completed";
};

export type AskQuestionDisplay = {
  id?: string;
  question?: string;
  answer?: string;
};

export type ToolListItemDisplay = {
  title?: string;
  subtitle?: string;
  description?: string;
  status?: string;
  meta?: string;
};

export type SchemaColumnDisplay = {
  id?: string;
  name?: string;
  type?: string;
  metric?: boolean;
  formula?: string;
  timeField?: boolean;
  comment?: string;
};

export type SchemaMetricDisplay = {
  code?: string;
  name?: string;
  formula?: string;
};

export type KeyValueFieldDisplay = {
  label?: string;
  value?: string;
  mono?: boolean;
  tone?: "success" | "warning" | "danger";
};

export type TableColumnDisplay = {
  name?: string;
  type?: string;
};

export type SchemaModelDisplay = {
  code?: string;
  name?: string;
  columns?: SchemaColumnDisplay[];
  metrics?: SchemaMetricDisplay[];
  joinHints?: string[];
  defaultFilters?: string[];
};

/**
 * 工具卡展示事实的唯一判别联合。
 *
 * <p>`display` 只服务前端卡片，不是模型返回值，也不是账本原文。
 * 未知 `kind` 在边界归一化为 `text`，未知字段直接丢弃。</p>
 */
export type ToolDisplay =
  | {
      kind: "text";
      summary?: string;
      text?: string;
    }
  | {
      kind: "list";
      summary?: string;
      emptyText?: string;
      hint?: string;
      items?: ToolListItemDisplay[];
      truncated?: boolean;
    }
  | {
      kind: "schema";
      summary?: string;
      models?: SchemaModelDisplay[];
      missing?: string[];
      hint?: string;
    }
  | {
      kind: "describe";
      name?: string;
      source?: string;
      sourceName?: string;
      description?: string;
      parameters?: unknown;
    }
  | {
      kind: "keyvalue";
      summary?: string;
      fields?: KeyValueFieldDisplay[];
      note?: string;
    }
  | {
      kind: "table";
      summary?: string;
      columns?: TableColumnDisplay[];
      rows?: string[][];
      rowCount?: number;
      truncated?: boolean;
      file?: ToolDisplayFile;
      hint?: string;
      planRows?: string[];
    }
  | {
      kind: "exec_command";
      command?: string;
      output?: string;
      sessionId?: string;
      status?: string;
      exitCode?: number;
      cwd?: string;
      tty?: boolean;
      truncated?: boolean;
      bufferTruncated?: boolean;
    }
  | {
      kind: "write_stdin";
      sessionId?: string;
      commandId?: string;
      chars?: string;
      output?: string;
      status?: string;
      exitCode?: number;
      truncated?: boolean;
      bufferTruncated?: boolean;
    }
  | {
      kind: "code_execution";
      source?: string;
      workspaceFile?: string;
      stdout?: string;
      stderr?: string;
      result?: string;
      status?: string;
      truncated?: boolean;
      exitCode?: number;
    }
  | {
      kind: "code_mode";
      source?: string;
      workspaceFile?: string;
      result?: string;
      logs?: string;
      toolCalls?: number;
      failedCalls?: number;
      status?: string;
      truncated?: boolean;
    }
  | {
      kind: "host_cli";
      tool?: string;
      args?: string[];
      stdout?: string;
      stderr?: string;
      exitCode?: number;
      status?: string;
      truncated?: boolean;
    }
  | {
      kind: "search";
      mode: "list" | "find";
      query?: string;
      path?: string;
      /** 结构化结果条目；undefined = 结果未回/旧帧，[] = 确实无匹配。 */
      items?: {
        path?: string;
        line?: number;
        text?: string;
        type?: string;
        bytes?: number;
        count?: number;
      }[];
      totalCount?: number;
      matchCount?: number;
      truncated?: boolean;
    }
  | {
      kind: "web_search";
      query?: string;
      durationSec?: number;
      hits?: {
        title?: string;
        url?: string;
        domain?: string;
        faviconUrl?: string;
        publishedDate?: string;
        imageUrls?: string[];
      }[];
    }
  | {
      kind: "web_fetch";
      url?: string;
      domain?: string;
      durationMs?: number;
    }
  | {
      kind: "todo";
      steps: TodoStepDisplay[];
    }
  | {
      kind: "task_stop";
      taskId?: string;
      taskType?: string;
      command?: string;
      message?: string;
      truncated?: boolean;
    }
  | {
      kind: "message";
      to?: string;
      summary?: string;
      message?: string;
      status?: string;
      error?: string;
      resultMessage?: string;
    }
  | {
      kind: "plan_guidance";
      markdown?: string;
    }
  | {
      kind: "plan";
      markdown?: string;
      planFilePath?: string;
    }
  | {
      kind: "ask_user";
      questions: AskQuestionDisplay[];
      autoContinued?: boolean;
    }
  | {
      kind: "skill";
      name?: string;
      args?: string;
      output?: string;
      truncated?: boolean;
    }
  | {
      kind: "file_diff";
      path?: string;
      additions?: number;
      deletions?: number;
      patch?: string;
      truncated?: boolean;
    }
  | {
      kind: "read";
      path?: string;
      snippet?: string;
      notice?: string;
    }
  | {
      kind: "browser";
      url?: string;
      title?: string;
      summary?: string;
      command?: string;
      output?: string;
      steps?: BrowserStep[];
    }
  | {
      kind: "deep_search";
      query?: string;
      stage?: "extend" | "search" | "chapter_summary" | "report";
      queries?: string[];
      chapters?: DeepSearchChapter[];
      sources?: DeepSearchSource[];
      answer?: string;
      chapterStreaming?: boolean;
    }
  | {
      kind: "agent";
      agentId?: string;
      childSessionId?: string;
      status?: "running" | "waiting" | "completed" | "failed" | "cancelled";
      summary?: string;
      activity?: string[];
      totalTokens?: number;
    }
  | {
      kind: "artifacts";
      summary?: string;
      files?: ToolDisplayFile[];
      text?: string;
      parameters?: unknown;
    }
  | {
      kind: "mcp";
      serverName?: string;
      toolName?: string;
      description?: string;
      parameters?: unknown;
      result?: string;
      progressText?: string;
      progressPercent?: number;
      truncated?: boolean;
    };

export type ToolCallPayload = {
  toolCallId?: string;
  streamToolKey?: string;
  toolName?: string;
  status?: ToolCallStatus;
  /** 流式参数原文（头+尾窗口）；终态后再写完整 `input`。 */
  inputText?: string;
  /** 入参窗口是否截断了中间部分（与 output.truncated 不是一回事）。 */
  inputTruncated?: boolean;
  /** 未截断的原始参数长度；窗口冻结后计数靠它继续增长。 */
  inputLength?: number;
  /** 后端已解码正文长度。 */
  inputBodyLength?: number;
  /** 后端已解码正文行数。 */
  inputLineCount?: number;
  input?: unknown;
  output?: {
    text?: string;
    display?: ToolDisplay;
    truncated?: boolean;
  };
  error?: {
    code?: string;
    message?: string;
  };
  artifacts?: ToolDisplayFile[];
  childSessionId?: string;
  childRequestId?: string;
};

export type ArtifactPayload = {
  path?: string;
  title?: string;
  mime?: string;
  previewUrl?: string;
  downloadUrl?: string;
  size?: number;
  resourceKey?: string;
  toolName?: string;
  fileListOnly?: boolean;
};

export type PlanPayload = {
  title?: string;
  /** 阶段名与步骤一一对应，由计划卡解释。 */
  stages?: unknown;
  /** 计划步骤是自由结构，由计划卡解释。 */
  steps?: unknown;
  /** 每步状态（completed/in_progress/not_started），与 steps 同序。 */
  stepStatus?: unknown;
  text?: string;
};

export type HitlPayload = {
  interactionType?: string;
  prompt?: string;
  options?: unknown;
  questionId?: string;
  questions?: unknown;
  answers?: unknown;
  controlId?: string;
  reason?: string;
  streamUrl?: string;
  sessionId?: string;
  approvalId?: string;
  toolCallId?: string;
  planContent?: string;
  editedPlanContent?: string;
  planFilePath?: string;
  approved?: boolean;
  feedback?: string;
  hitlStatus?: string;
  resolved?: boolean;
};

export type SubagentPayload = {
  childSessionId?: string;
  childRequestId?: string;
  input?: unknown;
  agentId?: string;
  agentName?: string;
  description?: string;
  summary?: string;
  state?: string;
  subAgentPhase?: string;
  subAgentElapsedMs?: number;
  subAgentLiveText?: string;
  subAgentProgressLines?: string[];
  toolCallId?: string;
  backgroundTaskId?: string;
  totalTokens?: number;
  errorMsg?: string;
};

export type SystemNoticePayload = {
  messageType?: string;
  stage?: unknown;
  level?: string;
  message?: string;
  code?: string;
  /** 未知 kind 降级时保留原始值，仅用于排障。 */
  unknownKind?: string | null;
};

export type ConversationRowPayloadByKind = {
  turnHeader: TurnHeaderPayload;
  userInput: UserInputPayload;
  assistantText: AssistantTextPayload;
  reasoning: ReasoningPayload;
  toolCall: ToolCallPayload;
  artifact: ArtifactPayload;
  plan: PlanPayload;
  hitl: HitlPayload;
  subagent: SubagentPayload;
  systemNotice: SystemNoticePayload;
};

export type ConversationRowBase = {
  protocolVersion: string;
  rowId: string;
  entityId: string;
  sessionId: string;
  runId: string;
  turnId: string;
  assistantResponseId?: string | null;
  status: ConversationRowStatus;
  orderKey: number;
  parentRowId?: string | null;
  createdAt: string;
  updatedAt: string;
};

export type ConversationRowOf<
  K extends ConversationRowKind,
  P,
> = ConversationRowBase & { kind: K; payload: P };

export type ConversationRow =
  | ConversationRowOf<"turnHeader", TurnHeaderPayload>
  | ConversationRowOf<"userInput", UserInputPayload>
  | ConversationRowOf<"assistantText", AssistantTextPayload>
  | ConversationRowOf<"reasoning", ReasoningPayload>
  | ConversationRowOf<"toolCall", ToolCallPayload>
  | ConversationRowOf<"artifact", ArtifactPayload>
  | ConversationRowOf<"plan", PlanPayload>
  | ConversationRowOf<"hitl", HitlPayload>
  | ConversationRowOf<"subagent", SubagentPayload>
  | ConversationRowOf<"systemNotice", SystemNoticePayload>;

export const CONVERSATION_CONTROL_PHASES = [
  "idle",
  "running",
  "waitingInput",
  "completed",
  "failed",
  "cancelled",
] as const;

export type ConversationControlPhase =
  (typeof CONVERSATION_CONTROL_PHASES)[number];

export const CONVERSATION_STOP_STATES = [
  "idle",
  "stoppable",
  "stopped",
] as const;

export type ConversationStopState =
  (typeof CONVERSATION_STOP_STATES)[number];

export const CONVERSATION_QUEUE_ITEM_STATES = [
  "PENDING",
  "CLAIMED",
  "HELD",
  "FAILED",
] as const;

export type ConversationQueueItemState =
  (typeof CONVERSATION_QUEUE_ITEM_STATES)[number];

export type ConversationQueueItem = {
  itemId: string;
  clientMessageId: string | null;
  state: ConversationQueueItemState;
  preview: string;
  createdAt: string;
  canCancel: boolean;
  canResume: boolean;
  canRetry: boolean;
  attemptCount: number;
  lastErrorCode: string | null;
  lastErrorMsg: string | null;
};

export type ConversationSessionState = {
  control: {
    phase: ConversationControlPhase;
    canStop: boolean;
    stopState: ConversationStopState;
    lastError: string | null;
  };
  queue: {
    items: ConversationQueueItem[];
    autoDrain: boolean;
    pauseReason: string | null;
  };
  /**
   * 服务端裁决的入站路由；旧服务端没有该字段时为 null。
   * 客户端只读它决定“要不要先问用户”，不再自行判断 inject。
   */
  inputRouting: {
    mode: "startNow" | "enqueue" | "guide" | "reject" | "choice";
    reasonCode: string | null;
    queueSize: number;
  } | null;
  pendingInteractions: Array<{
    rowId: string;
    interactionType: string;
    runId: string;
    turnId: string;
    createdAt: string;
  }>;
  subagents: SubagentRoster;
  backgroundWorks: BackgroundWork[];
  plan: {
    title: string;
    steps: unknown[];
    status: string;
    updatedAt: string;
  } | null;
  contextUsage: ConversationContextUsage | null;
};

export type ConversationContextUsage = {
  max: number;
  used: number;
  promptTokens?: number;
  completionTokens?: number;
  sys?: number;
  tools?: number;
  history?: number;
  breakdown?: ConversationContextUsageBreakdownItem[];
  method?: string;
  confidence?: string;
  tokenizer?: string;
  source?: "estimate" | "measured";
};

export type ConversationContextUsageBreakdownItem = {
  source: string;
  chars: number;
  tokens: number;
  tokenMethod?: string;
  confidence?: string;
  tokenizer?: string;
};

export type ConversationSnapshot = {
  sessionId: string;
  logEpoch: string;
  seq: number;
  watermark: number;
  status: ConversationRowStatus;
  state?: ConversationSessionState | null;
  rows: ConversationRow[];
  hasOlder: boolean;
  /** 只有 hasOlder=true 时存在，用于请求更早一页。 */
  oldestCursor?: string | null;
  latestRequestId?: string | null;
  /**
   * timeline 事件水位（runtime_events.event_seq，spec 034 第 5 批）。
   * 与 seq 是不同序号空间；旧服务端缺失时为 undefined。
   */
  eventSeq?: number;
};

/**
 * 手写富类型与 Java wire 字段清单的键对齐断言：Java 改字段名并重新
 * 生成后，这里没跟上的键会让 tsc 当场报错（报错信息即漂移的键名）。
 * 前端自有键（乐观占位、未知 kind 排障）在断言里显式豁免。
 */
type AssertWireKeys<Keys extends string, Allowed extends string> =
  Exclude<Keys, Allowed> extends never ? true : Exclude<Keys, Allowed>;
type CheckWireKeys<T extends true> = T;
type WireFields = typeof CONVERSATION_WIRE_FIELDS;

export type ConversationWireKeyChecks = [
  CheckWireKeys<AssertWireKeys<keyof ConversationRowBase, WireFields["row"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationSnapshot, WireFields["snapshot"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationSessionState, WireFields["sessionState"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationSessionState["control"], WireFields["sessionControl"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationSessionState["queue"], WireFields["sessionQueue"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationQueueItem, WireFields["sessionQueueItem"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof NonNullable<ConversationSessionState["inputRouting"]>, WireFields["sessionInputRouting"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationSessionState["pendingInteractions"][number], WireFields["sessionPendingInteraction"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof SubagentRoster, WireFields["sessionSubagents"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof RunningSubagent, WireFields["sessionRunningSubagent"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof BackgroundWork, WireFields["sessionBackgroundWork"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof NonNullable<ConversationSessionState["plan"]>, WireFields["sessionPlan"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationContextUsage, WireFields["sessionContextUsage"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ConversationContextUsageBreakdownItem, WireFields["contextUsageBreakdownItem"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof TurnHeaderPayload, WireFields["payloads"]["turnHeader"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof UserInputPayload, WireFields["payloads"]["userInput"][number] | "sourceCommandId" | "provisional">>,
  CheckWireKeys<AssertWireKeys<keyof AssistantTextPayload, WireFields["payloads"]["assistantText"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ReasoningPayload, WireFields["payloads"]["reasoning"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ToolCallPayload, WireFields["payloads"]["toolCall"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof ArtifactPayload, WireFields["payloads"]["artifact"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof PlanPayload, WireFields["payloads"]["plan"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof HitlPayload, WireFields["payloads"]["hitl"][number] | "toolCallId" | "editedPlanContent">>,
  CheckWireKeys<AssertWireKeys<keyof SubagentPayload, WireFields["payloads"]["subagent"][number]>>,
  CheckWireKeys<AssertWireKeys<keyof SystemNoticePayload, WireFields["payloads"]["systemNotice"][number] | "unknownKind">>,
];

const ROW_KIND_SET: ReadonlySet<string> = new Set(CONVERSATION_ROW_KINDS);

const ROW_STATUS_SET: ReadonlySet<string> = new Set(
  CONVERSATION_ROW_STATUSES
);

const CONTROL_PHASE_SET: ReadonlySet<string> = new Set(
  CONVERSATION_CONTROL_PHASES
);

const STOP_STATE_SET: ReadonlySet<string> = new Set(CONVERSATION_STOP_STATES);
const QUEUE_ITEM_STATE_SET: ReadonlySet<string> = new Set(
  CONVERSATION_QUEUE_ITEM_STATES
);
const INPUT_ROUTING_MODES: ReadonlySet<string> = new Set([
  "startNow",
  "enqueue",
  "guide",
  "reject",
  "choice",
]);
const TURN_HEADER_ORIGINS: ReadonlySet<string> = new Set([
  "userInput",
  "backgroundResult",
]);
const BACKGROUND_SOURCES: ReadonlySet<string> = new Set([
  "subagent",
  "bash",
  "generic",
]);
const RUNNING_SUBAGENT_STATUSES: ReadonlySet<string> = new Set([
  "running",
  "waiting",
  "blocked",
]);
const BACKGROUND_WORK_KINDS: ReadonlySet<string> = new Set([
  "subagent",
  "bash",
  "generic",
]);
const BACKGROUND_WORK_STATUSES: ReadonlySet<string> = new Set([
  "running",
  "resultPending",
  "failed",
  "cancelled",
]);

export function isConversationRowKind(value: unknown): value is ConversationRowKind {
  return typeof value === "string" && ROW_KIND_SET.has(value);
}

export function isConversationRowStatus(
  value: unknown
): value is ConversationRowStatus {
  return typeof value === "string" && ROW_STATUS_SET.has(value);
}

export function isTerminalRowStatus(status: ConversationRowStatus): boolean {
  return status === "COMPLETED" || status === "FAILED" || status === "CANCELLED";
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function asString(value: unknown, fallback = ""): string {
  return typeof value === "string" ? value : fallback;
}

function asStringList(value: unknown): string[] {
  return Array.isArray(value)
    ? value.filter(
        (item): item is string =>
          typeof item === "string" && item.trim().length > 0
      )
    : [];
}

function optionalString(value: unknown): string | undefined {
  return typeof value === "string" ? value : undefined;
}

function optionalNumber(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function optionalBoolean(value: unknown): boolean | undefined {
  return typeof value === "boolean" ? value : undefined;
}

function normalizeOriginMeta(value: unknown): TurnHeaderOriginMeta | undefined {
  const source = asRecord(value);
  if (!source) {
    return undefined;
  }
  const backgroundSource = asString(source.backgroundSource);
  const workId = asString(source.workId).trim();
  const title = asString(source.title).trim();
  if (
    !BACKGROUND_SOURCES.has(backgroundSource) ||
    !workId ||
    !title
  ) {
    return undefined;
  }
  return {
    backgroundSource: backgroundSource as TurnHeaderOriginMeta["backgroundSource"],
    workId,
    title,
  };
}

function normalizeRunningSubagents(value: unknown): RunningSubagent[] {
  if (!Array.isArray(value)) {
    return [];
  }
  const items: RunningSubagent[] = [];
  for (const raw of value) {
    const source = asRecord(raw);
    if (!source) {
      continue;
    }
    const childSessionId = asString(source.childSessionId).trim();
    const status = asString(source.status);
    if (!childSessionId || !RUNNING_SUBAGENT_STATUSES.has(status)) {
      continue;
    }
    items.push({
      childSessionId,
      agentId: optionalString(source.agentId),
      toolCallId: optionalString(source.toolCallId),
      subagentType:
        asString(source.subagentType).trim() || "general-purpose",
      title: asString(source.title).trim() || childSessionId,
      summary: optionalString(source.summary),
      status: status as RunningSubagentStatus,
      startedAt: optionalString(source.startedAt),
    });
  }
  return items;
}

function normalizeBackgroundWorks(value: unknown): BackgroundWork[] {
  if (!Array.isArray(value)) {
    return [];
  }
  const items: BackgroundWork[] = [];
  for (const raw of value) {
    const source = asRecord(raw);
    if (!source) {
      continue;
    }
    const workId = asString(source.workId).trim();
    const kind = asString(source.kind);
    const status = asString(source.status);
    if (
      !workId ||
      !BACKGROUND_WORK_KINDS.has(kind) ||
      !BACKGROUND_WORK_STATUSES.has(status)
    ) {
      continue;
    }
    items.push({
      workId,
      kind: kind as BackgroundWorkKind,
      title: asString(source.title).trim() || workId,
      status: status as BackgroundWorkStatus,
      startedAt: optionalString(source.startedAt),
      endedAt: optionalString(source.endedAt),
      cancellable: optionalBoolean(source.cancellable),
      blocked: optionalBoolean(source.blocked),
      anchorRowId:
        typeof source.anchorRowId === "string" ? source.anchorRowId : null,
      childSessionId: optionalString(source.childSessionId),
    });
  }
  return items;
}

function optionalStatus(value: unknown): ConversationRowStatus | undefined {
  return isConversationRowStatus(value) ? value : undefined;
}

function turnsSegments(value: unknown): TurnWorkSegmentPayload[] | undefined {
  if (!Array.isArray(value)) {
    return undefined;
  }
  const segments: TurnWorkSegmentPayload[] = [];
  for (const item of value) {
    const entry = asRecord(item);
    if (!entry) {
      continue;
    }
    segments.push({
      runId: optionalString(entry.runId),
      state: optionalStatus(entry.state),
      startedAt: optionalString(entry.startedAt),
      endedAt: optionalString(entry.endedAt),
    });
  }
  return segments;
}

function attachments(value: unknown): UserInputAttachment[] | undefined {
  if (!Array.isArray(value)) {
    return undefined;
  }
  const items: UserInputAttachment[] = [];
  for (const item of value) {
    const entry = asRecord(item);
    if (!entry) {
      continue;
    }
    items.push({
      id: optionalString(entry.id),
      name: optionalString(entry.name),
      url: optionalString(entry.url),
      previewUrl: optionalString(entry.previewUrl),
      downloadUrl: optionalString(entry.downloadUrl),
      type: optionalString(entry.type),
      size: optionalNumber(entry.size),
      relativePath: optionalString(entry.relativePath),
    });
  }
  return items;
}

const TOOL_DISPLAY_KINDS = new Set<string>([
  "text",
  "list",
  "schema",
  "describe",
  "keyvalue",
  "table",
  "exec_command",
  "write_stdin",
  "code_execution",
  "code_mode",
  "host_cli",
  "search",
  "web_search",
  "web_fetch",
  "todo",
  "task_stop",
  "message",
  "plan_guidance",
  "plan",
  "ask_user",
  "skill",
  "file_diff",
  "read",
  "browser",
  "deep_search",
  "agent",
  "artifacts",
  "mcp",
]);

function displayFile(value: unknown, includeUrl = false): ToolDisplayFile | null {
  const source = asRecord(value);
  if (!source) {
    return null;
  }
  const name = optionalString(source.name);
  const path = optionalString(source.path);
  const relativePath = optionalString(source.relativePath);
  if (!name && !path && !relativePath) {
    return null;
  }
  const previewUrl =
    optionalString(source.previewUrl) ??
    optionalString(source.downloadUrl) ??
    optionalString(source.domainUrl) ??
    optionalString(source.url);
  return {
    name,
    path: path ?? relativePath,
    ...(relativePath ? { relativePath } : {}),
    mime: optionalString(source.mime),
    size: optionalNumber(source.size),
    ...(includeUrl && previewUrl ? { url: previewUrl } : {}),
  };
}

function displayFiles(value: unknown, includeUrl = false): ToolDisplayFile[] | undefined {
  if (!Array.isArray(value)) {
    return undefined;
  }
  const files = value
    .map((item) => displayFile(item, includeUrl))
    .filter((file): file is ToolDisplayFile => file !== null);
  return files.length > 0 ? files : undefined;
}

function displayRecords<T>(
  value: unknown,
  map: (source: Record<string, unknown>) => T | null
): T[] | undefined {
  if (!Array.isArray(value)) {
    return undefined;
  }
  const items: T[] = [];
  for (const raw of value) {
    const source = asRecord(raw);
    if (!source) {
      continue;
    }
    const item = map(source);
    if (item) {
      items.push(item);
    }
  }
  return items.length > 0 ? items : undefined;
}

/**
 * 展示协议边界：未知 kind 降级成 text，未知字段丢弃。
 */
export function normalizeToolDisplay(value: unknown): ToolDisplay | undefined {
  const source = asRecord(value);
  if (!source) {
    return undefined;
  }
  const kind = optionalString(source.kind);
  if (!kind || !TOOL_DISPLAY_KINDS.has(kind)) {
    const text = optionalString(source.summary) ?? optionalString(source.text);
    return text ? { kind: "text", summary: text, text } : undefined;
  }
  switch (kind) {
    case "text":
      return {
        kind,
        summary: optionalString(source.summary),
        text: optionalString(source.text),
      };
    case "list":
      return {
        kind,
        summary: optionalString(source.summary),
        emptyText: optionalString(source.emptyText),
        hint: optionalString(source.hint),
        items: displayRecords(source.items, (item) => {
          const title = optionalString(item.title);
          const subtitle = optionalString(item.subtitle);
          const description = optionalString(item.description);
          const status = optionalString(item.status);
          const meta = optionalString(item.meta);
          if (!title && !subtitle && !description) {
            return null;
          }
          return { title, subtitle, description, status, meta };
        }),
        truncated: optionalBoolean(source.truncated),
      };
    case "schema":
      return {
        kind,
        summary: optionalString(source.summary),
        models: displayRecords(source.models, (model) => {
          const code = optionalString(model.code);
          const name = optionalString(model.name);
          const columns = displayRecords(model.columns, (column) => {
            const id = optionalString(column.id);
            const columnName = optionalString(column.name);
            const type = optionalString(column.type);
            const formula = optionalString(column.formula);
            const comment = optionalString(column.comment);
            if (!id && !columnName && !type) {
              return null;
            }
            return {
              id,
              name: columnName,
              type,
              metric: optionalBoolean(column.metric),
              formula,
              timeField: optionalBoolean(column.timeField),
              comment,
            };
          });
          const metrics = displayRecords(model.metrics, (metric) => {
            const metricCode = optionalString(metric.code);
            const metricName = optionalString(metric.name);
            const formula = optionalString(metric.formula);
            if (!metricCode && !metricName && !formula) {
              return null;
            }
            return { code: metricCode, name: metricName, formula };
          });
          const joinHints = Array.isArray(model.joinHints)
            ? asStringList(model.joinHints)
            : undefined;
          const defaultFilters = Array.isArray(model.defaultFilters)
            ? asStringList(model.defaultFilters)
            : undefined;
          if (!code && !name && !columns?.length && !metrics?.length) {
            return null;
          }
          return {
            code,
            name,
            columns,
            metrics,
            joinHints,
            defaultFilters,
          };
        }),
        missing: Array.isArray(source.missing)
          ? asStringList(source.missing)
          : undefined,
        hint: optionalString(source.hint),
      };
    case "describe":
      return {
        kind,
        name: optionalString(source.name),
        source: optionalString(source.source),
        sourceName: optionalString(source.sourceName),
        description: optionalString(source.description),
        parameters:
          source.parameters === undefined || source.parameters === null
            ? undefined
            : source.parameters,
      };
    case "keyvalue":
      return {
        kind,
        summary: optionalString(source.summary),
        fields: displayRecords(source.fields, (field) => {
          const label = optionalString(field.label);
          const value = optionalString(field.value);
          if (!label && !value) {
            return null;
          }
          const tone = optionalString(field.tone);
          return {
            label,
            value,
            mono: optionalBoolean(field.mono),
            tone:
              tone === "success" || tone === "warning" || tone === "danger"
                ? tone
                : undefined,
          };
        }),
        note: optionalString(source.note),
      };
    case "table": {
      const columns = displayRecords(source.columns, (column) => {
        const name = optionalString(column.name);
        const type = optionalString(column.type);
        return name || type ? { name, type } : null;
      });
      const rows = Array.isArray(source.rows)
        ? source.rows
            .filter((row): row is unknown[] => Array.isArray(row))
            .map((row) =>
              row.map((cell) =>
                cell === null || cell === undefined ? "" : String(cell)
              )
            )
        : undefined;
      return {
        kind,
        summary: optionalString(source.summary),
        columns,
        rows: rows && rows.length > 0 ? rows : undefined,
        rowCount: optionalNumber(source.rowCount),
        truncated: optionalBoolean(source.truncated),
        file: displayFile(source.file) ?? undefined,
        hint: optionalString(source.hint),
        planRows: Array.isArray(source.planRows)
          ? asStringList(source.planRows)
          : undefined,
      };
    }
    case "exec_command":
      return {
        kind,
        command: optionalString(source.command),
        output: optionalString(source.output),
        sessionId: optionalString(source.sessionId),
        status: optionalString(source.status),
        exitCode: optionalNumber(source.exitCode),
        cwd: optionalString(source.cwd),
        tty: optionalBoolean(source.tty),
        truncated: optionalBoolean(source.truncated),
        bufferTruncated: optionalBoolean(source.bufferTruncated),
      };
    case "write_stdin":
      return {
        kind,
        sessionId: optionalString(source.sessionId),
        commandId: optionalString(source.commandId),
        chars: optionalString(source.chars),
        output: optionalString(source.output),
        status: optionalString(source.status),
        exitCode: optionalNumber(source.exitCode),
        truncated: optionalBoolean(source.truncated),
        bufferTruncated: optionalBoolean(source.bufferTruncated),
      };
    case "code_execution":
      return {
        kind,
        source: optionalString(source.source),
        workspaceFile: optionalString(source.workspaceFile),
        stdout: optionalString(source.stdout),
        stderr: optionalString(source.stderr),
        result: optionalString(source.result),
        status: optionalString(source.status),
        truncated: optionalBoolean(source.truncated),
        exitCode: optionalNumber(source.exitCode),
      };
    case "code_mode":
      return {
        kind,
        source: optionalString(source.source),
        workspaceFile: optionalString(source.workspaceFile),
        result: optionalString(source.result),
        logs: optionalString(source.logs),
        toolCalls: optionalNumber(source.toolCalls),
        failedCalls: optionalNumber(source.failedCalls),
        status: optionalString(source.status),
        truncated: optionalBoolean(source.truncated),
      };
    case "host_cli":
      return {
        kind,
        tool: optionalString(source.tool),
        args: Array.isArray(source.args)
          ? asStringList(source.args)
          : undefined,
        stdout: optionalString(source.stdout),
        stderr: optionalString(source.stderr),
        exitCode: optionalNumber(source.exitCode),
        status: optionalString(source.status),
        truncated: optionalBoolean(source.truncated),
      };
    case "search": {
      const mode = optionalString(source.mode);
      return {
        kind,
        mode: mode === "list" ? "list" : "find",
        query: optionalString(source.query),
        path: optionalString(source.path),
        // items 必须保留空数组（无匹配与结果未回是两回事），
        // displayRecords 会把空数组吞成 undefined，这里单独解析。
        items: Array.isArray(source.items)
          ? source.items.flatMap((raw) => {
              const item = asRecord(raw);
              if (!item) return [];
              const itemPath = optionalString(item.path);
              const text = optionalString(item.text);
              if (!itemPath && !text) return [];
              return [
                {
                  path: itemPath,
                  line: optionalNumber(item.line),
                  text,
                  type: optionalString(item.type),
                  bytes: optionalNumber(item.bytes),
                  count: optionalNumber(item.count),
                },
              ];
            })
          : undefined,
        totalCount: optionalNumber(source.totalCount),
        matchCount: optionalNumber(source.matchCount),
        truncated: optionalBoolean(source.truncated),
      };
    }
    case "web_search":
      return {
        kind,
        query: optionalString(source.query),
        durationSec: optionalNumber(source.durationSec),
        hits: displayRecords(source.hits, (hit) => {
          const title = optionalString(hit.title);
          const url = optionalString(hit.url);
          const domain = optionalString(hit.domain);
          const faviconUrl = optionalString(hit.faviconUrl);
          const publishedDate = optionalString(hit.publishedDate);
          const imageUrls = Array.isArray(hit.imageUrls)
            ? hit.imageUrls
                .map(optionalString)
                .filter((value): value is string => Boolean(value))
            : undefined;
          if (!title && !url) {
            return null;
          }
          return {
            title,
            url,
            domain,
            faviconUrl,
            publishedDate,
            imageUrls,
          };
        }),
      };
    case "web_fetch":
      return {
        kind,
        url: optionalString(source.url),
        domain: optionalString(source.domain),
        durationMs: optionalNumber(source.durationMs),
      };
    case "todo":
      return {
        kind,
        steps: displayRecords(source.steps, (step) => {
          const title = optionalString(step.title);
          const status = optionalString(step.status);
          if (
            !title ||
            (status !== "pending" &&
              status !== "in_progress" &&
              status !== "completed")
          ) {
            return null;
          }
          return { id: optionalString(step.id), title, status };
        }) ?? [],
      };
    case "task_stop":
      return {
        kind,
        taskId: optionalString(source.taskId),
        taskType: optionalString(source.taskType),
        command: optionalString(source.command),
        message: optionalString(source.message),
        truncated: optionalBoolean(source.truncated),
      };
    case "message":
      return {
        kind,
        to: optionalString(source.to),
        summary: optionalString(source.summary),
        message: optionalString(source.message),
        status: optionalString(source.status),
        error: optionalString(source.error),
        resultMessage: optionalString(source.resultMessage),
      };
    case "plan_guidance":
      return {
        kind,
        markdown: optionalString(source.markdown),
      };
    case "plan":
      return {
        kind,
        markdown: optionalString(source.markdown),
        planFilePath: optionalString(source.planFilePath),
      };
    case "ask_user":
      return {
        kind,
        questions:
          displayRecords(source.questions, (question) => {
            const text = optionalString(question.question);
            if (!text) {
              return null;
            }
            return {
              id: optionalString(question.id),
              question: text,
              answer: optionalString(question.answer),
            };
          }) ?? [],
        autoContinued: optionalBoolean(source.autoContinued),
      };
    case "skill":
      return {
        kind,
        name: optionalString(source.name),
        args: optionalString(source.args),
        output: optionalString(source.output),
        truncated: optionalBoolean(source.truncated),
      };
    case "file_diff":
      return {
        kind,
        path: optionalString(source.path),
        additions: optionalNumber(source.additions),
        deletions: optionalNumber(source.deletions),
        patch: optionalString(source.patch),
        truncated: optionalBoolean(source.truncated),
      };
    case "read":
      return {
        kind,
        path: optionalString(source.path),
        snippet: optionalString(source.snippet),
        notice: optionalString(source.notice),
      };
    case "browser":
      return {
        kind,
        url: optionalString(source.url),
        title: optionalString(source.title),
        summary: optionalString(source.summary),
        command: optionalString(source.command),
        output: optionalString(source.output),
        steps: displayRecords(source.steps, (step) => {
          const goal = optionalString(step.goal);
          if (!goal) {
            return null;
          }
          return { goal, status: optionalString(step.status) };
        }),
      };
    case "deep_search": {
      const stage = optionalString(source.stage);
      return {
        kind,
        query: optionalString(source.query),
        stage:
          stage === "extend" ||
          stage === "search" ||
          stage === "chapter_summary" ||
          stage === "report"
            ? stage
            : undefined,
        queries: Array.isArray(source.queries)
          ? asStringList(source.queries)
          : undefined,
        chapters: displayRecords(source.chapters, (chapter) => {
          const title = optionalString(chapter.title);
          const summary = optionalString(chapter.summary);
          if (!title && !summary) {
            return null;
          }
          return {
            chapterId: optionalString(chapter.chapterId),
            title,
            summary,
            iterations: displayRecords(chapter.iterations, (iteration) => {
              const round = optionalNumber(iteration.round);
              if (round === undefined) {
                return null;
              }
              const review = asRecord(iteration.review) ?? {};
              const search = asRecord(iteration.search) ?? {};
              const edit = asRecord(iteration.edit) ?? {};
              return {
                round,
                sufficient: optionalBoolean(review.sufficient),
                gaps: Array.isArray(review.gaps)
                  ? asStringList(review.gaps)
                  : undefined,
                queries: Array.isArray(search.queries)
                  ? asStringList(search.queries)
                  : undefined,
                addedSources: displayRecords(search.addedSources, (entry) => {
                  const title = optionalString(entry.title);
                  const url = optionalString(entry.url);
                  if (!title && !url) {
                    return null;
                  }
                  return {
                    id: optionalString(entry.id),
                    title,
                    url,
                  };
                }),
                droppedSourceIds: Array.isArray(search.droppedSourceIds)
                  ? asStringList(search.droppedSourceIds)
                  : undefined,
                applied: optionalBoolean(edit.applied),
                baseVersion: optionalNumber(edit.baseVersion),
                summaryVersion: optionalNumber(edit.summaryVersion),
                ops: displayRecords(edit.ops, (op) => {
                  const action = optionalString(op.action);
                  const reason = optionalString(op.reason);
                  const before = optionalString(op.before);
                  const after = optionalString(op.after);
                  if (!action && !reason && !before && !after) {
                    return null;
                  }
                  return { action, reason, before, after };
                }),
              };
            }),
            stopReason: optionalString(chapter.stopReason),
            summaryVersion: optionalNumber(chapter.summaryVersion),
          };
        }),
        sources: displayRecords(source.sources, (item) => {
          const title = optionalString(item.title);
          const link = optionalString(item.link);
          if (!title && !link) {
            return null;
          }
          return {
            title,
            link,
            summary: optionalString(item.summary),
            faviconUrl: optionalString(item.faviconUrl),
            publishedDate: optionalString(item.publishedDate),
            author: optionalString(item.author),
          };
        }),
        answer: optionalString(source.answer),
      };
    }
    case "agent": {
      const status = optionalString(source.status);
      return {
        kind,
        agentId: optionalString(source.agentId),
        childSessionId: optionalString(source.childSessionId),
        status:
          status === "running" ||
          status === "waiting" ||
          status === "completed" ||
          status === "failed" ||
          status === "cancelled"
            ? status
            : undefined,
        summary: optionalString(source.summary),
        activity: Array.isArray(source.activity)
          ? asStringList(source.activity)
          : undefined,
        totalTokens: optionalNumber(source.totalTokens),
      };
    }
    case "artifacts":
      return {
        kind,
        summary: optionalString(source.summary),
        files: displayFiles(source.files, true),
        text: optionalString(source.text),
        parameters:
          source.parameters === undefined || source.parameters === null
            ? undefined
            : source.parameters,
      };
    case "mcp":
      return {
        kind,
        serverName: optionalString(source.serverName),
        toolName: optionalString(source.toolName),
        description: optionalString(source.description),
        parameters:
          source.parameters === undefined || source.parameters === null
            ? undefined
            : source.parameters,
        result: optionalString(source.result),
        progressText: optionalString(source.progressText),
        progressPercent: optionalNumber(source.progressPercent),
        truncated: optionalBoolean(source.truncated),
      };
    default:
      return {
        kind: "text",
        summary: optionalString(source.summary),
        text: optionalString(source.text),
      };
  }
}

function normalizeToolCallOutput(
  value: unknown
): ToolCallPayload["output"] | undefined {
  const source = asRecord(value);
  if (!source) {
    return undefined;
  }
  return {
    text: optionalString(source.text),
    display: normalizeToolDisplay(source.display),
    truncated: optionalBoolean(source.truncated),
  };
}

function normalizeToolCallError(
  value: unknown
): ToolCallPayload["error"] | undefined {
  const source = asRecord(value);
  if (!source) {
    return undefined;
  }
  const message = optionalString(source.message);
  if (!message) {
    return undefined;
  }
  return { code: optionalString(source.code), message };
}

/**
 * 按 kind 解析 payload：只保留该 kind 声明的字段，未知字段丢弃。
 *
 * `stage` / `input` / `output` / `steps` 等是工具自有 JSON，按不透明值透传。
 */
function normalizeRowPayload<K extends ConversationRowKind>(
  kind: K,
  raw: unknown,
  unknownKind?: string | null
): ConversationRowPayloadByKind[K] {
  const source = asRecord(raw) ?? {};
  switch (kind) {
    case "turnHeader":
      return {
        title: optionalString(source.title),
        startedAt: optionalString(source.startedAt),
        state: optionalStatus(source.state),
        status: optionalStatus(source.status),
        runOutcome: optionalString(source.runOutcome),
        runKind: optionalString(source.runKind),
        origin: TURN_HEADER_ORIGINS.has(asString(source.origin))
          ? (asString(source.origin) as TurnHeaderOrigin)
          : undefined,
        originMeta: normalizeOriginMeta(source.originMeta),
        closed: optionalBoolean(source.closed),
        conclusionRowId:
          typeof source.conclusionRowId === "string"
            ? source.conclusionRowId
            : null,
        runIds: Array.isArray(source.runIds)
          ? asStringList(source.runIds)
          : undefined,
        toolCount: optionalNumber(source.toolCount),
        stepCount: optionalNumber(source.stepCount),
        hasTrajectory: optionalBoolean(source.hasTrajectory),
        hasToolFailure: optionalBoolean(source.hasToolFailure),
        workSegments: turnsSegments(source.workSegments),
        endedAt: optionalString(source.endedAt),
        activeMs: optionalNumber(source.activeMs),
        durationMs: optionalNumber(source.durationMs),
      } as ConversationRowPayloadByKind[K];
    case "userInput":
      return {
        text: optionalString(source.text),
        attachments: attachments(source.attachments),
        accepted: optionalBoolean(source.accepted),
        sourceCommandId: optionalString(source.sourceCommandId),
        provisional: optionalBoolean(source.provisional),
      } as ConversationRowPayloadByKind[K];
    case "assistantText":
      return {
        text: optionalString(source.text),
        phase: optionalString(source.phase),
        format: optionalString(source.format),
      } as ConversationRowPayloadByKind[K];
    case "reasoning":
      return { text: optionalString(source.text) } as ConversationRowPayloadByKind[K];
    case "toolCall":
      return {
        toolCallId: optionalString(source.toolCallId),
        streamToolKey: optionalString(source.streamToolKey),
        toolName: optionalString(source.toolName),
        status: optionalString(source.status) as ToolCallStatus | undefined,
        inputText: optionalString(source.inputText),
        inputTruncated: optionalBoolean(source.inputTruncated),
        inputLength: optionalNumber(source.inputLength),
        inputBodyLength: optionalNumber(source.inputBodyLength),
        inputLineCount: optionalNumber(source.inputLineCount),
        input: source.input,
        output: normalizeToolCallOutput(source.output),
        error: normalizeToolCallError(source.error),
        artifacts: displayFiles(source.artifacts, true),
        childSessionId: optionalString(source.childSessionId),
        childRequestId: optionalString(source.childRequestId),
      } as ConversationRowPayloadByKind[K];
    case "artifact":
      return {
        path: optionalString(source.path),
        title: optionalString(source.title),
        mime: optionalString(source.mime),
        previewUrl: optionalString(source.previewUrl),
        downloadUrl: optionalString(source.downloadUrl),
        size: optionalNumber(source.size),
        resourceKey: optionalString(source.resourceKey),
        toolName: optionalString(source.toolName),
        fileListOnly: optionalBoolean(source.fileListOnly),
      } as ConversationRowPayloadByKind[K];
    case "plan":
      return {
        title: optionalString(source.title),
        steps: source.steps,
        text: optionalString(source.text),
      } as ConversationRowPayloadByKind[K];
    case "hitl":
      return {
        interactionType: optionalString(source.interactionType),
        prompt: optionalString(source.prompt),
        options: source.options,
        questionId: optionalString(source.questionId),
        questions: source.questions,
        answers: source.answers,
        controlId: optionalString(source.controlId),
        reason: optionalString(source.reason),
        streamUrl: optionalString(source.streamUrl),
        sessionId: optionalString(source.sessionId),
        approvalId: optionalString(source.approvalId),
        toolCallId: optionalString(source.toolCallId),
        planContent: optionalString(source.planContent),
        editedPlanContent: optionalString(source.editedPlanContent),
        planFilePath: optionalString(source.planFilePath),
        approved: optionalBoolean(source.approved),
        feedback: optionalString(source.feedback),
        hitlStatus: optionalString(source.hitlStatus),
        resolved: optionalBoolean(source.resolved),
      } as ConversationRowPayloadByKind[K];
    case "subagent":
      return {
        childSessionId: optionalString(source.childSessionId),
        childRequestId: optionalString(source.childRequestId),
        input: source.input,
        agentId: optionalString(source.agentId),
        agentName: optionalString(source.agentName),
        description: optionalString(source.description),
        summary: optionalString(source.summary),
        state: optionalString(source.state),
        subAgentPhase: optionalString(source.subAgentPhase),
        subAgentElapsedMs: optionalNumber(source.subAgentElapsedMs),
        subAgentLiveText: optionalString(source.subAgentLiveText),
        subAgentProgressLines: Array.isArray(source.subAgentProgressLines)
          ? asStringList(source.subAgentProgressLines)
          : undefined,
        toolCallId: optionalString(source.toolCallId),
        backgroundTaskId: optionalString(source.backgroundTaskId),
        totalTokens: optionalNumber(source.totalTokens),
        errorMsg: optionalString(source.errorMsg),
      } as ConversationRowPayloadByKind[K];
    default:
      return {
        messageType: optionalString(source.messageType),
        stage: source.stage,
        level: optionalString(source.level),
        message: optionalString(source.message),
        code: optionalString(source.code),
        unknownKind,
      } as ConversationRowPayloadByKind[K];
  }
}

/**
 * 会话状态只做结构校验，未知字段忽略、缺失字段回落安全空态。
 * `state` 缺失（旧服务端）返回 null，调用方必须保留行级兜底。
 */
export function normalizeConversationSessionState(
  raw: unknown
): ConversationSessionState | null {
  const source = asRecord(raw);
  if (!source) {
    return null;
  }
  const control = asRecord(source.control) ?? {};
  const queue = asRecord(source.queue) ?? {};
  const subagents = asRecord(source.subagents) ?? {};
  const plan = asRecord(source.plan);
  const contextUsage = normalizeContextUsage(source.contextUsage);

  const phase = asString(control.phase);
  const stopState = asString(control.stopState);
  const lastError = asString(control.lastError);
  const pauseReason = asString(queue.pauseReason);
  const inputRoutingRaw = asRecord(source.inputRouting);
  const inputRoutingMode = asString(inputRoutingRaw?.mode);
  const knownInputRoutingMode = INPUT_ROUTING_MODES.has(inputRoutingMode);
  const routingQueueSize = Number(inputRoutingRaw?.queueSize);

  const pendingInteractions: ConversationSessionState["pendingInteractions"] = [];
  if (Array.isArray(source.pendingInteractions)) {
    for (const item of source.pendingInteractions) {
      const entry = asRecord(item);
      const rowId = asString(entry?.rowId).trim();
      if (!entry || !rowId) {
        continue;
      }
      pendingInteractions.push({
        rowId,
        interactionType: asString(entry.interactionType),
        runId: asString(entry.runId),
        turnId: asString(entry.turnId),
        createdAt: asString(entry.createdAt),
      });
    }
  }

  const endedTotal = Number(subagents.endedTotal);
  const revision = Number(subagents.revision);
  const queueItems: ConversationQueueItem[] = [];
  if (Array.isArray(queue.items)) {
    for (const item of queue.items) {
      const entry = asRecord(item);
      const itemId = asString(entry?.itemId).trim();
      const state = asString(entry?.state);
      if (!entry || !itemId || !QUEUE_ITEM_STATE_SET.has(state)) {
        continue;
      }
      queueItems.push({
        itemId,
        clientMessageId: asString(entry.clientMessageId).trim() || null,
        state: state as ConversationQueueItemState,
        preview: asString(entry.preview),
        createdAt: asString(entry.createdAt),
        canCancel: entry.canCancel === true,
        canResume: entry.canResume === true,
        canRetry: entry.canRetry === true,
        attemptCount: Number(entry.attemptCount) || 0,
        lastErrorCode: asString(entry.lastErrorCode).trim() || null,
        lastErrorMsg: asString(entry.lastErrorMsg).trim() || null,
      });
    }
  }
  return {
    control: {
      phase: CONTROL_PHASE_SET.has(phase)
        ? (phase as ConversationControlPhase)
        : "idle",
      canStop: control.canStop === true,
      stopState: STOP_STATE_SET.has(stopState)
        ? (stopState as ConversationStopState)
        : "idle",
      lastError: lastError || null,
    },
    queue: {
      items: queueItems,
      autoDrain: queue.autoDrain !== false,
      pauseReason: pauseReason || null,
    },
    inputRouting: inputRoutingRaw
      ? {
          mode: knownInputRoutingMode
            ? (inputRoutingMode as NonNullable<
                ConversationSessionState["inputRouting"]
              >["mode"])
            : "reject",
          reasonCode:
            asString(inputRoutingRaw.reasonCode).trim() ||
            (knownInputRoutingMode ? null : "ROUTING_UNSUPPORTED"),
          queueSize:
            Number.isFinite(routingQueueSize) && routingQueueSize > 0
              ? Math.floor(routingQueueSize)
              : 0,
        }
      : null,
    pendingInteractions,
    subagents: {
      revision:
        Number.isFinite(revision) && revision > 0 ? Math.floor(revision) : 0,
      childSessionIds: asStringList(subagents.childSessionIds),
      running: normalizeRunningSubagents(subagents.running),
      endedTotal:
        Number.isFinite(endedTotal) && endedTotal > 0
          ? Math.floor(endedTotal)
          : 0,
      degraded: subagents.degraded === true,
    },
    backgroundWorks: normalizeBackgroundWorks(source.backgroundWorks),
    plan: plan
      ? {
          title: asString(plan.title),
          steps: Array.isArray(plan.steps) ? plan.steps : [],
          status: asString(plan.status),
          updatedAt: asString(plan.updatedAt),
        }
      : null,
    contextUsage,
  };
}

function normalizeContextUsage(raw: unknown): ConversationContextUsage | null {
  const entry = asRecord(raw);
  if (!entry) {
    return null;
  }
  const used = Number(entry.used);
  if (!Number.isFinite(used) || used <= 0) {
    return null;
  }
  const max = Number(entry.max);
  const optional = (value: unknown): number | undefined => {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : undefined;
  };
  return {
    max: Number.isFinite(max) && max > 0 ? max : 0,
    used,
    promptTokens: optional(entry.promptTokens),
    completionTokens: optional(entry.completionTokens),
    sys: optional(entry.sys),
    tools: optional(entry.tools),
    history: optional(entry.history),
    breakdown: normalizeBreakdown(entry.breakdown),
    method: optionalString(entry.method),
    confidence: optionalString(entry.confidence),
    tokenizer: optionalString(entry.tokenizer),
    source: entry.source === "measured" ? "measured" : "estimate",
  };
}

function normalizeBreakdown(value: unknown): ConversationContextUsageBreakdownItem[] | undefined {
  if (!Array.isArray(value) || value.length === 0) {
    return undefined;
  }
  const items: ConversationContextUsageBreakdownItem[] = [];
  for (const raw of value) {
    const item = asRecord(raw);
    if (!item) {
      continue;
    }
    const source = optionalString(item.source);
    const chars = Number(item.chars);
    const tokens = Number(item.tokens);
    if (!source || !Number.isFinite(chars) || !Number.isFinite(tokens)) {
      continue;
    }
    items.push({
      source,
      chars: Math.max(0, chars),
      tokens: Math.max(0, tokens),
      tokenMethod: optionalString(item.tokenMethod),
      confidence: optionalString(item.confidence),
      tokenizer: optionalString(item.tokenizer),
    });
  }
  return items.length > 0 ? items : undefined;
}

/**
 * 未知 kind 降级为 systemNotice，并保留原始 kind 供排障；
 * 未知状态按 RUNNING 处理（宁可显示进行中，也不伪造成成功）。
 */
/**
 * 已归一化行品牌：快照先经 normalizeConversationSnapshot 逐行归一化，
 * store 落行时再归一化一遍是纯浪费（长会话重连时数千行 × payload
 * 深拷贝）。行对象不可变，品牌命中直接返回原对象。
 */
const normalizedRows = new WeakSet<object>();

export function normalizeConversationRow(raw: unknown): ConversationRow | null {
  if (!raw || typeof raw !== "object") {
    return null;
  }
  if (normalizedRows.has(raw)) {
    return raw as ConversationRow;
  }
  const source = raw as Record<string, unknown>;
  const rowId = typeof source.rowId === "string" ? source.rowId : "";
  if (!rowId) {
    return null;
  }
  const unknownKind = !isConversationRowKind(source.kind);
  const kind: ConversationRowKind = unknownKind
    ? "systemNotice"
    : (source.kind as ConversationRowKind);
  const payload = normalizeRowPayload(
    kind,
    source.payload,
    unknownKind && typeof source.kind === "string" ? source.kind : null
  );
  const base: ConversationRowBase = {
    protocolVersion:
      typeof source.protocolVersion === "string"
        ? source.protocolVersion
        : CONVERSATION_PROTOCOL_VERSION,
    rowId,
    entityId: typeof source.entityId === "string" ? source.entityId : rowId,
    sessionId: typeof source.sessionId === "string" ? source.sessionId : "",
    runId: typeof source.runId === "string" ? source.runId : "",
    turnId: typeof source.turnId === "string" ? source.turnId : "",
    assistantResponseId:
      typeof source.assistantResponseId === "string"
        ? source.assistantResponseId
        : null,
    status: isConversationRowStatus(source.status) ? source.status : "RUNNING",
    orderKey: typeof source.orderKey === "number" ? source.orderKey : 0,
    parentRowId: typeof source.parentRowId === "string" ? source.parentRowId : null,
    createdAt: typeof source.createdAt === "string" ? source.createdAt : "",
    updatedAt: typeof source.updatedAt === "string" ? source.updatedAt : "",
  };
  const row = { ...base, kind, payload } as ConversationRow;
  normalizedRows.add(row);
  return row;
}

/**
 * 稳定排序：orderKey 为主，rowId 兜底。相同输入必须得到相同顺序，
 * 否则实时与刷新后会出现“行跳位”。
 */
export function compareConversationRows(
  left: ConversationRow,
  right: ConversationRow
): number {
  if (left.orderKey !== right.orderKey) {
    return left.orderKey - right.orderKey;
  }
  return left.rowId < right.rowId ? -1 : left.rowId > right.rowId ? 1 : 0;
}

export function sortConversationRows(rows: ConversationRow[]): ConversationRow[] {
  return [...rows].sort(compareConversationRows);
}
