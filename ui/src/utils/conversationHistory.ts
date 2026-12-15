import type {
  ConversationHistoryDetail,
  ConversationHistoryPage,
  ConversationRunReplay,
  ConversationRunSummary,
} from "@/services/agentConversation";
import { GENERIC_TASK_PRODUCT } from "@/utils/constants";
import {
  AGENT_TYPE_PLAN_SOLVE,
  AGENT_TYPE_REACT,
  normalizeCollaborationMode,
} from "@/utils/agentMode";
import { normalizeRunStatus } from "@/utils/runStatus";
import { isRunReplay } from "@/utils/timelineItems";
import { hasConclusionContent } from "./chat/conclusionContent";
import {
  normalizeSessionTitleSource,
  resolveConversationDisplayTitle,
  resolveTitleAdoption,
} from "@/utils/conversationTitle";

type ConversationHistoryTitleDetail = Pick<
  ConversationHistoryPage,
  "title" | "sessionId"
> & {
  runs?: Array<ConversationRunSummary | ConversationRunReplay>;
};

/**
 * 会话详情为空时，首页应保持当前空白/初始态，不自动切到其他会话。
 */
export function isHistoryDetailEmpty(
  detail?: ConversationHistoryPage | ConversationHistoryDetail | null
) {
  return !detail || !Array.isArray(detail.runs) || detail.runs.length === 0;
}

export function toConversationHistoryTitle(detail?: ConversationHistoryTitleDetail | null) {
  if (!detail) {
    return "新对话";
  }
  const normalizedTitle = String(detail.title || "").trim();
  if (normalizedTitle && normalizedTitle !== "新对话") {
    return normalizedTitle;
  }

  // 兼容旧的 Plan continuation：session head 可能被空 query 覆盖，但首个 run 仍保留原问题。
  const firstQuery = detail.runs?.find(
    (run) => getRunQuery(run).trim()
  );
  const firstQueryText = firstQuery ? getRunQuery(firstQuery) : "";
  const normalizedQuery = firstQueryText.trim();
  if (normalizedQuery) {
    return normalizedQuery.length <= 30
      ? normalizedQuery
      : normalizedQuery.slice(0, 30);
  }

  return normalizedTitle || (detail.sessionId ? `会话 ${detail.sessionId}` : "新对话");
}

/**
 * 首次 session 请求只还原 run 的轻量摘要壳，不读取响应中的 replayFrames。
 */
export function hydrateConversationFromSummaryPage(
  page: ConversationHistoryPage
): CHAT.ConversationHistory {
  const chatList = (page.runs || []).map((run) => hydrateRunSummary(page, run));
  return buildConversationHistory(page, chatList);
}

/**
 * 兼容已有 rich detail 调用方：有 replayFrames 的 run 走完整回放，没有的 run
 * 仍保持为 summary shell。
 */
export function hydrateConversationFromReplayFrames(
  detail: ConversationHistoryPage | ConversationHistoryDetail
): CHAT.ConversationHistory {
  const chatList = (detail.runs || []).map((run) =>
    hydrateRunSummary(detail, run)
  );
  return buildConversationHistory(detail, chatList);
}

/**
 * run 的控制壳：只保留发送、停止、HITL 与文件刷新需要的事实。
 * 可见轨迹一律由 canonical 行投影提供，这里不再重建 tasks / conclusion。
 */
