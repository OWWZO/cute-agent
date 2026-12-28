import api from "./index";
import { resolveServiceBaseUrl } from "@/utils/origin";
import { submitAcceptedCommand } from "./agentRun";

const customHost = resolveServiceBaseUrl(SERVICE_BASE_URL);
const DESKTOP_CONTROL_BASE = "/api/agent/desktop-control";

export const DESKTOP_CONTROL_RESUME_URL = `${customHost}${DESKTOP_CONTROL_BASE}/resume`;

export type DesktopControlCompletePayload = {
  controlId: string;
};

export type DesktopControlCompleteResult = {
  controlId?: string;
  accepted?: boolean;
  idempotent?: boolean;
  resumeRequestId?: string;
  /** 统一 ACK 状态；noop 表示已被先到者决议，不派发 resume。 */
  ackStatus?: string;
  reasonCode?: string;
  sessionId?: string;
  status?: string;
  message?: string;
};

export const DESKTOP_CONTROL_RESUME_EVENT = "cute-desktop-control-resume";
export const DESKTOP_CONTROL_PREVIEW_EVENT = "cute-desktop-control-preview";
export const DESKTOP_CONTROL_CLOSE_EVENT = "cute-desktop-control-close";

export type DesktopControlResumeEventDetail = {
  resumeRequestId: string;
  sessionId?: string;
  controlId?: string;
};

export type DesktopControlCloseEventDetail = {
  taskKey?: string;
  controlId?: string;
};

export const desktopControlApi = {
  complete: (payload: DesktopControlCompletePayload) =>
    api.post<DesktopControlCompleteResult>(
      `${DESKTOP_CONTROL_BASE}/complete`,
      payload
    ) as unknown as Promise<DesktopControlCompleteResult>,

  pending: (sessionId: string) =>
    api.get<Record<string, unknown>[]>(
      `${DESKTOP_CONTROL_BASE}/pending`,
      { sessionId }
    ) as unknown as Promise<Record<string, unknown>[]>,
};

export function submitDesktopControlResume(resumeRequestId: string) {
  return submitAcceptedCommand(DESKTOP_CONTROL_RESUME_URL, { resumeRequestId });
}

export function dispatchDesktopControlResume(detail: DesktopControlResumeEventDetail) {
  if (typeof window === "undefined" || !detail?.resumeRequestId) {
    return;
  }
  window.dispatchEvent(new CustomEvent(DESKTOP_CONTROL_RESUME_EVENT, { detail }));
}

export function dispatchDesktopControlPreview() {
  if (typeof window === "undefined") {
    return;
  }
  window.dispatchEvent(new Event(DESKTOP_CONTROL_PREVIEW_EVENT));
}

export function dispatchDesktopControlClose(
  detail: DesktopControlCloseEventDetail = {}
) {
  if (typeof window === "undefined") {
    return;
  }
  window.dispatchEvent(
    new CustomEvent(DESKTOP_CONTROL_CLOSE_EVENT, { detail })
  );
}
