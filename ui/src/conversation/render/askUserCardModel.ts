import type { AskUserHitlCardModel } from "./hitlCardModel";
import {
  normalizeAskQuestions,
  parseAskAnswersRecord,
  parseAskInput,
  parseAskOutput,
} from "@/components/Dialogue/tools/askUserToolParse";
import {
  resolveTaskToolArg,
  resolveTaskToolOutput,
  resolveTaskToolStatus,
  resolveToolKey,
} from "@/components/Dialogue/tools/toolTaskAdapter";

/** ask-user 载荷查找顺序：扁平任务 → task 顶层。 */
function readToolPayload(tool: CHAT.Task) {
  const resultMap = tool as unknown as Record<string, unknown>;
  const toolAny = tool as unknown as Record<string, unknown>;
  return { resultMap, toolAny };
}

function resolveQuestions(tool: CHAT.Task) {
  const { resultMap, toolAny } = readToolPayload(tool);
  const fromMap = resultMap.questions || toolAny.questions || undefined;
  const fromMapParsed = normalizeAskQuestions(fromMap);
  if (fromMapParsed.length) return fromMapParsed;
  return parseAskInput(resolveTaskToolArg(tool));
}

function resolveAnswers(tool: CHAT.Task) {
  const { resultMap, toolAny } = readToolPayload(tool);
  const fromMap = parseAskAnswersRecord({
    answers: resultMap.answers || toolAny.answers,
    note: resultMap.note || toolAny.note,
  });
  if (fromMap.recognized) return fromMap;
  return parseAskOutput(resolveTaskToolOutput(tool));
}

export function askUserRowStatus(
  status: string
): "running" | "ok" | "error" | "suspended" {
  const normalized = status.trim().toLowerCase();
  if (normalized === "running" || normalized === "pending") return "running";
  if (normalized === "failed" || normalized === "error") return "error";
  if (
    normalized === "cancelled" ||
    normalized === "canceled" ||
    normalized === "stopped"
  ) {
    return "suspended";
  }
  return "ok";
}

export const EMPTY_ASK_USER_VIEW: AskUserHitlCardModel = {
  kind: "ask_user",
  rowId: "",
  identity: "",
  pending: false,
  settled: true,
  questionId: "",
  isFinal: true,
  sessionId: "",
  questions: [],
  output: { recognized: false, answers: {}, note: "" },
  rawLines: [],
  status: "success",
  hasNoAnswer: false,
  noAnswerText: "未提供回答",
};

/** 旧任务袋 → ask-user 卡模型；canonical 行也走同一函数。 */
export function askUserCardModelFromTask(
  tool: CHAT.Task
): AskUserHitlCardModel {
  const { resultMap, toolAny } = readToolPayload(tool);
  const questions = resolveQuestions(tool);
  const output = resolveAnswers(tool);
  const status = resolveTaskToolStatus(tool);
  const rawLines = resolveTaskToolOutput(tool);
  const questionId = resolveToolKey(tool);
  const pending = askUserRowStatus(status) === "running";
  const hasNoAnswer =
    output.recognized && Object.keys(output.answers).length === 0;
  return {
    kind: "ask_user",
    rowId: questionId,
    identity: `ask_user_question:${questionId}`,
    pending,
    settled: !pending,
    questionId,
    isFinal: !pending,
    sessionId: String(resultMap.sessionId || toolAny.sessionId || ""),
    questions,
    output,
    rawLines,
    status,
    hasNoAnswer,
    noAnswerText: hasNoAnswer
      ? output.note || "未回答，已自动继续"
      : "未提供回答",
  };
}
