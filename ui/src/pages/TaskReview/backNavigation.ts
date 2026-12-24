import type { NavigateFunction } from "react-router-dom";

/**
 * Back navigation for the task-review pages.
 *
 * Entry paths differ, so "back" cannot be a single hard-coded target:
 * - From a chat answer, ChatView pushState()s `/?view=task-review&sessionId=...`
 *   (history.state stays null), so history back returns to the conversation.
 * - From the sidebar, Home switches `?view=` with replace, so there is no
 *   in-app entry to go back to; returning to `/` shows the chat/session list.
 * - Direct `/task-review` or `/task-review/:jobId` deep links may have no
 *   in-app history at all; fall back instead of leaving the app.
 * - Starting a review replaces the entry with the detail page and marks it,
 *   so back from the detail returns to the conversation it came from.
 */
export interface TaskReviewBackInput {
  historyLength: number;
  /** React Router entry index (history.state.idx); null for pushState entries. */
  historyIndex: number | null;
  /** Embedded session flow entered via ChatView pushState (state === null). */
  fromChatPushState: boolean;
  /** Detail page reached by start() replacing the embedded review entry. */
  backToChatMarker: boolean;
  /** False when the caller knows there is no meaningful previous page. */
  preferHistoryBack: boolean;
  fallbackPath: string;
}

export type TaskReviewBackAction =
  | { type: "back" }
  | { type: "fallback"; path: string };

export function readHistoryIndex(): number | null {
  if (typeof window === "undefined") return null;
  const state = window.history.state as { idx?: unknown } | null;
  return typeof state?.idx === "number" ? state.idx : null;
}

export function resolveTaskReviewBack(
  input: TaskReviewBackInput
): TaskReviewBackAction {
  if (!input.preferHistoryBack || input.historyLength <= 1) {
    return { type: "fallback", path: input.fallbackPath };
  }
  if (input.fromChatPushState || input.backToChatMarker) {
    return { type: "back" };
  }
  if (input.historyIndex !== null && input.historyIndex > 0) {
    return { type: "back" };
  }
  return { type: "fallback", path: input.fallbackPath };
}

export function goBackOrFallback(
  navigate: NavigateFunction,
  input: Omit<TaskReviewBackInput, "historyLength" | "historyIndex"> &
    Partial<Pick<TaskReviewBackInput, "historyLength" | "historyIndex">>
) {
  const action = resolveTaskReviewBack({
    historyLength:
      input.historyLength ??
      (typeof window === "undefined" ? 1 : window.history.length),
    historyIndex:
      input.historyIndex !== undefined
        ? input.historyIndex
        : readHistoryIndex(),
    fromChatPushState: input.fromChatPushState,
    backToChatMarker: input.backToChatMarker,
    preferHistoryBack: input.preferHistoryBack,
    fallbackPath: input.fallbackPath,
  });
  if (action.type === "back") {
    navigate(-1);
  } else {
    navigate(action.path, { replace: true });
  }
}