function buildRunControlShell(
  detail: ConversationHistoryPage | ConversationHistoryDetail,
  run: ConversationRunSummary | ConversationRunReplay
): CHAT.ChatItem {
  const summary = toRunSummary(run);
  const status = normalizeRunStatus(summary.status);
  const backgroundResult =
    summary.turnOrigin === "backgroundResult" ||
    (!summary.turnOrigin && summary.runKind === "background_wake");
  return {
    sessionId: detail.sessionId,
    requestId: summary.requestId,
    query: getRunQuery(run) || "",
    backgroundWake: backgroundResult || undefined,
    runKind: backgroundResult ? "background_wake" : "user",
    files: [],
    responseType: "txt",
    agentType: resolveConversationAgentType(detail.collaborationMode),
    loading: status === "RUNNING",
    forceStop: status === "STOPPED",
    tasks: [],
    thought: "",
    response: "",
    taskStatus: 0,
    tip: status === "WAITING_INPUT" ? "需要你的帮助" : "",
    multiAgent: { tasks: [] },
    timeline: [],
    startedAt: summary.startedAt,
    finishedAt: summary.finishedAt,
    replayLoaded: false,
    replayAvailable: Boolean(summary.hasReplay),
    runDurationMs: summary.durationMs,
    runTimingSource: "ledger",
    ...(summary.contextUsage
      ? {
          contextUsage: {
            max: summary.contextUsage.max,
            ...(typeof summary.contextUsage.used === "number"
              ? { used: summary.contextUsage.used }
              : {}),
            promptTokens: summary.contextUsage.promptTokens,
            ...(typeof summary.contextUsage.completionTokens === "number"
              ? { completionTokens: summary.contextUsage.completionTokens }
              : {}),
            ...(summary.contextUsage.source
              ? { source: summary.contextUsage.source }
              : {}),
            ...(typeof summary.contextUsage.sys === "number"
              ? { sys: summary.contextUsage.sys }
              : {}),
            ...(typeof summary.contextUsage.tools === "number"
              ? { tools: summary.contextUsage.tools }
              : {}),
            ...(typeof summary.contextUsage.history === "number"
              ? { history: summary.contextUsage.history }
              : {}),
            ...(summary.contextUsage.breakdown?.length
              ? { breakdown: summary.contextUsage.breakdown }
              : {}),
            ...(summary.contextUsage.method
              ? { method: summary.contextUsage.method }
              : {}),
            ...(summary.contextUsage.confidence
              ? { confidence: summary.contextUsage.confidence }
              : {}),
            ...(summary.contextUsage.tokenizer
              ? { tokenizer: summary.contextUsage.tokenizer }
              : {}),
          },
        }
      : {}),
    metrics: { status },
  } as unknown as CHAT.ChatItem;
}

export function hydrateRunSummary(
  detail: ConversationHistoryPage | ConversationHistoryDetail,
  run: ConversationRunSummary | ConversationRunReplay
): CHAT.ChatItem {
  return buildRunControlShell(detail, run);
}

export function hydrateRunReplay(
  detail: ConversationHistoryPage | ConversationHistoryDetail,
  run: ConversationRunReplay
): CHAT.ChatItem {
  return buildRunControlShell(detail, run);
}

/**
 * 把下一页 summary 合并到现有会话。已有 requestId 的 chat 保持原对象，避免
 * 分页响应把已经 replay 或仍在流式更新的 run 覆盖掉。
 */
export function mergeConversationHistoryPage(
  conversation: CHAT.ConversationHistory,
  page: ConversationHistoryPage
): CHAT.ConversationHistory {
  const incoming = (page.runs || []).map((run) => hydrateRunSummary(page, run));
  const chatList = mergeSummaryChatsByRequestId(conversation.chatList, incoming);
  const createdAt = toTimestamp(page.startedAt, conversation.createdAt);
  const updatedAt = toTimestamp(page.lastActiveAt, conversation.updatedAt);
  const localTitle = resolveConversationDisplayTitle(conversation);
  const adoption = resolveTitleAdoption(
    localTitle,
    conversation.titleSource,
    page.title,
    page.titleSource
  );
  const title = adoption.adopt
    ? adoption.title
    : localTitle || toConversationHistoryTitle(page);
  const titleSource = adoption.adopt
    ? adoption.titleSource
    : normalizeSessionTitleSource(conversation.titleSource ?? page.titleSource);

  return {
    ...conversation,
    sessionId: page.sessionId || conversation.sessionId,
    title,
    titleSource,
    collaborationMode: normalizeCollaborationMode(page.collaborationMode),
    mainAgentKey: page.mainAgentKey ?? conversation.mainAgentKey,
    createdAt,
    updatedAt,
    chatTitle: title,
    chatList,
    historyNextCursor: page.nextCursor ?? null,
    historyHasMore: page.hasMore ?? Boolean(page.nextCursor),
  };
}

/**
 * 用单 run rich replay 替换目标 requestId；其它 run、已加载状态和顺序全部保留。
 * 若目标不在当前 summary 页，直接追加，供 follow_idle 恢复漏掉的 run。
 *
 * RUNNING run 的账本回放不包含进行中的流式正文 / 思考（这些只在 LLM 调用结束时落库），
 * 所以本地已经有实时内容时不能用账本整块替换；否则刷新后的思考会被短暂清空。
 * 等 run 进入终态后，replay 状态不再是 RUNNING，仍按账本完整替换。
 */
