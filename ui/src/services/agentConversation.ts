import api from "./index";
import {
  AGENT_INGRESS_VERSION,
  AGENT_INGRESS_VERSION_HEADER,
  type AgentIngressMode,
  type AgentIngressResponseFields,
} from "@/services/agentIngressProtocol";
import { CONVERSATION_PROTOCOL_VERSION } from "@/conversation/protocol/rows";
import type {
  ConversationContextUsage,
  ConversationHistoryPage,
  ConversationSessionItem,
  ConversationSessionTaskSnapshot,
  SessionTitleSource,
} from "@/types/conversationSession";

// 共享会话类型已下沉到 @/types/conversationSession（批次4）；此处 re-export
// 兼容现有从 services 引类型的引用方，新代码请直接从 types 引用。
export type {
  ConversationContextUsage,
  ConversationContextUsageBreakdownItem,
  ConversationHistoryPage,
  ConversationRunSummary,
  ConversationSessionItem,
  ConversationSessionTaskSnapshot,
  SessionTitleSource,
} from "@/types/conversationSession";

const CONVERSATION_API_PREFIX = "/api/agent/conversation";
const SESSION_API_PREFIX = "/api/agent/session";

export interface ConversationSessionPage {
  sessions: ConversationSessionItem[];
  nextCursor?: string | null;
  hasMore: boolean;
}

/** 会话运行状态：Web 端轮询它来发现 QQ 侧新起的轮次。 */
/** 手动压缩上下文的结果；contextUsage 为压缩后的新占用（后端可不带）。 */
export interface ContextCompactResult {
  compacted: boolean;
  strategy?: string | null;
  beforeTokens?: number | null;
  afterTokens?: number | null;
  reason?: string | null;
  contextUsage?: ConversationContextUsage | null;
}

export interface ConversationSessionStatus {
  sessionId: string;
  status: string;
  latestRequestId?: string | null;
  bindingId?: number | null;
}

export interface SubagentDirectoryEntry {
  childSessionId?: string | null;
  childRequestId?: string | null;
  agentId?: string | null;
  toolCallId?: string | null;
  backgroundTaskId?: string | null;
  subagentType?: string | null;
  title?: string | null;
  summary?: string | null;
  status: string;
  startedAt?: string | null;
  endedAt?: string | null;
}

export interface SubagentDirectoryResponse {
  revision: number;
  childSessionIds: string[];
  running: SubagentDirectoryEntry[];
  ended: {
    total: number;
    items: SubagentDirectoryEntry[];
    nextCursor?: string | null;
    hasMore: boolean;
  };
  degraded?: boolean;
}

export type ConversationSessionFile = MESSAGE.ArtifactReference;

/** 会话切换 bootstrap：一次返回恢复会话所需的全部数据。 */
export interface ConversationSessionBootstrap {
  detail: ConversationHistoryPage;
  /** 服务端恢复投影水位（单一 SSE 坐标 lastEventSeq），重连声明下限。 */
  contextResume?: {
    currentContextSeq: number;
    activeCompactionId?: string | null;
    lastEventSeq: number;
  } | null;
  files: ConversationSessionFile[];
  askUser: Record<string, unknown>[];
  desktopControl: Record<string, unknown>[];
  planApproval: Record<string, unknown>[];
  sessionTasks?: ConversationSessionTaskSnapshot | null;
}

export interface ConversationHistoryQuery {
  limit?: number;
  after?: string | null;
  /** 会话切换首屏是否携带右侧工作区文件；false 时由文件接口独立加载。 */
  includeFiles?: boolean;
}

export type ConversationSessionQuery = ConversationHistoryQuery & {
  query?: string;
};

export type AgentSessionQueryResult = AgentIngressResponseFields & {
  accepted: boolean;
  sessionId: string;
  requestId: string;
};

export class AgentSessionQuerySubmitError extends Error {
  status: number;
  concurrent: boolean;
  activeRequestId: string | null;
  activeSessionId: string | null;
  mode: AgentIngressMode | null;
  retryable: boolean;

  constructor(
    message: string,
    status: number,
    details: {
      concurrent?: boolean;
      activeRequestId?: string | null;
      activeSessionId?: string | null;
      mode?: AgentIngressMode | null;
      retryable?: boolean;
    } = {}
  ) {
    super(message);
    this.name = "AgentSessionQuerySubmitError";
    this.status = status;
    this.concurrent = details.concurrent === true;
    this.activeRequestId = details.activeRequestId ?? null;
    this.activeSessionId = details.activeSessionId ?? null;
    this.mode = details.mode ?? null;
    this.retryable = details.retryable === true;
  }
}

function readSessionQuerySubmitError(error: unknown): AgentSessionQuerySubmitError | null {
  const response = (error as {
    response?: {
      status?: number;
      data?: {
        info?: string;
        msg?: string;
        data?: AgentSessionQueryResult & {
          activeSessionId?: string | null;
        };
      };
    };
  })?.response;
  const status = response?.status;
  if (!status) {
    return null;
  }
  const body = response?.data;
  const data = body?.data;
  return new AgentSessionQuerySubmitError(
    body?.info || body?.msg || `请求失败，状态码: ${status}`,
    status,
    {
      concurrent: status === 409,
      activeRequestId: data?.activeRequestId,
      activeSessionId: data?.activeSessionId,
      mode: data?.mode,
      retryable: data?.retryable,
    }
  );
}

