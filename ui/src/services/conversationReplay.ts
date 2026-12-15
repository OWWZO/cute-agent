import api from "./index";
import { CONVERSATION_PROTOCOL_VERSION } from "@/conversation/protocol/rows";

const REPLAY_API_PREFIX = "/api/agent/conversation";

/**
 * 单轮只读展示回放读取入口。
 *
 * <p>一次请求取回整轮及子 Agent 回放树；播放、暂停、重播都在前端本地完成，
 * 不会再次请求后端，也不会触发执行链。</p>
 */
export const conversationReplayApi = {
  getTurnReplay: (sessionId: string, turnId: string) =>
    api.get<unknown>(
      `${REPLAY_API_PREFIX}/sessions/${encodeURIComponent(
        sessionId
      )}/turns/${encodeURIComponent(turnId)}/replay`,
      { protocolVersion: CONVERSATION_PROTOCOL_VERSION },
      { silent: true }
    ) as unknown as Promise<unknown>,
};