export function mergeRunReplayIntoConversation(
  conversation: CHAT.ConversationHistory,
  replay: ConversationRunReplay
): CHAT.ConversationHistory {
  const detail: ConversationHistoryPage = {
    sessionId: conversation.sessionId,
    title: conversation.title,
    status: "",
    collaborationMode: conversation.collaborationMode,
    mainAgentKey: conversation.mainAgentKey,
    runCount: conversation.chatList.length,
    finishedRunCount: 0,
    failedRunCount: 0,
    runs: [],
  };
  const replayChat = hydrateRunReplay(detail, replay);
  // 旧 replay 可能没有 typed turnOrigin；若本端已经通过 run_wake 标记过这一轮，
  // 合并时保留标记，避免刷新/补回放把唤醒轮重新并回上一轮。
  const existingReplayChat = (conversation.chatList || []).find(
    (chat) => chat.requestId === replay.requestId
  );
  const replayBackgroundResult =
    replay.turnOrigin === "backgroundResult" ||
    (!replay.turnOrigin && replay.runKind === "background_wake");
  if (replayBackgroundResult) {
    replayChat.backgroundWake = true;
    replayChat.runKind = "background_wake";
  } else if (existingReplayChat?.backgroundWake) {
    replayChat.backgroundWake = true;
  }
  const keepLiveRunningChat =
    normalizeRunStatus(replay.status) === "RUNNING"
      ? (conversation.chatList || []).find(
          (chat) =>
            chat.requestId === replay.requestId &&
            isRunningChat(chat) &&
            hasLiveRunContent(chat)
        )
      : undefined;
  const nextChatList: CHAT.ChatItem[] = [];
  const seenRequestIds = new Set<string>();
  let replaced = false;

  for (const chat of conversation.chatList || []) {
    const requestId = chat.requestId;
    if (requestId && seenRequestIds.has(requestId)) {
      continue;
    }
    if (requestId) {
      seenRequestIds.add(requestId);
    }
    if (requestId === replay.requestId) {
      if (!replaced) {
        nextChatList.push(keepLiveRunningChat || replayChat);
        replaced = true;
      }
      continue;
    }
    nextChatList.push(chat);
  }

  if (!replaced) {
    nextChatList.push(replayChat);
  }

  return {
    ...conversation,
    chatList: nextChatList,
  };
}

/** 账本状态仍为 RUNNING，且本地已有可展示的实时内容。 */
function isRunningChat(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return false;
  }
  const status = String(chat.metrics?.status || "").toUpperCase();
  if (status) {
    return status === "RUNNING";
  }
  return Boolean(chat.loading);
}

function hasText(value: unknown): boolean {
  return typeof value === "string" && value.trim().length > 0;
}

/**
 * 本地是否已有可展示的 run 内容。
 *
 * 比 {@link isContentlessRunChat} 更宽：正文 / 思考也算内容，避免把正在流式输出的
 * 答案当成空壳用账本替换掉。
 */
function hasLiveRunContent(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return false;
  }
  return Boolean(
    hasConclusionContent(chat.conclusion) ||
      hasText(chat.thought) ||
      hasText(chat.response) ||
      (chat.tasks || []).some((group) =>
        (group || []).some((task) => Boolean(task))
      ) ||
      chat.plan ||
      (chat.timeline?.length || 0) > 0
  );
}

/**
 * 本地聊天是否还是"空壳"（没有任何已重建的过程/正文内容）。
 *
 * 刷新或切会话回来时，历史 hydrate 只给 summary 壳；RUNNING run 的进行中
 * 流式正文既不在账本回放里，也不能靠带游标的 SSE 续绑拿回（游标之前的帧被去重丢弃）。
 * 这种情况下 follow 必须从 seq=0 全量重放。
 */
export function isContentlessRunChat(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return true;
  }
  return (
    !hasConclusionContent(chat.conclusion) &&
    !(chat.tasks?.length) &&
    !chat.plan &&
    !(chat.timeline?.length)
  );
}

