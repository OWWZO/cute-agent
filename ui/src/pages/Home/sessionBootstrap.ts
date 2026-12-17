import type {
  ConversationHistoryPage,
  ConversationSessionItem,
} from "@/services/agentConversation";

export type SessionRestoreReason = "reload" | "cold_start";

/**
 * 会话是否已经落库。
 *
 * 首轮消息的写入顺序是“先建 session 行，再建 run 行”，因此 `runs=[]`
 * 只代表首轮还没可见，不代表会话不存在。恢复判定只看 sessionId。
 */
export function isRestorableSessionDetail(
  detail: ConversationHistoryPage | null | undefined
): detail is ConversationHistoryPage {
  return Boolean(detail?.sessionId?.trim());
}

/**
 * 刷新恢复的是“用户上次正在看的会话”，不是“仍在运行的会话”。
 */
export function resolveInitialSessionId(params: {
  recentSessions: ConversationSessionItem[];
  storedSessionId?: string | null;
  restoreReason?: SessionRestoreReason;
}) {
  if (params.restoreReason === "cold_start") {
    return null;
  }
  const storedSessionId = params.storedSessionId?.trim();
  if (!storedSessionId) {
    return null;
  }
  const storedSession = params.recentSessions.find(
    (session) => session.sessionId === storedSessionId
  );
  return storedSession?.sessionId || null;
}

export async function resolveInitialSession(params: {
  recentSessions: ConversationSessionItem[];
  storedSessionId?: string | null;
  allowRemoteLookup?: boolean;
  restoreReason?: SessionRestoreReason;
  loadSessionDetail: (
    sessionId: string
  ) => Promise<ConversationHistoryPage | null>;
}): Promise<{
  sessionId: string | null;
  detail: ConversationHistoryPage | null;
}> {
  if (params.restoreReason === "cold_start") {
    return {
      sessionId: null,
      detail: null,
    };
  }
  const storedSessionId = params.storedSessionId?.trim();
  if (!storedSessionId) {
    return {
      sessionId: null,
      detail: null,
    };
  }

  const storedSession = params.recentSessions.find(
    (session) => session.sessionId === storedSessionId
  );
  if (storedSession) {
    return {
      sessionId: storedSession.sessionId,
      detail: null,
    };
  }

  if (!params.allowRemoteLookup) {
    return {
      sessionId: null,
      detail: null,
    };
  }

  const detail = await params.loadSessionDetail(storedSessionId);
  if (detail?.sessionId) {
    return {
      sessionId: storedSessionId,
      detail,
    };
  }
  return {
    sessionId: null,
    detail: null,
  };
}
