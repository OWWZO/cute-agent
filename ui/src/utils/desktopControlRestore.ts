import type { DesktopControlResumeEventDetail } from "@/services/desktopControl";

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
    const status = String(payload.status || "pending");
    const resumeRequestId = String(payload.resumeRequestId || "").trim();
    if (status === "pending" || !resumeRequestId) {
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