function buildConversationHistory(
  detail: ConversationHistoryPage | ConversationHistoryDetail,
  chatList: CHAT.ChatItem[]
): CHAT.ConversationHistory {
  const createdAt = toTimestamp(detail.startedAt);
  const updatedAt = toTimestamp(detail.lastActiveAt, createdAt);
  const title = toConversationHistoryTitle(detail);
  const titleSource = normalizeSessionTitleSource(
    detail.titleSource ??
      (title !== "新对话" && title !== detail.title ? "first_input" : "default")
  );

  return {
    id: `conversation-${detail.sessionId}`,
    sessionId: detail.sessionId,
    title,
    titleSource,
    productType: GENERIC_TASK_PRODUCT.type,
    collaborationMode: normalizeCollaborationMode(detail.collaborationMode),
    mainAgentKey: detail.mainAgentKey ?? null,
    mainAgentDisplayName:
      detail.collaborationMode === "cluster"
        ? "协调者"
        : detail.mainAgentKey === "general-purpose"
          ? "通用助手"
          : null,
    sessionModel: detail.model ?? null,
    sessionThinking: detail.thinking ?? null,
    sessionThinkingEffort: detail.thinkingEffort ?? null,
    createdAt,
    updatedAt,
    chatTitle: title,
    chatList,
    historyNextCursor: detail.nextCursor ?? null,
    historyHasMore: detail.hasMore ?? Boolean(detail.nextCursor),
  };
}

function mergeSummaryChatsByRequestId(
  existing: CHAT.ChatItem[],
  incoming: CHAT.ChatItem[]
) {
  const result: CHAT.ChatItem[] = [];
  const seenRequestIds = new Set<string>();

  for (const chat of existing || []) {
    const requestId = chat.requestId;
    if (requestId && seenRequestIds.has(requestId)) {
      continue;
    }
    if (requestId) {
      seenRequestIds.add(requestId);
    }
    result.push(chat);
  }

  for (const chat of incoming) {
    const requestId = chat.requestId;
    if (!requestId || seenRequestIds.has(requestId)) {
      continue;
    }
    seenRequestIds.add(requestId);
    result.push(chat);
  }

  return result;
}

/** 真实轨迹（不含仅由 summary 合成出来的 conclusion）。 */
function hasTraceFacts(chat: CHAT.ChatItem): boolean {
  const hasRenderableTask = (
    task: CHAT.Task | MESSAGE.Task
  ) => Boolean(
    task.messageType
      || task.messageId
      || task.result
      || task.taskSummary
  );
  return Boolean(
    (chat.tasks || []).some(
      (group) => Array.isArray(group) && group.some(hasRenderableTask)
    )
    || chat.timeline?.length
    || chat.response?.trim()
    || chat.thought?.trim()
  );
}

function hasChatTrace(chat: CHAT.ChatItem): boolean {
  return hasTraceFacts(chat) || hasConclusionContent(chat.conclusion);
}

/**
 * 将轻量会话摘要合并到本地会话时，只刷新 run 元数据，不覆盖已经收到的事实轨迹。
 * 摘要接口不携带 tasks/timeline，不能用它替换实时或已回放的 ChatItem。
 */
