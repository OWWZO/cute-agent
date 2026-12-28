import api from "./index";
import { refreshAccessToken } from "./authTransport";
import { resolveServiceBaseUrl } from "@/utils/origin";
import { DEVICE_ID } from "@/lib/deviceId";
import { clearAuthSession, getAccessToken } from "@/stores/auth";
import { emitAuthSessionExpired } from "@/services/authSessionExpired";
import {
  AGENT_INGRESS_VERSION,
  AGENT_INGRESS_VERSION_HEADER,
  ackStatusOf,
  type AgentCommandAckStatus,
  type AgentIngressMode,
  type AgentIngressResponseFields,
} from "@/services/agentIngressProtocol";

export { AGENT_INGRESS_VERSION, AGENT_INGRESS_VERSION_HEADER } from "@/services/agentIngressProtocol";

const customHost = resolveServiceBaseUrl(SERVICE_BASE_URL);
const AGENT_RUN_API_PREFIX = "/api/agent/run";

function resolveTrustedOrigin(): string {
  const currentOrigin =
    typeof window === "undefined" ? "http://localhost" : window.location.origin;
  return new URL(customHost, currentOrigin).origin;
}

export function isTrustedAgentRunUrl(url: string): boolean {
  try {
    const trustedOrigin = resolveTrustedOrigin();
    return new URL(url, trustedOrigin).origin === trustedOrigin;
  } catch {
    return false;
  }
}

export const AGENT_QUERY_SUBMIT_URL = `${customHost}/web/api/v1/gpt/queryAgentStreamIncr`;

export function buildAgentSessionStreamUrl(params: {
  sessionId: string;
  lastEventSeq?: number;
  keepAlive?: boolean;
}): string {
  const search = new URLSearchParams();
  search.set("lastEventSeq", String(params.lastEventSeq || 0));
  if (params.keepAlive) {
    search.set("keepAlive", "true");
  }
  return `${customHost}/api/agent/session/${encodeURIComponent(params.sessionId)}/stream?${search.toString()}`;
}

export type AgentQuerySubmitResult = AgentIngressResponseFields & {
  accepted: boolean;
  sessionId: string;
  requestId: string;
};

export class AgentQuerySubmitError extends Error {
  status: number;
  concurrent: boolean;
  /** 409 时服务端正在执行的 run；用于把 Web 消息改投成指导。 */
  activeRequestId: string | null;
  activeSessionId: string | null;
  mode: AgentIngressMode | null;
  retryable: boolean;
  /** 统一 ACK 状态：409 为 rejected、503 inject 失败为 failed。 */
  ackStatus: AgentCommandAckStatus | null;
  reasonCode: string | null;

  constructor(
    message: string,
    status: number,
    concurrent = false,
    details: {
      activeRequestId?: string | null;
      activeSessionId?: string | null;
      mode?: AgentIngressMode | null;
      retryable?: boolean;
      ackStatus?: AgentCommandAckStatus | null;
      reasonCode?: string | null;
    } = {}
  ) {
    super(message);
    this.name = "AgentQuerySubmitError";
    this.status = status;
    this.concurrent = concurrent;
    this.activeRequestId = details.activeRequestId ?? null;
    this.activeSessionId = details.activeSessionId ?? null;
    this.mode = details.mode ?? null;
    this.retryable = details.retryable === true;
    this.ackStatus = details.ackStatus ?? null;
    this.reasonCode = details.reasonCode ?? null;
  }
}

