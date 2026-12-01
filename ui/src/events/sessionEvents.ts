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