export function mergeConversationSummaryPreservingTrace(
  existing: CHAT.ConversationHistory,
  summary: ConversationHistoryPage,
  hydrated?: CHAT.ConversationHistory | null
): CHAT.ConversationHistory {
  if (
    existing.sessionId
    && summary.sessionId
    && existing.sessionId !== summary.sessionId
  ) {
    return existing;
  }
  const existingByRequestId = new Map(
    (existing.chatList || [])
      .filter((chat) => chat.requestId)
      .map((chat) => [chat.requestId, chat])
  );
  const hydratedByRequestId = new Map(
    (hydrated?.chatList || [])
      .filter((chat) => chat.requestId)
      .map((chat) => [chat.requestId, chat])
  );
  const incoming = (summary.runs || []).map((run) =>
    hydrateRunSummary(summary, run)
  );
  const seenRequestIds = new Set<string>();
  const chatList: CHAT.ChatItem[] = [];

  for (const summaryChat of incoming) {
    const requestId = summaryChat.requestId;
    const localChat = requestId ? existingByRequestId.get(requestId) : undefined;
    const hydratedChat = requestId
      ? hydratedByRequestId.get(requestId)
      : undefined;
    if (requestId) {
      seenRequestIds.add(requestId);
    }
    // 只有「已加载回放」或「有真实事实轨迹」才值得保留本地对象。
    // summary 合成的 conclusion 不算：它会让只用摘要拼出来的空壳
    // 把已经加载好的回放挤掉。
    const keepLocalTrace = Boolean(
      localChat && (localChat.replayLoaded || hasTraceFacts(localChat))
    );
    if (
      !localChat ||
      (!keepLocalTrace && Boolean(hydratedChat && hasChatTrace(hydratedChat)))
    ) {
      chatList.push(
        hydratedChat && hasChatTrace(hydratedChat) ? hydratedChat : summaryChat
      );
      continue;
    }
    const summaryStatus = String(summaryChat.metrics?.status || "").toUpperCase();
    const summaryStillRunning = summaryStatus === "RUNNING";

    chatList.push({
      ...summaryChat,
      ...localChat,
      sessionId: summaryChat.sessionId || localChat.sessionId,
      requestId: summaryChat.requestId || localChat.requestId,
      query: localChat.query || summaryChat.query,
      metrics: {
        ...(summaryChat.metrics || {}),
        ...(localChat.metrics || {}),
        status: summaryChat.metrics?.status || localChat.metrics?.status,
      },
      loading: summaryStillRunning ? localChat.loading : summaryChat.loading,
      // RUNNING -> 终态时必须同步 refresh 取消/提示语义，否则停止后的会话
      // 会继续停在 STOPPED 阶段，或 WAITING_INPUT 的旧提示一直不消失。
      forceStop: summaryStillRunning
        ? localChat.forceStop
        : summaryChat.forceStop ?? localChat.forceStop,
      tip: summaryStillRunning ? localChat.tip : summaryChat.tip ?? localChat.tip,
      replayLoaded: localChat.replayLoaded,
      replayAvailable: localChat.replayAvailable ?? summaryChat.replayAvailable,
      runDurationMs: localChat.runDurationMs ?? summaryChat.runDurationMs,
      runTimingSource: localChat.runTimingSource ?? summaryChat.runTimingSource,
    });
  }

  for (const localChat of existing.chatList || []) {
    if (!localChat.requestId || seenRequestIds.has(localChat.requestId)) {
      continue;
    }
    chatList.push(localChat);
  }

  const localTitle = resolveConversationDisplayTitle(existing);
  const adoption = resolveTitleAdoption(
    localTitle,
    existing.titleSource,
    summary.title,
    summary.titleSource
  );
  const title = adoption.adopt
    ? adoption.title
    : localTitle || toConversationHistoryTitle(summary);
  const titleSource = adoption.adopt
    ? adoption.titleSource
    : normalizeSessionTitleSource(existing.titleSource ?? summary.titleSource);

  return {
    ...existing,
    sessionId: summary.sessionId || existing.sessionId,
    title,
    titleSource,
    chatTitle: title,
    collaborationMode: normalizeCollaborationMode(summary.collaborationMode),
    mainAgentKey: summary.mainAgentKey ?? existing.mainAgentKey,
    sessionModel: summary.model ?? existing.sessionModel,
    sessionThinking: summary.thinking ?? existing.sessionThinking,
    sessionThinkingEffort: summary.thinkingEffort ?? existing.sessionThinkingEffort,
    createdAt: toTimestamp(summary.startedAt, existing.createdAt),
    updatedAt: toTimestamp(summary.lastActiveAt, existing.updatedAt),
    chatList,
    historyNextCursor: summary.nextCursor ?? null,
    historyHasMore: summary.hasMore ?? Boolean(summary.nextCursor),
  };
}

function getRunQuery(run: ConversationRunSummary | ConversationRunReplay) {
  return isRunReplay(run)
    ? String(run.queryText || "")
    : String(run.queryPreview || "");
}

function toRunSummary(
  run: ConversationRunSummary | ConversationRunReplay
): ConversationRunSummary {
  if (!isRunReplay(run)) {
    return run;
  }
  return {
    requestId: run.requestId,
    status: run.status,
    runKind: run.runKind,
    turnOrigin: run.turnOrigin,
    originMeta: run.originMeta,
    queryPreview: run.queryText,
    finalSummaryPreview: run.finalSummaryText,
    finalSummaryText: run.finalSummaryText,
    entryAgent: run.entryAgent,
    contextUsage: run.contextUsage,
    llmCallCount: run.llmCallCount,
    toolCallCount: run.toolCallCount,
    artifactCount: run.artifactCount,
    startedAt: run.startedAt,
    finishedAt: run.finishedAt,
    durationMs: run.durationMs,
    hasReplay: true,
  };
}

function toTimestamp(value?: string | null, fallback = Date.now()) {
  if (!value) {
    return fallback;
  }
  const parsed = Date.parse(value);
  return Number.isFinite(parsed) ? parsed : fallback;
}

function resolveConversationAgentType(collaborationMode?: string | null) {
  return normalizeCollaborationMode(collaborationMode) === "cluster"
    ? AGENT_TYPE_PLAN_SOLVE
    : AGENT_TYPE_REACT;
}
