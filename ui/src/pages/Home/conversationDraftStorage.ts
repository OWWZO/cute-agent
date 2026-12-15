const CONVERSATION_DRAFT_PREFIX = "cute.conversationDraft.v1:";

function storageKey(scope: string) {
  return `${CONVERSATION_DRAFT_PREFIX}${scope || "default"}`;
}

export function readConversationDrafts(scope: string): Record<string, string> {
  if (typeof window === "undefined") {
    return {};
  }
  try {
    const raw = window.sessionStorage.getItem(storageKey(scope));
    if (!raw) {
      return {};
    }
    const parsed: unknown = JSON.parse(raw);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return {};
    }
    const drafts: Record<string, string> = {};
    for (const [sessionId, draft] of Object.entries(parsed)) {
      if (typeof draft === "string" && draft) {
        drafts[sessionId] = draft;
      }
    }
    return drafts;
  } catch {
    return {};
  }
}

export function writeConversationDrafts(
  scope: string,
  drafts: Record<string, string>
): void {
  if (typeof window === "undefined") {
    return;
  }
  try {
    const compact: Record<string, string> = {};
    for (const [sessionId, draft] of Object.entries(drafts)) {
      if (draft) {
        compact[sessionId] = draft;
      }
    }
    if (Object.keys(compact).length === 0) {
      window.sessionStorage.removeItem(storageKey(scope));
      return;
    }
    window.sessionStorage.setItem(storageKey(scope), JSON.stringify(compact));
  } catch {
    // 存储不可用时只影响刷新恢复，不影响当前会话输入。
  }
}