export const conversationHistoryApi = {
  listSessions: (params: ConversationSessionQuery = {}) =>
    api.get<ConversationSessionPage>(`${CONVERSATION_API_PREFIX}/sessions`, {
      limit: params.limit ?? 10,
      ...(params.after ? { after: params.after } : {}),
      ...(params.query ? { query: params.query } : {}),
    }) as unknown as Promise<ConversationSessionPage>,
  getSessionDetail: (sessionId: string, params: ConversationHistoryQuery = {}) =>
    api.get<ConversationHistoryPage>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}`,
      params
    ) as unknown as Promise<ConversationHistoryPage>,
  getSessionFiles: (sessionId: string) =>
    api.get<ConversationSessionFile[]>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/files`,
      undefined,
      { silent: true }
    ) as unknown as Promise<ConversationSessionFile[]>,
  /**
   * 会话树：给树中任一节点，返回「根 + 全部后代」的扁平列表。
   * 层级由 parentSessionId 表达，由调用方组树。
   */
  getSessionTree: (sessionId: string, limit = 200) =>
    api.get<ConversationSessionItem[]>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/tree`,
      { limit }
    ) as unknown as Promise<ConversationSessionItem[]>,
  /**
   * 直接子 Agent 目录：运行中与已结束分开，已结束按 opaque cursor 分页；
   * 不再使用 /tree 的 100 节点上限作为名册来源。
   */
  getSessionSubagents: (
    sessionId: string,
    params: { endedCursor?: string; endedLimit?: number } = {}
  ) =>
    api.get<SubagentDirectoryResponse>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(
        sessionId
      )}/subagents`,
      {
        endedLimit: params.endedLimit ?? 20,
        ...(params.endedCursor ? { endedCursor: params.endedCursor } : {}),
        protocolVersion: CONVERSATION_PROTOCOL_VERSION,
      },
      { silent: true }
    ) as unknown as Promise<SubagentDirectoryResponse>,
  /** 手动重命名会话：写入 custom 来源，之后自动标题不再覆盖。 */
  renameSession: (sessionId: string, title: string) =>
    api.patch<{
      sessionId: string;
      title: string;
      titleSource: SessionTitleSource;
    }>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/title`,
      { title }
    ) as unknown as Promise<{
      sessionId: string;
      title: string;
      titleSource: SessionTitleSource;
    }>,
  /**
   * 在已有会话（含子会话）上发起新一轮 run。
   * 偏好四项不传即沿用会话已存值；传了就落库。
   */
  submitSessionQuery: async (
    sessionId: string,
    body: {
      query: string;
      requestId: string;
      model?: string;
      thinking?: boolean;
      thinkingEffort?: string;
      collaborationMode?: "normal" | "cluster";
      agentKey?: string | null;
    }
  ): Promise<AgentSessionQueryResult> => {
    try {
      return (await api.post<AgentSessionQueryResult>(
        `${SESSION_API_PREFIX}/${encodeURIComponent(sessionId)}/query`,
        body,
        {
          headers: {
            [AGENT_INGRESS_VERSION_HEADER]: AGENT_INGRESS_VERSION,
          },
        }
      )) as unknown as AgentSessionQueryResult;
    } catch (error) {
      throw readSessionQuerySubmitError(error) ?? error;
    }
  },
  /** 置顶/取消置顶会话，返回落库后的 pinnedAt（取消为 null）。 */
  pinSession: (sessionId: string, pinned: boolean) =>
    api.patch<{ sessionId: string; pinnedAt: string | null }>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/pin`,
      { pinned }
    ) as unknown as Promise<{ sessionId: string; pinnedAt: string | null }>,
  /** 删除会话（服务端软删）。撤销窗口在前端延迟提交，窗口内不发本请求。 */
  deleteSession: (sessionId: string) =>
    api.delete<boolean>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}`
    ) as unknown as Promise<boolean>,
  getSessionStatus: (sessionId: string) =>
    api.get<ConversationSessionStatus>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/status`
    ) as unknown as Promise<ConversationSessionStatus>,
  /**
   * 手动压缩会话上下文。摘要生成可能较慢，超时放宽到 120s；
   * silent 让调用方按 409/失败自行提示，避免全局拦截器重复 toast。
   * 任务进行中后端返回 409。
   */
  compactContext: (sessionId: string) =>
    api.post<ContextCompactResult>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/context/compact`,
      {},
      { timeout: 120_000, silent: true }
    ) as unknown as Promise<ContextCompactResult>,
  getSessionBootstrap: (sessionId: string, params: ConversationHistoryQuery = {}) =>
    api.get<ConversationSessionBootstrap>(
      `${CONVERSATION_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/bootstrap`,
      params
    ) as unknown as Promise<ConversationSessionBootstrap>,
};
