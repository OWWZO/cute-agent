import type { AgentIngressMode } from "@/services/agentIngressProtocol";

export function isAgentGuidanceMode(
  mode?: AgentIngressMode | null
): mode is "injected" | "queued" {
  return mode === "injected" || mode === "queued";
}

export function shouldRetryInjectFailed(input: {
  status?: number | null;
  mode?: AgentIngressMode | null;
  retryable?: boolean;
  retryCount: number;
}): boolean {
  return (
    input.status === 503 &&
    input.mode === "inject_failed" &&
    input.retryable === true &&
    input.retryCount < 1
  );
}

/**
 * ACK 丢失后的有界重发：网络错误（无 status）或 5xx 只说明「结果未知」。
 * 复用同一个 requestId 重发是安全的 —— 服务端按账本幂等，已接受的直接返回
 * accepted，不会开第二轮 run；真的没接受才会创建。
 */
export function isAmbiguousSubmitStatus(status?: number | null): boolean {
  return status == null || status >= 500;
}

export function shouldRetryUnconfirmedSubmit(input: {
  status?: number | null;
  mode?: AgentIngressMode | null;
  retryCount: number;
}): boolean {
  if (input.mode === "inject_failed" || input.retryCount >= 2) {
    return false;
  }
  return isAmbiguousSubmitStatus(input.status);
}

export function isAgentHeldMode(mode?: AgentIngressMode | null): boolean {
  return mode === "held";
}
