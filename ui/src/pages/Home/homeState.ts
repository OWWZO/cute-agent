/**
 * 流式/后台更新是否应写入当前主视图。
 * 会话切换后，非当前会话的更新只进本地缓存，不抢占界面。
 */
import {
  normalizeSessionTitleSource,
  resolveConversationDisplayTitle,
  shouldAdoptRemoteTitle,
} from "@/utils/conversationTitle";

export {
  isPlaceholderSessionTitle,
  resolveTitleAdoption,
  shouldAdoptRemoteTitle,
} from "@/utils/conversationTitle";

export function shouldApplyConversationToView(
  currentConversationId: string | undefined,
  nextConversationId: string | undefined
) {
  return Boolean(
    currentConversationId &&
      nextConversationId &&
      currentConversationId === nextConversationId
  );
}

export function deriveConversationMetaFromInput(
  info: Pick<CHAT.TInputInfo, "collaborationMode" | "agentKey">,
  params: {
    productType: string;
  }
) {
  const collaborationMode = info.collaborationMode;

  return {
    productType: params.productType,
    collaborationMode,
    mainAgentKey:
      collaborationMode === "cluster" ? null : info.agentKey?.trim() || null,
  };
}

export function isConversationDraftEmpty(
  conversation: CHAT.ConversationHistory
) {
  return (conversation.runCount ?? 0) === 0 && !conversation.status;
}

export function resolveLocalSessionSelection(
  localConversations: CHAT.ConversationHistory[],
  sessionId: string
) {
  const localConversation = localConversations.find(
    (conversation) => conversation.sessionId === sessionId
  );

  return {
    localConversation,
    shouldLoadRemote: !localConversation || !isConversationDraftEmpty(localConversation),
  };
}

/**
 * 已完成且本地时间戳不早于服务端最近活动时间时，完整历史快照可直接复用。
 * RUNNING 会话仍必须刷新，避免本地停在旧的运行态。
 */
export function canReuseCompletedSessionSnapshot(
  conversation: CHAT.ConversationHistory | undefined,
  session: CHAT.ConversationSessionItem,
  options?: { locallyMutated?: boolean }
) {
  // 本地刚发生过变化（发送、流式更新、撤销）时，副本可能领先或落后于服务端；
  // 此时必须重新拉一次 bootstrap 再合并，不能直接拿副本渲染。
  if (options?.locallyMutated) {
    return false;
  }
  if (
    !conversation ||
    String(session.status).toUpperCase() === "RUNNING"
  ) {
    return false;
  }
  const lastActiveAt = Date.parse(session.lastActiveAt);
  return Number.isFinite(lastActiveAt) && conversation.updatedAt >= lastActiveAt;
}

export type ConversationDrafts = Record<string, string>;

export function getConversationDraft(
  drafts: ConversationDrafts,
  sessionId: string
) {
  return drafts[sessionId] || "";
}

export function setConversationDraft(
  drafts: ConversationDrafts,
  sessionId: string,
  draft: string
) {
  if (!sessionId || drafts[sessionId] === draft) {
    return drafts;
  }

  if (!draft) {
    const next = { ...drafts };
    delete next[sessionId];
    return next;
  }

  return {
    ...drafts,
    [sessionId]: draft,
  };
}

export type ConversationPendingFiles = Record<string, File[]>;

export function getConversationPendingFiles(
  pendingFiles: ConversationPendingFiles,
  sessionId: string
) {
  return pendingFiles[sessionId];
}

export function setConversationPendingFiles(
  pendingFiles: ConversationPendingFiles,
  sessionId: string,
  files: File[]
) {
  if (!sessionId) {
    return pendingFiles;
  }

  if (files.length === 0) {
    if (!Object.prototype.hasOwnProperty.call(pendingFiles, sessionId)) {
      return pendingFiles;
    }
    const next = { ...pendingFiles };
    delete next[sessionId];
    return next;
  }

  if (pendingFiles[sessionId] === files) {
    return pendingFiles;
  }

  return {
    ...pendingFiles,
    [sessionId]: files,
  };
}

/**
 * 将前端当前会话映射成侧边栏“最近”可渲染的数据结构。
 * 用户主动新建但尚未发送消息的会话也需要入口，避免切走后无法回到该界面。
 */
export function toRecentSessionItem(
  conversation: CHAT.ConversationHistory
): CHAT.ConversationSessionItem | null {
  if (!conversation.sessionId) {
    return null;
  }

  const startedAt = new Date(conversation.createdAt || Date.now()).toISOString();
  const lastActiveAt = new Date(
    conversation.updatedAt || conversation.createdAt || Date.now()
  ).toISOString();
  const runCount = conversation.runCount ?? 0;
  const status =
    conversation.status || (runCount > 0 ? "SUCCESS" : "RUNNING");
  return {
    sessionId: conversation.sessionId,
    title: resolveConversationDisplayTitle(conversation) || "新对话",
    titleSource: normalizeSessionTitleSource(conversation.titleSource),
    status,
    // 本地尚未落库的会话还没有任何子会话；不能把“未知”当成“有子会话”。
    subSessionCount: conversation.subSessionCount ?? 0,
    latestQueryText:
      conversation.latestQueryText || conversation.chatTitle || "",
    runCount,
    finishedRunCount: conversation.finishedRunCount ?? 0,
    failedRunCount: conversation.failedRunCount ?? 0,
    startedAt,
    lastActiveAt,
  };
}

