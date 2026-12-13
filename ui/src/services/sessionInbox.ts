import api from "./index";

export type SessionInboxCancelResult = {
  accepted?: boolean;
  state?: string;
  message?: string;
};

export type SessionInboxResumeResult = {
  accepted?: boolean;
  released?: number;
  wakeScheduled?: boolean;
  message?: string;
};

export type SessionInboxEditResult = {
  accepted?: boolean;
  text?: string;
  state?: string;
  message?: string;
};

export type SessionInboxRetryResult = {
  accepted?: boolean;
  state?: string;
  wakeScheduled?: boolean;
  message?: string;
};

const INBOX_API_PREFIX = "/api/agent/sessions";

export const sessionInboxApi = {
  cancel: (sessionId: string, itemId: string) =>
    api.post<SessionInboxCancelResult>(
      `${INBOX_API_PREFIX}/${encodeURIComponent(sessionId)}/inbox/${encodeURIComponent(itemId)}/cancel`
    ) as unknown as Promise<SessionInboxCancelResult>,

  resume: (sessionId: string) =>
    api.post<SessionInboxResumeResult>(
      `${INBOX_API_PREFIX}/${encodeURIComponent(sessionId)}/inbox/resume`
    ) as unknown as Promise<SessionInboxResumeResult>,

  edit: (sessionId: string, itemId: string) =>
    api.post<SessionInboxEditResult>(
      `${INBOX_API_PREFIX}/${encodeURIComponent(sessionId)}/inbox/${encodeURIComponent(itemId)}/edit`
    ) as unknown as Promise<SessionInboxEditResult>,

  retry: (sessionId: string, itemId: string) =>
    api.post<SessionInboxRetryResult>(
      `${INBOX_API_PREFIX}/${encodeURIComponent(sessionId)}/inbox/${encodeURIComponent(itemId)}/retry`
    ) as unknown as Promise<SessionInboxRetryResult>,
};
