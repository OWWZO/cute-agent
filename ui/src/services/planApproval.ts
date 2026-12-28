import api from "./index";
import { resolveServiceBaseUrl } from "@/utils/origin";
import { submitAcceptedCommand } from "./agentRun";

const customHost = resolveServiceBaseUrl(SERVICE_BASE_URL);
const PLAN_APPROVAL_BASE_PATH = "/api/agent/plan-approval";

export const PLAN_APPROVAL_RESUME_URL = `${customHost}${PLAN_APPROVAL_BASE_PATH}/resume`;

export const PLAN_APPROVAL_RESUME_EVENT = "cute-plan-approval-resume";

export type PlanApprovePayload = {
  approvalId: string;
  editedPlanContent?: string;
  feedback?: string;
};

export type PlanRejectPayload = {
  approvalId: string;
  feedback?: string;
};

export type PlanApprovalDecideResult = {
  approvalId?: string;
  accepted?: boolean;
  idempotent?: boolean;
  resumeRequestId?: string;
  sessionId?: string;
  status?: string;
  /** 统一 ACK 状态；noop 表示已被先到者决议，不派发 resume。 */
  ackStatus?: string;
  reasonCode?: string;
  decision?: string;
  message?: string;
};

export type PlanApprovalResumeEventDetail = {
  resumeRequestId: string;
  sessionId?: string;
  approvalId?: string;
  approved?: boolean;
};

export const planApprovalApi = {
  approve: (payload: PlanApprovePayload) =>
    api.post<PlanApprovalDecideResult>(`${PLAN_APPROVAL_BASE_PATH}/approve`, payload) as unknown as Promise<PlanApprovalDecideResult>,

  reject: (payload: PlanRejectPayload) =>
    api.post<PlanApprovalDecideResult>(`${PLAN_APPROVAL_BASE_PATH}/reject`, payload) as unknown as Promise<PlanApprovalDecideResult>,

  pending: (sessionId: string) =>
    api.get<Record<string, unknown>[]>(`${PLAN_APPROVAL_BASE_PATH}/pending`, {
      sessionId,
    }) as unknown as Promise<Record<string, unknown>[]>,

  cancel: (approvalId: string) =>
    api.post<Record<string, unknown>>(`${PLAN_APPROVAL_BASE_PATH}/cancel`, {
      approvalId,
    }) as unknown as Promise<Record<string, unknown>>,
};

export function submitPlanApprovalResume(resumeRequestId: string) {
  return submitAcceptedCommand(PLAN_APPROVAL_RESUME_URL, { resumeRequestId });
}

export function dispatchPlanApprovalResume(detail: PlanApprovalResumeEventDetail) {
  if (typeof window === "undefined" || !detail?.resumeRequestId) {
    return;
  }
  window.dispatchEvent(new CustomEvent(PLAN_APPROVAL_RESUME_EVENT, { detail }));
}
