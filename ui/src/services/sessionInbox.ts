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

export type SessionRewindResult = {
  rewound?: boolean;
  sessionId?: string;
  turnId?: string;
  requestId?: string;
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

  /** 账本级撤销最后一轮；成功后调用方重新拉取投影快照。 */
  rewind: (sessionId: string, requestId: string) =>
    api.post<SessionRewindResult>(
      `${INBOX_API_PREFIX}/${encodeURIComponent(sessionId)}/rewind`,
      { requestId }
    ) as unknown as Promise<SessionRewindResult>,
};
