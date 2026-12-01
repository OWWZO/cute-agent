import { isRejectedDispatch } from "./subagent";

/**
 * 子 Agent 预览的五态。
 *
 * 把「没有身份」和「没有子会话」「没有轨迹」拆开，UI 才能给出可解释的文案，
 * 而不是把所有缺失都叫「历史身份缺失」。
 */
export type AgentPreviewState =
  | "READY"
  | "IDENTITY_PENDING"
  | "NO_CHILD_SESSION"
  | "IDENTITY_MISSING"
  | "NO_TRACE";

export function resolveAgentPreviewState(input: {
  enabled: boolean;
  childSessionId?: string;
  status: string;
  hasTrace: boolean;
  traceLoading: boolean;
  rejectedDispatch: boolean;
}): AgentPreviewState {
  if (!input.enabled) {
    return "NO_TRACE";
  }
  if (input.childSessionId) {
    if (input.hasTrace || input.traceLoading) {
      return "READY";
    }
    return "NO_TRACE";
  }
  if (input.status === "running" || input.traceLoading) {
    return "IDENTITY_PENDING";
  }
  if (input.rejectedDispatch) {
    return "NO_CHILD_SESSION";
  }
  return "IDENTITY_MISSING";
}

export { isRejectedDispatch };
