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
  return {
    ...baseConversation,
    chatTitle: baseConversation.chatTitle || overrides.chatTitle || "",
    title:
      baseConversation.title === "新对话" && overrides.chatTitle
        ? overrides.chatTitle.slice(0, 30)
        : baseConversation.title,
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

/** 新一轮尚未收到模型 usage 前，沿用上一轮最近的真实上下文快照。 */
export function resolveLatestContextUsage(
  chatList: readonly CHAT.ChatItem[]
): CHAT.ContextUsage | undefined {
  for (let index = chatList.length - 1; index >= 0; index -= 1) {
    const usage = chatList[index]?.contextUsage;
    if (
      usage &&
      typeof usage.promptTokens === "number" &&
      Number.isFinite(usage.promptTokens) &&
      usage.promptTokens >= 0
    ) {
      return { ...usage };
    }
  }
  return undefined;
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
