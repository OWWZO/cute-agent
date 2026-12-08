import type { CollaborationMode } from "@/utils/agentMode";

/**
 * 尚未提交的本地会话草稿。
 *
 * 草稿不是已落库会话：只有首条消息真正发送时才提升为 ConversationHistory。
 * sessionId 在草稿创建时生成，并在整条提交链路中保持不变。
 */
export type ConversationDraft = {
  draftId: string;
  sessionId: string;
  productType: string;
  collaborationMode: CollaborationMode;
  mainAgentKey: string | null;
  mainAgentDisplayName: string;
  createdAt: number;
};

/**
 * 一次提交的不可变身份快照。
 *
 * 提交路径只读这个值，不再从可变的“当前会话”推导目标，避免新建任务与
 * 首条发送靠得太近时把消息写进上一个会话。
 */
export type ConversationTarget = {
  conversationId: string;
  sessionId: string;
  productType: string;
  collaborationMode: CollaborationMode;
  mainAgentKey: string | null;
};

type ConversationIdentity = {
  id: string;
  sessionId: string;
  productType: string;
  collaborationMode?: string;
  mainAgentKey?: string | null;
};

function normalizeCollaborationMode(
  mode: string | undefined
): CollaborationMode {
  return mode === "cluster" ? "cluster" : "normal";
}

export function toConversationTarget(
  conversation: ConversationIdentity
): ConversationTarget {
  const collaborationMode = normalizeCollaborationMode(
    conversation.collaborationMode
  );
  return {
    conversationId: conversation.id,
    sessionId: conversation.sessionId,
    productType: conversation.productType,
    collaborationMode,
    mainAgentKey:
      collaborationMode === "cluster"
        ? null
        : conversation.mainAgentKey?.trim() || null,
  };
}

export function toConversationTargetFromDraft(
  draft: ConversationDraft
): ConversationTarget {
  return {
    conversationId: draft.draftId,
    sessionId: draft.sessionId,
    productType: draft.productType,
    collaborationMode: draft.collaborationMode,
    mainAgentKey:
      draft.collaborationMode === "cluster"
        ? null
        : draft.mainAgentKey?.trim() || null,
  };
}

export function resolveConversationTarget(
  draft: ConversationDraft | null | undefined,
  conversation: ConversationIdentity
): ConversationTarget {
  return draft
    ? toConversationTargetFromDraft(draft)
    : toConversationTarget(conversation);
}
