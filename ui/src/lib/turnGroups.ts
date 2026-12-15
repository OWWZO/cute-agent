/**
 * 轮次级协议工具。
 *
 * 视觉轮次已经由 canonical 行（`useConversationProjection`）给出，这里只保留
 * 两个跨入口共用的纯函数：续跑身份判断与待补回放 run 收集。
 */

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
