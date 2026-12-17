import type { PlanApprovalResumeEventDetail } from "@/services/planApproval";
import { resolveHitlResumeIntent } from "@/utils/hitlResumeIntent";

/**
 * 刷新后只收集「已决策但续跑未发出」的 PlanApproval。
 * 待审批卡片由 canonical hitl 行渲染，不再修改会话壳。
 */
export function collectPendingPlanApprovalResumes(
  sessionId: string,
  pending: Record<string, unknown>[]
): PlanApprovalResumeEventDetail[] {
  const autoResumes: PlanApprovalResumeEventDetail[] = [];
  for (const payload of pending) {
    const clientStatus = String(payload.status || "pending").toLowerCase();
    if (clientStatus !== "decided") {
      continue;
    }
    const resumeRequestId = String(payload.resumeRequestId || "").trim();
    if (
      !resumeRequestId ||
      resolveHitlResumeIntent(String(payload.persistenceStatus || "")) !==
        "submit"
    ) {
      continue;
    }
    autoResumes.push({
      resumeRequestId,
      sessionId: String(payload.sessionId || sessionId || ""),
      approvalId: String(payload.approvalId || ""),
      ...(typeof payload.approved === "boolean"
        ? { approved: payload.approved }
        : {}),
    });
  }
  return autoResumes;
}
