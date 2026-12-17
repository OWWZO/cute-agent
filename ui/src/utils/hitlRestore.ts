import { dispatchAskUserResume } from "@/services/askUser";
import { dispatchDesktopControlResume } from "@/services/desktopControl";
import { dispatchPlanApprovalResume } from "@/services/planApproval";
import { collectPendingAskUserResumes } from "@/utils/askUserRestore";
import { collectPendingDesktopControlResumes } from "@/utils/desktopControlRestore";
import { collectPendingPlanApprovalResumes } from "@/utils/planApprovalRestore";
import { scheduleHitlResumeDispatch } from "@/utils/hitlResumeIntent";

/** bootstrap 一次取回的三类 HITL pending。 */
export interface SessionHitlPending {
  askUser: Record<string, unknown>[];
  desktopControl: Record<string, unknown>[];
  planApproval: Record<string, unknown>[];
}

/**
 * 只派发「已决策但续跑未发出」的恢复意图。
 *
 * pending 卡片与运行态均由 canonical 行 + sessionState 提供，这里不再修改
 * conversation 壳，也不伪造 loading / status。
 */
export function applySessionHitlPending(
  sessionId: string,
  pending: SessionHitlPending
): void {
  scheduleHitlResumeDispatch(
    "ask-user",
    collectPendingAskUserResumes(sessionId, pending.askUser || []),
    dispatchAskUserResume
  );
  for (const item of collectPendingDesktopControlResumes(
    sessionId,
    pending.desktopControl || []
  )) {
    dispatchDesktopControlResume(item);
  }
  scheduleHitlResumeDispatch(
    "plan-approval",
    collectPendingPlanApprovalResumes(sessionId, pending.planApproval || []),
    dispatchPlanApprovalResume
  );
}
