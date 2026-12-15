import type { ConversationDraftController } from "../chatView.types";

/** 同一 requestId 的结算去重表；长会话内也必须有界。 */
const TURN_SETTLED_REFRESH_MAX = 128;

/** wake_failed 只能操作事件所属会话的快照；找不到快照时直接丢弃事件。 */
export function planWakeFailedSnapshot(input: {
  conversationId: string;
  requestId: string;
  snapshots: Map<string, CHAT.ConversationHistory>;
  currentConversation: CHAT.ConversationHistory;
}): CHAT.ConversationHistory | undefined {
  const snapshot =
    input.snapshots.get(input.conversationId) ||
    (input.currentConversation.id === input.conversationId
      ? input.currentConversation
      : undefined);
  if (!snapshot) {
    return undefined;
  }
  return (snapshot.chatList || []).some((item) => item.requestId === input.requestId)
    ? snapshot
    : undefined;
}

/** 同一 requestId 的重复 finished 帧只允许触发一次会话文件刷新。 */
export function claimTurnSettledRefresh(
  requestId: string,
  settledRequestIds: Set<string>
): boolean {
  if (!requestId || settledRequestIds.has(requestId)) {
    return false;
  }
  settledRequestIds.add(requestId);
  while (settledRequestIds.size > TURN_SETTLED_REFRESH_MAX) {
    const oldest = settledRequestIds.values().next().value;
    if (oldest === undefined) {
      break;
    }
    settledRequestIds.delete(oldest);
  }
  return true;
}

function getItemRequestId(item: unknown): string | undefined {
  if (!item || typeof item !== "object") {
    return undefined;
  }
  const requestId = (item as { requestId?: unknown }).requestId;
  return typeof requestId === "string" ? requestId : undefined;
}

function replaceConversationListItem<TItem>(
  conversation: CHAT.ConversationHistory,
  item: TItem,
  targetRequestId = getItemRequestId(item)
) {
  const prevList = [...((conversation.chatList as unknown as TItem[]) || [])];
  if (targetRequestId) {
    const nextList: TItem[] = [];
    let replaced = false;
    for (const candidate of prevList) {
      if (getItemRequestId(candidate) === targetRequestId) {
        if (!replaced) {
          nextList.push(item);
          replaced = true;
        }
        continue;
      }
      nextList.push(candidate);
    }
    if (!replaced) {
      return conversation;
    }
    return {
      ...conversation,
      chatList: nextList,
    } as CHAT.ConversationHistory;
  }
  if (!prevList.length) {
    return conversation;
  }
  prevList[prevList.length - 1] = item;
  return {
    ...conversation,
    chatList: prevList,
  } as CHAT.ConversationHistory;
}

export function replaceChatAtIndex<T>(
  list: readonly T[],
  index: number,
  item: T
): T[] {
  const next = list.slice();
  next[index] = item;
  return next;
}

/**
 * 停止请求被后端接受后，先把本轮从“运行中”摘出来。
 *
 * <p>账本回放随后会校正真正终态；这里必须先行，否则行投影/回放任何一次
 * 失败都会把停止按钮永久留在界面上。</p>
 *
 * @returns 未命中 requestId 时返回 null，调用方不必提交空变更
 */
export function applyStopAcceptedToChatList(
  chatList: readonly CHAT.ChatItem[],
  requestId: string
): CHAT.ChatItem[] | null {
  const index = chatList.findIndex((chat) => chat.requestId === requestId);
  if (index < 0) {
    return null;
  }
  const chat = chatList[index];
  return replaceChatAtIndex(chatList, index, {
    ...chat,
    loading: false,
    tip: "正在同步停止结果…",
    metrics: {
      ...(chat.metrics || {}),
      status: "STOPPED",
    },
  });
}

