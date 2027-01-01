import api from "./index";
import { resolveServiceBaseUrl } from "@/utils/origin";
import type { ConversationSnapshot } from "@/conversation/protocol/rows";
import { CONVERSATION_PROTOCOL_VERSION } from "@/conversation/protocol/rows";

const customHost = resolveServiceBaseUrl(SERVICE_BASE_URL);
const PROJECTION_API_PREFIX = "/api/agent/conversation";

/**
 * 会话展示行读取入口。
 *
 * <p>REST 只作为首屏兜底：SSE 建连后发同源快照，断线重连携
 * `baseLogEpoch + baseSeq` 水位时服务端只补缺失增量；两者都不会
 * 把已经收到的正文截短。</p>
 */
export const conversationProjectionApi = {
  /**
   * 首屏兜底：新会话在首条消息被 POST 接受前，服务端还没有 session 行。
   * 这里失败不能弹全局 toast——SSE 建连后有自己的连接状态与错误呈现，
   * 兜底请求只负责“能拿到就先用”。
   */
  getSnapshot: (
    sessionId: string,
    tailRuns = 8,
    detail?: "summary" | "full"
  ) =>
    api.get<ConversationSnapshot>(
      `${PROJECTION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/rows`,
      detail ? { tailRuns, detail } : { tailRuns },
      { silent: true }
    ) as unknown as Promise<ConversationSnapshot>,

  /** 按轮补齐完整执行轨迹；结果按 rowId 合并，不能当整会话快照应用。 */
  getTurnRows: (sessionId: string, turnId: string) =>
    api.get<ConversationSnapshot>(
      `${PROJECTION_API_PREFIX}/sessions/${encodeURIComponent(
        sessionId
      )}/turns/${encodeURIComponent(turnId)}/rows`,
      undefined,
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
    tailRuns = 8,
    detail?: "summary" | "full"
  ) =>
    api.get<ConversationSnapshot>(
      `${PROJECTION_API_PREFIX}/sessions/${encodeURIComponent(
        sessionId
      )}/rows/older`,
      detail ? { beforeCursor, tailRuns, detail } : { beforeCursor, tailRuns },
      { silent: true }
    ) as unknown as Promise<ConversationSnapshot>,
};

/** 断线重连时声明的已应用水位；服务端据此补增量或回落快照。 */
export type ConversationResumeBase = {
  logEpoch: string;
  seq: number;
  /** 单一 SSE 坐标水位，与 seq 同值；声明时 last_event_seq 直接发 seq。 */
  eventSeq?: number;
};

/** 投递档位：continuous 全流；replayable 弱网档只流正文与状态级更新。 */
export type ConversationDelivery = "continuous" | "replayable";

const DELIVERY_STORAGE_KEY = "cute.conversation.delivery";

/**
 * 按网络选投递档位：手动开关（localStorage）优先，其次
 * navigator.connection 的 saveData / effectiveType 弱网判定，
 * 其余 continuous。每次建连重新判定，重连时自动适应网络变化。
 */
export function chooseConversationDelivery(): ConversationDelivery {
  try {
    const manual = globalThis.localStorage?.getItem(DELIVERY_STORAGE_KEY);
    if (manual === "replayable" || manual === "continuous") {
      return manual;
    }
  } catch {
    // localStorage 不可用时走网络判定。
  }
  const connection = (
    globalThis.navigator as Navigator & {
      connection?: { saveData?: boolean; effectiveType?: string };
    }
  ).connection;
  if (
    connection?.saveData ||
    connection?.effectiveType === "slow-2g" ||
    connection?.effectiveType === "2g" ||
    connection?.effectiveType === "3g"
  ) {
    return "replayable";
  }
  return "continuous";
}

export function buildConversationRowsStreamUrl(
  sessionId: string,
  tailRuns = 8,
  detail?: "summary" | "full",
  base?: ConversationResumeBase | null,
  delivery?: ConversationDelivery
): string {
  const search = new URLSearchParams();
  search.set("tailRuns", String(tailRuns));
  if (detail) {
    search.set("detail", detail);
  }
  if (base?.logEpoch) {
    search.set("baseLogEpoch", base.logEpoch);
    search.set("baseSeq", String(base.seq));
    // 单一坐标：last_event_seq 与 baseSeq 同一水位，服务端按此补发/重置。
    if (base.seq > 0) {
      search.set("last_event_seq", String(base.seq));
    }
  }
  if (delivery === "replayable") {
    search.set("delivery", delivery);
  }
  search.set("protocolVersion", CONVERSATION_PROTOCOL_VERSION);
  return `${customHost}${PROJECTION_API_PREFIX}/sessions/${encodeURIComponent(
    sessionId
  )}/rows/stream?${search.toString()}`;
}
