import type { AskUserResumeEventDetail } from "@/services/askUser";
import { resolveHitlResumeIntent } from "@/utils/hitlResumeIntent";

/**
 * 刷新后只收集「答案已落库但续跑未发出」的 AskUserQuestion。
 * pending 卡片本身由 canonical hitl 行渲染，不再修改会话壳。
 */
export function collectPendingAskUserResumes(
  sessionId: string,
  pending: Record<string, unknown>[]
): AskUserResumeEventDetail[] {
  const autoResumes: AskUserResumeEventDetail[] = [];
  for (const payload of pending) {
    const clientStatus = String(payload.status || "pending").toLowerCase();
    if (clientStatus !== "answered") {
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
    const answers = payload.answers;
    autoResumes.push({
      resumeRequestId,
      sessionId: String(payload.sessionId || sessionId || ""),
      questionId: String(payload.questionId || ""),
      ...(answers && typeof answers === "object"
        ? { answers: answers as Record<string, string> }
        : {}),
    });
  }
  return autoResumes;
}