export async function submitAcceptedCommand(
  url: string,
  body: unknown
): Promise<AgentQuerySubmitResult> {
  if (!isTrustedAgentRunUrl(url)) {
    throw new Error("拒绝向非受信地址提交 Agent 请求");
  }

  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    Accept: "application/json",
    "X-Device-Id": DEVICE_ID,
    [AGENT_INGRESS_VERSION_HEADER]: AGENT_INGRESS_VERSION,
  };
  const accessToken = getAccessToken();
  if (accessToken) {
    headers.Authorization = `Bearer ${accessToken}`;
  }

  let response = await fetch(url, {
    method: "POST",
    credentials: "include",
    headers,
    body: JSON.stringify(body),
  });

  if (response.status === 401) {
    try {
      const refreshedAccessToken = await refreshAccessToken();
      response = await fetch(url, {
        method: "POST",
        credentials: "include",
        headers: {
          ...headers,
          Authorization: `Bearer ${refreshedAccessToken}`,
        },
        body: JSON.stringify(body),
      });
    } catch {
      clearAuthSession();
      emitAuthSessionExpired();
    }
  }

  const payload = (await response.json().catch(() => null)) as {
    code?: string;
    info?: string;
    data?: AgentQuerySubmitResult & {
      activeRequestId?: string | null;
      activeSessionId?: string | null;
    };
  } | null;
  if (response.status === 409) {
    throw new AgentQuerySubmitError(
      payload?.info || "已有任务在进行中，请等待完成或先停止后再试",
      409,
      true,
      {
        activeRequestId: payload?.data?.activeRequestId,
        activeSessionId: payload?.data?.activeSessionId,
        ackStatus: ackStatusOf(payload?.data) ?? "rejected",
        reasonCode: payload?.data?.reasonCode ?? "concurrent_run",
      }
    );
  }
  if (response.status === 503) {
    throw new AgentQuerySubmitError(
      payload?.info || "指导消息投递失败，请稍后重试",
      503,
      false,
      {
        activeRequestId: payload?.data?.activeRequestId,
        mode: payload?.data?.mode,
        retryable: payload?.data?.retryable,
        ackStatus: ackStatusOf(payload?.data) ?? "failed",
        reasonCode: payload?.data?.reasonCode ?? "inject_failed",
      }
    );
  }
  if (!response.ok) {
    throw new AgentQuerySubmitError(payload?.info || `请求失败，状态码: ${response.status}`, response.status);
  }
  if (!payload?.data?.accepted) {
    // duplicate/noop/stale 是已终局语义而非失败：原样返回让调用方回收，
    // 不抛错触发重试（重复提交或目标已换轮/已决议）。
    const ackStatus = ackStatusOf(payload?.data);
    if (
      payload?.data &&
      (ackStatus === "duplicate" || ackStatus === "noop" || ackStatus === "stale")
    ) {
      return payload.data;
    }
    throw new AgentQuerySubmitError(payload?.info || "请求未被接受", response.status, false, {
      ackStatus,
      reasonCode: payload?.data?.reasonCode ?? null,
    });
  }
  return payload.data;
}

export async function submitAgentQuery(body: unknown): Promise<AgentQuerySubmitResult> {
  return submitAcceptedCommand(AGENT_QUERY_SUBMIT_URL, body);
}

export type AgentCommandReconcileItem = {
  commandId: string;
  accepted: boolean;
  requestId?: string;
  status?: number;
};

export async function reconcileAgentCommands(
  sessionId: string,
  commandIds: string[]
): Promise<AgentCommandReconcileItem[]> {
  if (!sessionId || !commandIds.length) {
    return [];
  }
  const search = new URLSearchParams();
  search.set("sessionId", sessionId);
  search.set("commandIds", commandIds.join(","));
  const data = (await api.get<AgentCommandReconcileItem[]>(
    `/api/agent/commands?${search.toString()}`,
    undefined,
    { silent: true }
  )) as unknown as AgentCommandReconcileItem[];
  return Array.isArray(data) ? data : [];
}

export type AgentRunStopResult = {
  stopped?: boolean;
  status?: AgentCommandAckStatus;
  reasonCode?: string | null;
  activeRequestId?: string | null;
  message?: string;
  [key: string]: unknown;
};

export const agentRunApi = {
  /** 单独停止一个子 Agent（后端按树根校验归属，不连带父 run）。 */
  stopChild: (payload: {
    sessionId: string;
    childSessionId?: string;
    childRequestId?: string;
    agentId?: string;
    /** 点击停止时看到的子 run 编号，解析结果不符服务端回 stale 不误杀。 */
    expectedChildRequestId?: string;
  }) =>
    api.post<AgentRunStopResult>(
      `${AGENT_RUN_API_PREFIX}/stop-child`,
      payload
    ) as unknown as Promise<AgentRunStopResult>,
  stop: (payload: {
    sessionId?: string;
    requestId: string;
    /** 点击停止时看到的前台执行编号，服务端核对防迟到误杀新一轮。 */
    expectedForegroundRequestId?: string;
  }) =>
    api.post<AgentRunStopResult>(`${AGENT_RUN_API_PREFIX}/stop`, payload) as unknown as Promise<
      AgentRunStopResult
    >,
  inject: (payload: {
    sessionId?: string;
    requestId: string;
    text: string;
    clientMessageId?: string;
  }) =>
    api.post<Record<string, unknown>>(
      `${AGENT_RUN_API_PREFIX}/inject`,
      payload,
      {
        headers: {
          [AGENT_INGRESS_VERSION_HEADER]: AGENT_INGRESS_VERSION,
        },
      }
    ) as unknown as Promise<Record<string, unknown>>,
};
