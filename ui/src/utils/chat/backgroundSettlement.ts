import { resolveTaskToolCallId } from "./toolCalls";

type SettlementPayload = {
  parentRequestId?: string;
  parentToolUseId?: string;
  status?: string;
  errorMsg?: string;
  childSessionId?: string;
  childRequestId?: string;
  finishedAt?: number;
};

const TERMINAL_CARD_STATUSES = new Set([
  "completed",
  "success",
  "failed",
  "stopped",
  "lost",
  "error",
  "timeout",
  "timed_out",
  "cancelled",
  "canceled",
]);

function asText(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

function settleToolResult(value: unknown, status: string): unknown {
  if (typeof value !== "string") {
    if (value && typeof value === "object" && !Array.isArray(value)) {
      const record = value as Record<string, unknown>;
      return {
        ...record,
        status,
        ...(record.toolResult !== undefined
          ? { toolResult: settleToolResult(record.toolResult, status) }
          : {}),
      };
    }
    return value;
  }
  return value.replace(
    /"status"\s*:\s*"(?:running|streaming|preparing)"/i,
    `"status":"${status}"`
  );
}

function findTaskByToolCallId(
  tasks: MESSAGE.Task[][] | undefined,
  toolCallId: string
): MESSAGE.Task | undefined {
  for (let groupIndex = (tasks?.length || 0) - 1; groupIndex >= 0; groupIndex -= 1) {
    const group = tasks?.[groupIndex] || [];
    for (let index = group.length - 1; index >= 0; index -= 1) {
      const task = group[index];
      if (resolveTaskToolCallId(task) === toolCallId) {
        return task;
      }
    }
  }
  return undefined;
}

export function applyBackgroundTaskSettlement(
  chat: CHAT.ChatItem,
  payload: SettlementPayload
): CHAT.ChatItem {
  const parentRequestId = asText(payload.parentRequestId);
  const parentToolUseId = asText(payload.parentToolUseId);
  if (!parentRequestId || !parentToolUseId || parentRequestId !== chat.requestId) {
    return chat;
  }

  const target = findTaskByToolCallId(chat.multiAgent?.tasks, parentToolUseId);
  if (!target) {
    return chat;
  }
  const resultMap = (target.resultMap || {}) as Record<string, unknown>;
  const nested = (resultMap.resultMap || {}) as Record<string, unknown>;
  const topToolResult = (target as unknown as Record<string, unknown>).toolResult;
  const previousStatus = String(
    resultMap.status || nested.status ||
      (topToolResult && typeof topToolResult === "object"
        ? (topToolResult as Record<string, unknown>).status
        : "") ||
      ""
  ).toLowerCase();
  const nextStatus = asText(payload.status).toLowerCase();
  // 结算帧必须带终态。running/空/未知状态一旦被当成 final 写入，
  // 还在执行的卡片会被永久冻住，后续真实结果也进不来。
  if (!TERMINAL_CARD_STATUSES.has(nextStatus)) {
    return chat;
  }
  if (TERMINAL_CARD_STATUSES.has(previousStatus)) {
    return chat;
  }

  const observation = asText(
    (resultMap.toolResult as Record<string, unknown> | undefined)?.toolResult ||
      resultMap.toolResult
  );
  const settledTopToolResult = settleToolResult(topToolResult, nextStatus);
  const settledNestedToolResult = settleToolResult(resultMap.toolResult, nextStatus);
  const updated: MESSAGE.Task = {
    ...target,
    ...(topToolResult !== undefined ? { toolResult: settledTopToolResult } : {}),
    finish: true,
    isFinal: true,
    resultMap: {
      ...resultMap,
      status: nextStatus,
      isFinal: true,
      ...(asText(payload.errorMsg) ? { errorMsg: asText(payload.errorMsg) } : {}),
      ...(asText(payload.childSessionId)
        ? { childSessionId: asText(payload.childSessionId) }
        : {}),
      ...(asText(payload.childRequestId)
        ? { childRequestId: asText(payload.childRequestId) }
        : {}),
      ...(typeof payload.finishedAt === "number"
        ? { finishedAt: payload.finishedAt }
        : {}),
      resultMap: {
        ...nested,
        status: nextStatus,
        isFinal: true,
      },
      toolResult:
        observation && nextStatus
          ? settledNestedToolResult
          : resultMap.toolResult,
    },
  } as MESSAGE.Task;

  const tasks = (chat.multiAgent?.tasks || []).map((group) =>
    (group || []).map((task) => (task === target ? updated : task))
  );
  return {
    ...chat,
    multiAgent: {
      ...(chat.multiAgent || { tasks: [] }),
      tasks,
    },
  };
}
