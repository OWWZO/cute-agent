import api from "./index";
import type { ConversationHistoryPage } from "./agentConversation";
import type { ConversationSnapshot } from "@/conversation/protocol/rows";
import { CONVERSATION_PROTOCOL_VERSION } from "@/conversation/protocol/rows";

export interface FeaturedConversationCard {
  featuredId: string;
  /** spec 034 第 6 批：feed_units.unit_id / unit_kind。 */
  unitId?: string;
  unitKind?: string;
  sessionId: string;
  title: string;
  summary: string;
  coverUrl?: string;
  tags: string[];
  publishedAt?: string;
  contentLastActiveAt?: string;
}

export interface FeaturedConversationDetail extends FeaturedConversationCard {
  status?: string;
  contentAvailable: boolean;
  contentUnavailableReason?: string;
  /** 会话轻量摘要；正文由 `getRows` 返回的 canonical 行快照提供。 */
  history: ConversationHistoryPage | null;
}

export interface FeaturedConversationPage {
  total: number;
  list: FeaturedConversationCard[];
}

const FEATURED_CONVERSATION_BASE = "/api/agent/featured-conversations";

export const featuredConversationApi = {
  listHome: (limit = 6) =>
    api.get<FeaturedConversationCard[]>(`${FEATURED_CONVERSATION_BASE}/home`, {limit,}) as unknown as Promise<FeaturedConversationCard[]>,
  list: (params: { pageNo: number; pageSize: number }) =>
    api.get<FeaturedConversationPage>(FEATURED_CONVERSATION_BASE, params) as unknown as Promise<FeaturedConversationPage>,
  detail: (featuredId: string) =>
    api.get<FeaturedConversationDetail>(`${FEATURED_CONVERSATION_BASE}/${featuredId}`) as unknown as Promise<FeaturedConversationDetail>,
  /**
   * 精品会话的 canonical 展示行。
   *
   * <p>只读快照，与真实会话共用同一套行协议；精品入口只有这一份展示事实。</p>
   */
  getRows: (featuredId: string, tailRuns = 100, detail?: "summary" | "full") =>
    api.get<ConversationSnapshot>(
      `${FEATURED_CONVERSATION_BASE}/${encodeURIComponent(featuredId)}/rows`,
      {
        tailRuns,
        ...(detail ? { detail } : {}),
        protocolVersion: CONVERSATION_PROTOCOL_VERSION,
      },
      { silent: true }
    ) as unknown as Promise<ConversationSnapshot>,
  /** 精品详情里子 Agent 面板的只读 canonical 行；按父级精选鉴权。 */
  getChildRows: (
    featuredId: string,
    childSessionId: string,
    tailRuns = 100,
    detail: "summary" | "full" = "full"
  ) =>
    api.get<ConversationSnapshot>(
      `${FEATURED_CONVERSATION_BASE}/${encodeURIComponent(featuredId)}/sub-sessions/${encodeURIComponent(childSessionId)}/rows`,
      {
        tailRuns,
        detail,
        protocolVersion: CONVERSATION_PROTOCOL_VERSION,
      },
      { silent: true }
    ) as unknown as Promise<ConversationSnapshot>,
};
