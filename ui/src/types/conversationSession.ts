// 会话列表/历史的共享类型（架构降熵 P0 批次4 从 services/agentConversation
// 下沉到 types）。此前 types/chat.ts 用 inline import 反向引用 services 的
// 类型（types→services 反向边）；类型归 types 所有，services 经 re-export
// 兼容现有引用方，新增共享会话类型直接加在这里。

export interface ConversationSessionItem {
  sessionId: string;
  title: string;
  /** 标题来源：default / first_input / generated / delegated / custom；前端据此决定合并优先级 */
  titleSource?: SessionTitleSource | null;
  status: string;
  /** 最近一轮 run 的错误码；会话树用它区分 SERVER_RESTART / USER_STOP 等终态原因。 */
  latestErrorCode?: string | null;
  /** 最近一轮 LLM invocation 的失败阶段。 */
  latestFailureStage?: string | null;
  /** conversation / subagent；会话树据此区分根与子节点 */
  sessionKind?: string | null;
  /** 父会话 ID；根会话为空 */
  parentSessionId?: string | null;
  /** 根会话 ID；根会话指向自己 */
  rootSessionId?: string | null;
  /** 子智能体类型；为空表示未记录 */
  subAgentType?: string | null;
  /** 该会话下的子会话数量；列表用它决定是否显示展开入口 */
  subSessionCount?: number | null;
  /** 所属 IM 渠道绑定；非空表示来自 QQ 等渠道 */
  bindingId?: number | null;
  /** 渠道会话形态：C2C / GROUP；非渠道会话为空 */
  channelChatType?: string | null;
  /** 匿名访客短码（如「访客 a1b2」）；非渠道会话为空 */
  visitorLabel?: string | null;
  latestQueryText: string;
  runCount: number;
  finishedRunCount: number;
  failedRunCount: number;
  startedAt: string;
  lastActiveAt: string;
  /** 置顶时间；未置顶为 null/缺失。列表排序置顶段在前。 */
  pinnedAt?: string | null;
}

export type SessionTitleSource =
  | "default"
  | "first_input"
  | "generated"
  | "delegated"
  | "custom";

export interface ConversationContextUsage {
  sys?: number;
  tools?: number;
  history?: number;
  breakdown?: ConversationContextUsageBreakdownItem[];
  method?: string;
  confidence?: string;
  tokenizer?: string;
  max: number;
  used?: number;
  promptTokens?: number;
  completionTokens?: number;
  source?: "estimate" | "measured";
}

export interface ConversationContextUsageBreakdownItem {
  source: string;
  chars: number;
  tokens: number;
  tokenMethod?: string;
  confidence?: string;
  tokenizer?: string;
}

export interface ConversationRunSummary {
  requestId: string;
  turnId?: string;
  status: string;
  runKind?: "user" | "background_wake";
  turnOrigin?: "userInput" | "backgroundResult";
  originMeta?: {
    backgroundSource?: "subagent" | "bash" | "generic" | string;
    workId?: string;
    title?: string;
  };
  queryPreview?: string;
  finalSummaryPreview?: string;
  finalSummaryText?: string;
  entryAgent?: string;
  contextUsage?: ConversationContextUsage;
  llmCallCount?: number;
  toolCallCount?: number;
  artifactCount?: number;
  totalTokens?: number | null;
  startedAt?: string;
  finishedAt?: string;
  durationMs?: number | null;
  hasReplay: boolean;
}

export interface ConversationHistoryPage {
  sessionId: string;
  title: string;
  /** 标题来源：default / first_input / generated / delegated / custom */
  titleSource?: SessionTitleSource | null;
  status: string;
  collaborationMode: "normal" | "cluster";
  mainAgentKey?: string | null;
  /** 会话级模型标识；null/undefined 表示用户从未显式选择过。 */
  model?: string | null;
  /** 是否开启深度思考；null/undefined 表示未显式选择。 */
  thinking?: boolean | null;
  /** 思考强度（low/medium/high）；null/undefined 表示用默认。 */
  thinkingEffort?: string | null;
  runCount: number;
  finishedRunCount: number;
  failedRunCount: number;
  latestRequestId?: string;
  latestQueryPreview?: string;
  latestSummaryPreview?: string;
  startedAt?: string;
  lastActiveAt?: string;
  runs: ConversationRunSummary[];
  nextCursor?: string | null;
  hasMore?: boolean;
}

/** 会话当前 Todo 快照；结构与实时 session_tasks 事件一致。 */
export interface ConversationSessionTaskSnapshot {
  listId?: string;
  tasks: Record<string, unknown>[];
  total: number;
  pending?: number;
  inProgress: number;
  completed: number;
}
