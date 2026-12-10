import api from "./index";
import { resolveServiceBaseUrl } from "@/utils/origin";
import type { ConversationSnapshot } from "@/conversation/protocol/rows";
import { CONVERSATION_PROTOCOL_VERSION } from "@/conversation/protocol/rows";

const customHost = resolveServiceBaseUrl(SERVICE_BASE_URL);
const PROJECTION_API_PREFIX = "/api/agent/conversation";

/**
 * 会话展示行读取入口。
 *
 * <p>REST 只作为首屏兜底：SSE 建连后会立即再发一份同源快照，两者
 * 通过 `logEpoch + seq` 去重，不会把已经收到的正文截短。</p>
 */
export const conversationProjectionApi = {
  /**
   * 首屏兜底：新会话在首条消息被 POST 接受前，服务端还没有 session 行。
   * 这里失败不能弹全局 toast——SSE 建连后有自己的连接状态与错误呈现，
   * 兜底请求只负责“能拿到就先用”。
   */
  getSnapshot: (sessionId: string, tailRuns = 8) =>
    api.get<ConversationSnapshot>(
      `${PROJECTION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/rows`,
      { tailRuns },
      { silent: true }
    ) as unknown as Promise<ConversationSnapshot>,

  /**
   * 读取更早一页展示行。
   *
   * <p>返回结果只能按 rowId 合并，不能替换本地快照；`seq/logEpoch` 仍以
   * 实时流为准。</p>
   */
  getOlderSnapshot: (
    sessionId: string,
    beforeCursor: string,
    tailRuns = 8
  ) =>
    api.get<ConversationSnapshot>(
      `${PROJECTION_API_PREFIX}/sessions/${encodeURIComponent(
        sessionId
      )}/rows/older`,
      { beforeCursor, tailRuns }
    ) as unknown as Promise<ConversationSnapshot>,
};

export function buildConversationRowsStreamUrl(
  sessionId: string,
  tailRuns = 8
): string {
  const search = new URLSearchParams();
  search.set("tailRuns", String(tailRuns));
  search.set("protocolVersion", CONVERSATION_PROTOCOL_VERSION);
  return `${customHost}${PROJECTION_API_PREFIX}/sessions/${encodeURIComponent(
    sessionId
  )}/rows/stream?${search.toString()}`;
}
