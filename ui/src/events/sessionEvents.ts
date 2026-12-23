export const SESSION_RUN_SUBMITTED_EVENT = "session-run-submitted";

export type SessionRunSubmittedDetail = {
  sessionId: string;
  requestId: string;
  source: "session-preview" | "agent-preview";
};

export function dispatchSessionRunSubmitted(detail: SessionRunSubmittedDetail): void {
  window.dispatchEvent(new CustomEvent<SessionRunSubmittedDetail>(
    SESSION_RUN_SUBMITTED_EVENT,
    { detail }
  ));
}

export function subscribeSessionRunSubmitted(
  listener: (detail: SessionRunSubmittedDetail) => void
): () => void {
  const handler = (event: Event) => {
    listener((event as CustomEvent<SessionRunSubmittedDetail>).detail);
  };
  window.addEventListener(SESSION_RUN_SUBMITTED_EVENT, handler);
  return () => window.removeEventListener(SESSION_RUN_SUBMITTED_EVENT, handler);
}

export const SESSION_RUN_WAKE_EVENT = "session-run-wake";

export type SessionRunWakeDetail = {
  sessionId: string;
  requestId: string;
  sourceRunId?: string;
  triggerSource?: string;
  query?: string;
};

export function dispatchSessionRunWake(detail: SessionRunWakeDetail): void {
  window.dispatchEvent(new CustomEvent<SessionRunWakeDetail>(
    SESSION_RUN_WAKE_EVENT,
    { detail }
  ));
}

export function subscribeSessionRunWake(
  listener: (detail: SessionRunWakeDetail) => void
): () => void {
  const handler = (event: Event) => {
    listener((event as CustomEvent<SessionRunWakeDetail>).detail);
  };
  window.addEventListener(SESSION_RUN_WAKE_EVENT, handler);
  return () => window.removeEventListener(SESSION_RUN_WAKE_EVENT, handler);
}

export const AGENT_MESSAGE_SENT_EVENT = "agent-message-sent";

/**
 * send_message 真实发送事件：工具行在流式输出中首次出现（非失败）时广播。
 * 只确认「已发送」这一事实——不代表目标已读、已处理或已回复，
 * 集群树光点也只表现发送方向。历史回放不广播。
 */
export type AgentMessageSentDetail = {
  /** 发送方会话 ID（工具行所属会话）。 */
  fromSessionId: string;
  /** 目标子 Agent 的 agentId（send_message 的 to）；子会话 ID 为 sub_{to}。 */
  toAgentId: string;
  /** 工具行稳定身份，订阅方据此去重。 */
  rowId: string;
};

export function dispatchAgentMessageSent(detail: AgentMessageSentDetail): void {
  window.dispatchEvent(new CustomEvent<AgentMessageSentDetail>(
    AGENT_MESSAGE_SENT_EVENT,
    { detail }
  ));
}

export function subscribeAgentMessageSent(
  listener: (detail: AgentMessageSentDetail) => void
): () => void {
  const handler = (event: Event) => {
    listener((event as CustomEvent<AgentMessageSentDetail>).detail);
  };
  window.addEventListener(AGENT_MESSAGE_SENT_EVENT, handler);
  return () => window.removeEventListener(AGENT_MESSAGE_SENT_EVENT, handler);
}
