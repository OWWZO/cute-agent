export const AGENT_INGRESS_VERSION_HEADER = "X-Agent-Ingress-Version";
export const AGENT_INGRESS_VERSION = "1";

export type AgentIngressMode =
  | "new_run"
  | "injected"
  | "queued"
  | "held"
  | "inject_failed";

/**
 * 命令 ACK 统一状态（与后端 CommandAckStatus 同词表）：
 * accepted 已接受；duplicate 重复提交未重复执行；stale 目标已不是
 * 当前前台执行、迟到命令未误伤新一轮；noop 目标已决议、无新效果；
 * rejected 明确拒绝；failed 服务端执行失败（看 retryable）。
 */
export type AgentCommandAckStatus =
  | "accepted"
  | "duplicate"
  | "stale"
  | "noop"
  | "rejected"
  | "failed";

export type AgentIngressResponseFields = {
  mode?: AgentIngressMode;
  status?: AgentCommandAckStatus;
  reasonCode?: string | null;
  activeRequestId?: string | null;
  commandId?: string | null;
  retryable?: boolean;
  duplicate?: boolean;
};

const ACK_STATUSES: ReadonlySet<string> = new Set([
  "accepted",
  "duplicate",
  "stale",
  "noop",
  "rejected",
  "failed",
]);

/**
 * 从 ACK 响应取统一状态；旧服务端不下发 status 时按
 * duplicate / mode / accepted 兜底推导，保证回收逻辑只有一条路径。
 */
export function ackStatusOf(
  data?: {
    status?: string | null;
    duplicate?: boolean | null;
    mode?: string | null;
    accepted?: boolean | null;
  } | null
): AgentCommandAckStatus | null {
  if (!data) {
    return null;
  }
  if (data.status && ACK_STATUSES.has(data.status)) {
    return data.status as AgentCommandAckStatus;
  }
  if (data.duplicate === true) {
    return "duplicate";
  }
  if (data.mode === "inject_failed") {
    return "failed";
  }
  if (data.accepted === true) {
    return "accepted";
  }
  if (data.accepted === false) {
    return "rejected";
  }
  return null;
}

/**
 * 已终局的 ACK 状态：乐观命令直接回收、不当失败重试。
 * duplicate 说明原命令已被接受；stale/noop 说明目标已换轮或已决议，
 * 重发同一命令也不会产生新效果。
 */
export function isSettledAckStatus(
  status?: AgentCommandAckStatus | null
): boolean {
  return (
    status === "accepted" ||
    status === "duplicate" ||
    status === "stale" ||
    status === "noop"
  );
}

/** HITL 答复/审批晚到：先到先得已决议，前端收起 dock、不派发 resume。 */
export function isHitlNoopAck(
  res?: { ackStatus?: string | null } | null
): boolean {
  return res?.ackStatus === "noop";
}