export function createConversationDraftController<TItem>(
  conversationId: string,
  initialConversation: CHAT.ConversationHistory,
  commit: (conversationId: string, nextConversation: CHAT.ConversationHistory) => void,
  getLatest?: () => CHAT.ConversationHistory | undefined
): ConversationDraftController<TItem> {
  let snapshot = initialConversation;

  return {
    conversationId,
    getSnapshot: () => snapshot,
    replaceLastItem: (item) => {
      const base = getLatest?.() || snapshot;
      snapshot = replaceConversationListItem(base, item);
      return snapshot;
    },
    replaceItem: (item, targetRequestId) => {
      const base = getLatest?.() || snapshot;
      snapshot = replaceConversationListItem(base, item, targetRequestId);
      return snapshot;
    },
    commit: (nextConversation) => {
      snapshot = nextConversation;
      commit(conversationId, snapshot);
    },
  };
}

export function createDraftConversation(
  baseConversation: CHAT.ConversationHistory,
  overrides: Partial<CHAT.ConversationHistory>
) {
  const startsFirstTurn =
    baseConversation.title === "新对话" && Boolean(overrides.chatTitle);
  return {
    ...baseConversation,
    chatTitle: baseConversation.chatTitle || overrides.chatTitle || "",
    title: startsFirstTurn
      ? (overrides.chatTitle || "").slice(0, 30)
      : baseConversation.title,
    titleSource: startsFirstTurn
      ? "first_input"
      : baseConversation.titleSource ?? "default",
    ...overrides,
  };
}

/**
 * 当前聊天壳是否已经由 canonical 行确认结束。
 *
 * 发送路径只认旧的 `loading/status` 壳，canonical 收口后如果这些旧字段
 * 没同步，连续发第二轮会被误判成“父循环仍活着”，变成指导注入并被前端
 * 显示成“已有任务在进行中”。这里用 canonical 的轮次终态兜底校正。
 */
export function isChatSettledByCanonical(params: {
  chat?: CHAT.SessionTurnSummary | CHAT.ChatItem | null;
  canonicalRunSettled: boolean;
  canonicalRequestIds?: readonly string[];
  followRequestIds?: readonly string[];
  activeRequestId?: string;
}): boolean {
  const { chat } = params;
  if (!chat?.requestId) {
    return false;
  }
  if (!params.canonicalRunSettled) {
    return false;
  }
  const canonicalRequestIds = params.canonicalRequestIds || [];
  const activeRequestId = params.activeRequestId;
  if (
    activeRequestId &&
    !canonicalRequestIds.includes(activeRequestId) &&
    !(params.followRequestIds || []).includes(activeRequestId)
  ) {
    return false;
  }
  return true;
}

function contextUsageTotal(usage: CHAT.ContextUsage | undefined): number {
  if (!usage) {
    return 0;
  }
  return Math.max(
    tokenCount(usage.promptTokens) ?? 0,
    tokenCount(usage.used) ?? 0,
    (tokenCount(usage.sys) ?? 0) +
      (tokenCount(usage.tools) ?? 0) +
      (tokenCount(usage.history) ?? 0)
  );
}

/** 新一轮尚未收到模型 usage 前，沿用上一轮最近的上下文快照。 */
export function resolveLatestContextUsage(
  chatList: readonly CHAT.ChatItem[]
): CHAT.ContextUsage | undefined {
  for (let index = chatList.length - 1; index >= 0; index -= 1) {
    const usage = chatList[index]?.contextUsage;
    if (usage && contextUsageTotal(usage) > 0) {
      return { ...usage, carried: true };
    }
  }
  return undefined;
}

function tokenCount(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) && value >= 0
    ? Math.round(value)
    : undefined;
}

/**
 * SSE `context_usage` → ContextMeter 视图。
 *
 * <p>实测帧带 `promptTokens`，估算帧带 `used`。估算值只在没有实测值时兜底，
 * 不能把上一轮已确认的实测占用重置成更小的估算值。</p>
 */
