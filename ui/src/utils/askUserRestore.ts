import {
  askUserApi,
  dispatchAskUserResume,
  type AskUserResumeEventDetail,
} from "@/services/askUser";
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

/**
 * 刷新后恢复 AskUserQuestion 的控制状态：pending → WAITING_INPUT，
 * answered 且未续跑 → 自动派发 resume。卡片本身由 canonical 行渲染。
 */
export function mergePendingAskUserQuestions(
  conversation: CHAT.ConversationHistory,
  pending: Record<string, unknown>[]
): { conversation: CHAT.ConversationHistory; autoResumes: AskUserResumeEventDetail[] } {
  if (!conversation?.chatList?.length || !pending?.length) {
    return { conversation, autoResumes: [] };
  }

  const chatList = cloneChatListForHITL(conversation);
  const autoResumes: AskUserResumeEventDetail[] = [];

  for (const payload of pending) {
    const questionId = String(payload.questionId || "");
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
    } else if (clientStatus === "answered") {
      const resumeRequestId = String(payload.resumeRequestId || "");
      const intent = resolveHitlResumeIntent(persistenceStatus);
      if (intent === "submit") {
        // 答案已落库但续跑未发出：补发 resume。resumeHitlRun 会把源轮原地替换成
        // requestId = resumeRequestId，不会留下僵尸源轮，所以标源轮是安全的。
        chat = markChatResuming(chat);
        if (resumeRequestId) {
          autoResumes.push({
            resumeRequestId,
            sessionId: String(payload.sessionId || conversation.sessionId || ""),
            questionId,
            answers:
              payload.answers && typeof payload.answers === "object"
                ? (payload.answers as Record<string, string>)
                : undefined,
          });
        }
      } else if (intent === "observe") {
        // 续跑正在飞：绝不能重发 resume（后端会 409「续跑已在进行中」）。
        // 同时「运行中」必须标在续跑轮上而不是源轮——否则续跑收口后源轮会成为
        // 唯一可 follow 的轮，观察流挂到一个早已没有投影的 requestId 上。
        const resumeIndex = resumeRequestId
          ? chatList.findIndex((item) => item.requestId === resumeRequestId)
          : -1;
        if (resumeIndex >= 0 && resumeIndex !== index) {
          chat = markChatSettled(chat);
          chatList[resumeIndex] = markChatResuming(chatList[resumeIndex]);
        } else {
          // 历史分页里还没有续跑轮：退回标源轮，保证界面上仍有「在跑」的指示
          chat = markChatResuming(chat);
        }
      } else {
        chat = markChatSettled(chat);
      }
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

export async function restoreAskUserQuestionsForSession(
  conversation: CHAT.ConversationHistory
): Promise<CHAT.ConversationHistory> {
  const sessionId = conversation?.sessionId;
  if (!sessionId) {
    return conversation;
  }
  try {
    const pending = await askUserApi.pending(sessionId);
    const { conversation: next, autoResumes } = mergePendingAskUserQuestions(
      conversation,
      Array.isArray(pending) ? pending : []
    );
    scheduleHitlResumeDispatch("ask-user", autoResumes, dispatchAskUserResume);
    return next;
  } catch (error) {
    console.warn("恢复 AskUserQuestion pending 失败", error);
    return conversation;
  }
}
