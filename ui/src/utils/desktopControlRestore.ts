import type { DesktopControlResumeEventDetail } from "@/services/desktopControl";
import { resolveHitlResumeIntent } from "@/utils/hitlResumeIntent";

/**
 * 刷新后只收集桌面控制已决策、但续跑尚未发出的项。
 * 待决卡片由 canonical hitl 行渲染，不再修改会话壳。
 */
export function collectPendingDesktopControlResumes(
  sessionId: string,
  pending: Record<string, unknown>[]
): DesktopControlResumeEventDetail[] {
  const autoResumes: DesktopControlResumeEventDetail[] = [];
  for (const payload of pending) {
    const status = String(payload.status || "pending").toLowerCase();
    const resumeRequestId = String(payload.resumeRequestId || "").trim();
    // 与 AskUser/PlanApproval 同一套三态判断：只有「已决策但续跑未发出」
    // （persistenceStatus=RESUME_PENDING 或老数据为空）才补发；RESUMING 只挂观察、
    // COMPLETED/CANCELLED/FAILED 终态不重发，避免刷新撞后端 409。
    if (
      status !== "completed" ||
      !resumeRequestId ||
      resolveHitlResumeIntent(String(payload.persistenceStatus || "")) !==
        "submit"
    ) {
      continue;
    }
    autoResumes.push({
      resumeRequestId,
      sessionId: String(payload.sessionId || sessionId || ""),
      controlId: String(payload.controlId || ""),
    });
  }
  return autoResumes;
}
