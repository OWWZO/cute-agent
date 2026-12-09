import {
  desktopControlApi,
  dispatchDesktopControlResume,
  type DesktopControlResumeEventDetail,
} from "@/services/desktopControl";
import { applyWaitingUserInputState } from "@/components/ChatView/streamState";

/**
 * 恢复桌面控制的控制状态并派发未完成的 resume。
 * 卡片本身由 canonical 行渲染，这里只改 loading / status。
 */
export function mergePendingDesktopControls(
  conversation: CHAT.ConversationHistory,
  pending: Record<string, unknown>[]
): { conversation: CHAT.ConversationHistory; autoResumes: DesktopControlResumeEventDetail[] } {
  if (!conversation?.chatList?.length || !pending?.length) {
    return {
      conversation,
      autoResumes: [],
    };
  }
  const autoResumes: DesktopControlResumeEventDetail[] = [];
  const nextList = [...conversation.chatList];
  for (const payload of pending) {
    const controlId = String(payload.controlId || "");
    const status = String(payload.status || "pending");
    const resumeRequestId = String(payload.resumeRequestId || "");
    const lastIndex = nextList.length - 1;
    const target = nextList[lastIndex];
    if (!target) {
      continue;
    }
    if (status === "pending") {
      nextList[lastIndex] = applyWaitingUserInputState(target);
    }
    if (status !== "pending" && resumeRequestId) {
      autoResumes.push({
        resumeRequestId,
        sessionId: String(payload.sessionId || conversation.sessionId || ""),
        controlId,
      });
    }
  }
  return {
    conversation: {
      ...conversation,
      chatList: nextList,
    },
    autoResumes,
  };
}

export async function restoreDesktopControlsForSession(
  conversation: CHAT.ConversationHistory
): Promise<CHAT.ConversationHistory> {
  const sessionId = conversation.sessionId;
  if (!sessionId) {
    return conversation;
  }
  try {
    const pending = await desktopControlApi.pending(sessionId);
    const { conversation: next, autoResumes } = mergePendingDesktopControls(
      conversation,
      Array.isArray(pending) ? pending : []
    );
    for (const item of autoResumes) {
      dispatchDesktopControlResume(item);
    }
    return next;
  } catch (error) {
    console.warn("恢复 DesktopControl pending 失败", error);
    return conversation;
  }
}