function parseSessionActivityAt(value: string | null | undefined) {
  if (!value) {
    return null;
  }
  const parsed = Date.parse(value);
  return Number.isFinite(parsed) ? parsed : null;
}

function pickLatestLastActiveAt(
  local: CHAT.ConversationSessionItem,
  remote: CHAT.ConversationSessionItem
) {
  const localMs = parseSessionActivityAt(local.lastActiveAt);
  const remoteMs = parseSessionActivityAt(remote.lastActiveAt);
  if (localMs == null) {
    return remote.lastActiveAt;
  }
  if (remoteMs == null) {
    return local.lastActiveAt;
  }
  return localMs > remoteMs ? local.lastActiveAt : remote.lastActiveAt;
}

function compareRecentSessionActivity(
  left: CHAT.ConversationSessionItem,
  right: CHAT.ConversationSessionItem
) {
  // 置顶段在前、段内按置顶时刻倒序，与服务端列表排序一致；
  // 本地乐观置顶/取消后靠这里即时重排，不等 refresh。
  const leftPinnedMs = parseSessionActivityAt(left.pinnedAt);
  const rightPinnedMs = parseSessionActivityAt(right.pinnedAt);
  if (leftPinnedMs != null || rightPinnedMs != null) {
    if (leftPinnedMs == null) return 1;
    if (rightPinnedMs == null) return -1;
    if (leftPinnedMs !== rightPinnedMs) return rightPinnedMs - leftPinnedMs;
  }
  const leftMs = parseSessionActivityAt(left.lastActiveAt);
  const rightMs = parseSessionActivityAt(right.lastActiveAt);
  if (leftMs === rightMs) {
    return 0;
  }
  if (leftMs == null) {
    return 1;
  }
  if (rightMs == null) {
    return -1;
  }
  return rightMs - leftMs;
}

/** 服务端终态集合（含历史别名）；与侧栏圆点判定保持一致。 */
const TERMINAL_SESSION_STATUSES = new Set([
  "SUCCESS",
  "COMPLETED",
  "FAILED",
  "ERROR",
  "STOPPED",
  "CANCELLED",
  "TIMEOUT",
]);

const RUNNING_SESSION_STATUSES = new Set(["RUNNING", "PROCESSING"]);

/**
 * 跨标签页终态广播到达后，服务端列表可能还会短暂返回旧 RUNNING。
 * 同一轮次（runCount 未增加）的 RUNNING 不允许覆盖已经确认的终态；
 * 真正的新一轮会带更高的 runCount，仍可正常回到运行中。
 */
export function preserveTerminalSessionStatus(
  previous: CHAT.ConversationSessionItem | undefined,
  incoming: CHAT.ConversationSessionItem
): CHAT.ConversationSessionItem {
  if (!previous) {
    return incoming;
  }
  const previousStatus = String(previous.status || "").toUpperCase();
  const incomingStatus = String(incoming.status || "").toUpperCase();
  if (
    !TERMINAL_SESSION_STATUSES.has(previousStatus) ||
    !RUNNING_SESSION_STATUSES.has(incomingStatus) ||
    (incoming.runCount ?? 0) > (previous.runCount ?? 0)
  ) {
    return incoming;
  }
  return { ...incoming, status: previous.status };
}

/**
 * 状态合并只许单向纠偏：服务端终态覆盖本地乐观 RUNNING（本地 RUNNING
 * 只进不出，不纠偏侧栏蓝点永不消失）；反过来服务端滞后的 RUNNING
 * 绝不覆盖本地终态，避免已完成会话闪回运行中。
 */
function resolveMergedSessionStatusFields(
  local: CHAT.ConversationSessionItem,
  session: CHAT.ConversationSessionItem
): Partial<CHAT.ConversationSessionItem> {
  const localStatus = String(local.status || "").toUpperCase();
  const remoteStatus = String(session.status || "").toUpperCase();
  if (
    (localStatus === "RUNNING" || localStatus === "PROCESSING") &&
    TERMINAL_SESSION_STATUSES.has(remoteStatus)
  ) {
    return {
      status: session.status,
      latestErrorCode: session.latestErrorCode ?? null,
      latestFailureStage: session.latestFailureStage ?? null,
      runCount: session.runCount,
      finishedRunCount: session.finishedRunCount,
      failedRunCount: session.failedRunCount,
    };
  }
  return {};
}

