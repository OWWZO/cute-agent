import type {
  ConversationHistoryPage,
  ConversationRunSummary,
} from "@/services/agentConversation";
import { GENERIC_TASK_PRODUCT } from "@/utils/constants";
import { normalizeCollaborationMode } from "@/utils/agentMode";
import {
  normalizeSessionTitleSource,
  resolveConversationDisplayTitle,
  resolveTitleAdoption,
} from "@/utils/conversationTitle";

type ConversationHistoryTitleDetail = Pick<
  ConversationHistoryPage,
  "title" | "sessionId"
> & {
  runs?: ConversationRunSummary[];
};

export function toConversationHistoryTitle(
  detail?: ConversationHistoryTitleDetail | null
) {
  if (!detail) {
    return "新对话";
  }
  const normalizedTitle = String(detail.title || "").trim();
  if (normalizedTitle && normalizedTitle !== "新对话") {
    return normalizedTitle;
  }
  const firstQuery = detail.runs?.find((run) => getRunQuery(run).trim());
  const normalizedQuery = firstQuery ? getRunQuery(firstQuery).trim() : "";
  if (normalizedQuery) {
    return normalizedQuery.length <= 30
      ? normalizedQuery
      : normalizedQuery.slice(0, 30);
  }
  return normalizedTitle || (detail.sessionId ? `会话 ${detail.sessionId}` : "新对话");
}

export function toConversationHistory(
  detail: ConversationHistoryPage
): CHAT.ConversationHistory {
  const createdAt = toTimestamp(detail.startedAt);
  const updatedAt = toTimestamp(detail.lastActiveAt, createdAt);
  const title = toConversationHistoryTitle(detail);
  const titleSource = normalizeSessionTitleSource(
    detail.titleSource ??
      (title !== "新对话" && title !== detail.title ? "first_input" : "default")
  );
  const latestRun = detail.runs?.[detail.runs.length - 1];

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
    status: detail.status,
    latestQueryText: detail.latestQueryPreview || (latestRun ? getRunQuery(latestRun) : ""),
    runCount: detail.runCount,
    finishedRunCount: detail.finishedRunCount,
    failedRunCount: detail.failedRunCount,
  };
}

/**
 * 用服务端会话摘要更新本地元数据。展示行由 conversationProjectionStore 维护，
 * 这里不合并任何行集合。
 */
export function mergeConversationHistoryMetadata(
  existing: CHAT.ConversationHistory,
  summary: ConversationHistoryPage
): CHAT.ConversationHistory {
  if (
    existing.sessionId &&
    summary.sessionId &&
    existing.sessionId !== summary.sessionId
  ) {
    return existing;
  }
  const incoming = toConversationHistory(summary);
  const localTitle = resolveConversationDisplayTitle(existing);
  const adoption = resolveTitleAdoption(
    localTitle,
    existing.titleSource,
    incoming.title,
    incoming.titleSource
  );
  const title = adoption.adopt ? adoption.title : localTitle || incoming.title;
  const titleSource = adoption.adopt
    ? adoption.titleSource
    : normalizeSessionTitleSource(existing.titleSource ?? incoming.titleSource);

  return {
    ...existing,
    ...incoming,
    id: existing.id || incoming.id,
    title,
    titleSource,
    chatTitle: title,
    createdAt: existing.createdAt || incoming.createdAt,
    updatedAt: Math.max(existing.updatedAt || 0, incoming.updatedAt || 0),
    sessionTasks: existing.sessionTasks ?? incoming.sessionTasks,
  };
}

function getRunQuery(run: ConversationRunSummary) {
  return String(run.queryPreview || "");
}

function toTimestamp(value?: string | null, fallback = Date.now()) {
  if (!value) {
    return fallback;
  }
  const parsed = Date.parse(value);
  return Number.isFinite(parsed) ? parsed : fallback;
}
