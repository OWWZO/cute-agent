import {
  dispatchPlanApprovalResume,
  planApprovalApi,
  type PlanApprovalResumeEventDetail,
} from "@/services/planApproval";
import { applyWaitingUserInputState } from "@/components/ChatView/streamState";
import {
  cloneChatListForHITL,
  commitHITLChat,
  markChatResuming,
  markChatSettled,
  resolveHITLChatIndex,
  resolveHitlResumeIntent,
  scheduleHitlResumeDispatch,
} from "@/utils/hitlResumeIntent";

export function mergePendingPlanApprovals(
  conversation: CHAT.ConversationHistory,
  pending: Record<string, unknown>[]
): { conversation: CHAT.ConversationHistory; autoResumes: PlanApprovalResumeEventDetail[] } {
  if (!conversation?.chatList?.length || !pending?.length) {
    return {
      conversation,
      autoResumes: [],
    };
  }

  const chatList = cloneChatListForHITL(conversation);
  const autoResumes: PlanApprovalResumeEventDetail[] = [];

  for (const payload of pending) {
    const approvalId = String(payload.approvalId || "");
    const requestId = String(payload.requestId || "");
    const clientStatus = String(payload.status || "pending").toLowerCase();
    const persistenceStatus = String(payload.persistenceStatus || "").toUpperCase();
    const index = resolveHITLChatIndex(chatList, requestId);
    if (index < 0) {
      continue;
    }

    let chat = chatList[index];

    if (clientStatus === "pending") {
      chat = applyWaitingUserInputState(chat);
    } else if (clientStatus === "decided") {
      const resumeRequestId = String(payload.resumeRequestId || "");
      const intent = resolveHitlResumeIntent(persistenceStatus);
      if (intent === "submit") {
        chat = markChatResuming(chat);
        if (resumeRequestId) {
          autoResumes.push({
            resumeRequestId,
            sessionId: String(payload.sessionId || conversation.sessionId || ""),
            approvalId,
            ...(typeof payload.approved === "boolean"
              ? { approved: payload.approved }
              : {}),
          });
        }
      } else if (intent === "observe") {
        // 续跑正在飞：不重发 resume（否则后端 409），并把「运行中」标到续跑轮，
        // 避免续跑收口后源轮成为唯一可 follow 的轮、观察流挂到无投影的 requestId。
        const resumeIndex = resumeRequestId
          ? chatList.findIndex((item) => item.requestId === resumeRequestId)
          : -1;
        if (resumeIndex >= 0 && resumeIndex !== index) {
          chat = markChatSettled(chat);
          chatList[resumeIndex] = markChatResuming(chatList[resumeIndex]);
        } else {
          chat = markChatResuming(chat);
        }
      } else {
        chat = markChatSettled(chat);
      }
    } else if (clientStatus === "cancelled" || clientStatus === "timeout") {
      chat = {
        ...chat,
        loading: false,
        tip: "",
        metrics: {
          ...(chat.metrics || {}),
          status: "FAILED",
        },
      };
    }

    commitHITLChat(chatList, index, chat);
  }

  return {
    conversation: {
      ...conversation,
      chatList,
    },
    autoResumes,
  };
}

export async function restorePlanApprovalsForSession(
  conversation: CHAT.ConversationHistory
): Promise<CHAT.ConversationHistory> {
  const sessionId = conversation?.sessionId;
  if (!sessionId) {
    return conversation;
  }
  try {
    const pending = await planApprovalApi.pending(sessionId);
    const { conversation: next, autoResumes } = mergePendingPlanApprovals(
      conversation,
      Array.isArray(pending) ? pending : []
    );
    scheduleHitlResumeDispatch(
      "plan-approval",
      autoResumes,
      dispatchPlanApprovalResume
    );
    return next;
  } catch (error) {
    console.warn("恢复 PlanApproval pending 失败", error);
    return conversation;
  }
}