function mergeRemoteSessionWithLocal(
  local: CHAT.ConversationSessionItem,
  session: CHAT.ConversationSessionItem
): CHAT.ConversationSessionItem {
  // 本地会话对象不携带服务端的树/渠道身份；只补结构字段与服务端标题，
  // 状态按 resolveMergedSessionStatusFields 单向纠偏（服务端终态覆盖
  // 本地 RUNNING，其余以本地为准）。标题按来源优先级决定是否采用远端值。
  const remoteStructure = {
    ...(typeof session.subSessionCount === "number"
      ? { subSessionCount: session.subSessionCount }
      : {}),
    ...(session.sessionKind != null
      ? { sessionKind: session.sessionKind }
      : {}),
    ...(session.parentSessionId != null
      ? { parentSessionId: session.parentSessionId }
      : {}),
    ...(session.rootSessionId != null
      ? { rootSessionId: session.rootSessionId }
      : {}),
    ...(session.subAgentType != null
      ? { subAgentType: session.subAgentType }
      : {}),
    // 置顶状态以服务端为准（含取消置顶的 null），本地快照不携带该字段。
    pinnedAt: session.pinnedAt ?? null,
  };
  const titleFields = shouldAdoptRemoteTitle(
    local.title,
    local.titleSource,
    session.title,
    session.titleSource
  )
    ? { title: session.title, titleSource: session.titleSource }
    : {};
  const lastActiveAt = pickLatestLastActiveAt(local, session);
  const statusFields = resolveMergedSessionStatusFields(local, session);
  if (session.bindingId != null) {
    return {
      ...local,
      ...remoteStructure,
      ...titleFields,
      ...statusFields,
      bindingId: session.bindingId,
      channelChatType: session.channelChatType,
      visitorLabel: session.visitorLabel,
      lastActiveAt,
    };
  }
  return {
    ...local,
    ...remoteStructure,
    ...titleFields,
    ...statusFields,
    lastActiveAt,
  };
}

/**
 * 服务端列表是会话顺序的权威来源；本地快照只覆盖会话内容，不因“被打开”
 * 改变顺序。合并后按最近真实活动时间倒序，发消息产生的本地新时间戳可即时置顶。
 */
export function mergeRecentSessions(
  remoteSessions: CHAT.ConversationSessionItem[],
  localSessions: CHAT.ConversationSessionItem[]
) {
  const localById = new Map<string, CHAT.ConversationSessionItem>();
  localSessions.forEach((session) => {
    if (session.sessionId) {
      localById.set(session.sessionId, session);
    }
  });

  const seen = new Set<string>();
  const merged: CHAT.ConversationSessionItem[] = [];
  remoteSessions.forEach((session) => {
    if (!session.sessionId || seen.has(session.sessionId)) {
      return;
    }
    seen.add(session.sessionId);
    const local = localById.get(session.sessionId);
    merged.push(local ? mergeRemoteSessionWithLocal(local, session) : session);
  });
  localSessions.forEach((session) => {
    if (!session.sessionId || seen.has(session.sessionId)) {
      return;
    }
    seen.add(session.sessionId);
    merged.push(session);
  });
  return merged.sort(compareRecentSessionActivity);
}

const LOCAL_RECENT_SESSION_LIMIT = 20;

/**
 * 本地“新聊天”空草稿只保留一个；已有内容的会话不受影响。
 *
 * 缓存策略：
 * - 首次写入 / 空草稿替换 / 新一轮 run → 放缓存最前
 * - 同轮流式增量 → 原地更新
 * 最终展示顺序由 mergeRecentSessions 按 lastActiveAt 统一决定。
 */
export function mergeLocalRecentConversations(
  currentLocalConversations: CHAT.ConversationHistory[],
  nextConversation: CHAT.ConversationHistory
) {
  const shouldReplaceEmptyDraft = isConversationDraftEmpty(nextConversation);
  const existingIndex = currentLocalConversations.findIndex(
    (item) => item.sessionId === nextConversation.sessionId
  );
  const existing =
    existingIndex >= 0 ? currentLocalConversations[existingIndex] : null;
  const runCountIncreased =
    !!existing &&
    (nextConversation.runCount ?? 0) > (existing.runCount ?? 0);
  const shouldPromote =
    existingIndex < 0 || shouldReplaceEmptyDraft || runCountIncreased;

  if (!shouldPromote && existingIndex >= 0) {
    const next = currentLocalConversations.slice();
    next[existingIndex] = nextConversation;
    return next;
  }

  return [
    nextConversation,
    ...currentLocalConversations.filter((item) => {
      if (item.sessionId === nextConversation.sessionId) {
        return false;
      }
      return !(shouldReplaceEmptyDraft && isConversationDraftEmpty(item));
    }),
  ].slice(0, LOCAL_RECENT_SESSION_LIMIT);
}