export function readContextUsage(
  eventData: MESSAGE.EventData | Record<string, unknown> | undefined
): CHAT.ContextUsage | undefined {
  if (!eventData) {
    return undefined;
  }
  const raw = eventData as Record<string, unknown>;
  if (raw.messageType !== "context_usage") {
    return undefined;
  }
  const promptTokens = tokenCount(raw.promptTokens);
  const completionTokens = tokenCount(raw.completionTokens);
  const usedRaw = tokenCount(raw.used);
  const sys = tokenCount(raw.sys);
  const tools = tokenCount(raw.tools);
  const history = tokenCount(raw.history);
  const segmentTotal = (sys ?? 0) + (tools ?? 0) + (history ?? 0);
  const measuredTotal = (promptTokens ?? 0) + (completionTokens ?? 0);
  const used = Math.max(usedRaw ?? 0, measuredTotal, segmentTotal);
  if (used <= 0) {
    return undefined;
  }
  const max = tokenCount(raw.max);
  const measured = promptTokens !== undefined && promptTokens > 0;
  const usage: CHAT.ContextUsage = {
    max: max && max > 0 ? max : 100_000,
    used,
    ...(measured ? { promptTokens, source: "measured" } : { source: "estimate" }),
  };
  if (completionTokens !== undefined) usage.completionTokens = completionTokens;
  if (sys !== undefined) usage.sys = sys;
  if (tools !== undefined) usage.tools = tools;
  if (history !== undefined) usage.history = history;
  if (typeof raw.method === "string") usage.method = raw.method;
  if (typeof raw.confidence === "string") usage.confidence = raw.confidence;
  if (typeof raw.tokenizer === "string") usage.tokenizer = raw.tokenizer;
  const breakdown = readBreakdown(raw.breakdown);
  if (breakdown.length > 0) usage.breakdown = breakdown;
  return usage;
}

function readBreakdown(value: unknown): CHAT.ContextUsageBreakdownItem[] {
  if (!Array.isArray(value)) {
    return [];
  }
  const items: CHAT.ContextUsageBreakdownItem[] = [];
  for (const raw of value) {
    if (!raw || typeof raw !== "object") {
      continue;
    }
    const item = raw as Record<string, unknown>;
    const source = typeof item.source === "string" ? item.source : "";
    const chars = tokenCount(item.chars);
    const tokens = tokenCount(item.tokens);
    if (!source || chars === undefined || tokens === undefined) {
      continue;
    }
    items.push({
      source,
      chars,
      tokens,
      ...(typeof item.tokenMethod === "string" ? { tokenMethod: item.tokenMethod } : {}),
      ...(typeof item.confidence === "string" ? { confidence: item.confidence } : {}),
      ...(typeof item.tokenizer === "string" ? { tokenizer: item.tokenizer } : {}),
    });
  }
  return items;
}

/**
 * 同一轮内实测值优先；新一轮继承的旧快照允许被本轮估算值替换。
 */
export function settleContextUsage(
  current: CHAT.ContextUsage | undefined,
  next: CHAT.ContextUsage | undefined
): CHAT.ContextUsage | undefined {
  if (!next) {
    return current;
  }
  if (
    next.source === "estimate" &&
    current?.source === "measured" &&
    !current.carried
  ) {
    return current;
  }
  return next;
}

/**
 * guard error 没有结构化 eventData 时，前端需要补一条失败总结，
 * 否则多智能体对话会停留在 loading 态，看不到明确的失败结论。
 */
export function applyGuardError(
  currentChat: CHAT.ChatItem,
  errorText: string
): CHAT.ChatItem {
  const nextErrorText = errorText || "当前请求处理失败，请稍后重试";

  return {
    ...currentChat,
    loading: false,
    tip: nextErrorText,
    metrics: {
      ...(currentChat.metrics || {}),
      status: "FAILED",
    },
  };
}

/**
 * 常驻控制流建连条件：有 chat 内容，且对应 session 已经服务端落库。
 * 前端新建会话的 sessionId 在首条 POST 返回前只是草稿，不能建流。
 */
export function shouldOpenSessionControlStream(params: {
  readOnly: boolean;
  sessionId?: string;
  hasChats: boolean;
  unpersisted: boolean;
  /**
   * canonical 行流已经承载控制通知时，不再并行维护一条常驻控制流。
   * 浏览器同源只有 6 条连接，两套都开会把普通请求挤到超时。
   */
  canonicalOnly?: boolean;
}): boolean {
  if (params.canonicalOnly) {
    return false;
  }
  return (
    !params.readOnly &&
    Boolean(params.sessionId) &&
    params.hasChats &&
    !params.unpersisted
  );
}
