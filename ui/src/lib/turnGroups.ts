/**
 * 轮次级协议工具。
 *
 * 视觉轮次已经由 canonical 行（`useConversationProjection`）给出，这里只保留
 * 两个跨入口共用的纯函数：续跑身份判断与待补回放 run 收集。
 */

/** 后端 continuation run 的 requestId 前缀。 */
const RESUME_REQUEST_ID_PREFIX = "resume_";

/** 只按协议事实判断 requestId 是否属于续跑 run（不涉及 chat 其他字段）。 */
export function isContinuationRequestId(requestId?: string): boolean {
  return String(requestId || "").startsWith(RESUME_REQUEST_ID_PREFIX);
}

/**
 * run 内**仍需补历史回放**的 requestId。
 *
 * 历史接口只给轻量摘要壳，真正的过程数据要按 run 单独拉回放；已加载或明确
 * 没有回放的 run 不再重复请求。
 */
export function collectPendingReplayIds(
  chats: readonly CHAT.ChatItem[]
): string[] {
  return chats
    .filter(
      (chat) =>
        chat.requestId &&
        chat.replayLoaded !== true &&
        chat.replayAvailable !== false
    )
    .map((chat) => String(chat.requestId));
}
