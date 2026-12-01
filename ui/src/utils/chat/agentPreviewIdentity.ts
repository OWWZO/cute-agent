import type { AgentPreviewIdentity } from "@/components/ActionView/workspaceFiles";
import type { WorkspaceAgentTab } from "@/components/ActionView/workspaceFiles";
import { findAgentTaskByToolCallId } from "./taskIdentity";
import { resolveSubAgentDisplay } from "./subagent";

type AgentPreviewIdentitySource = {
  tab: WorkspaceAgentTab;
  resolvedTool?: CHAT.Task;
  resolvedChat?: CHAT.ChatItem;
};

export type ResolvedAgentPreviewIdentity = {
  childSessionId?: string;
  childRequestId?: string;
  toolCallId?: string;
  sourceSessionId?: string;
  sourceRequestId?: string;
};

function readTaskIdentity(task?: CHAT.Task): ResolvedAgentPreviewIdentity {
  const display = resolveSubAgentDisplay(task);
  const record = task as unknown as Record<string, unknown> | undefined;
  const resultMap = (record?.resultMap || {}) as Record<string, unknown>;
  return {
    childSessionId: display.childSessionId || undefined,
    childRequestId: display.childRequestId || undefined,
    toolCallId: String(
      resultMap.toolCallId || record?.toolCallId || record?.messageId || ""
    ) || undefined,
  };
}

function findTaskInChat(
  chat: CHAT.ChatItem | undefined,
  toolCallId: string
): CHAT.Task | undefined {
  if (!chat || !toolCallId) {
    return undefined;
  }
  const direct = findAgentTaskByToolCallId(chat, toolCallId);
  if (direct) {
    return direct;
  }
  const identityKeys = new Set([
    toolCallId,
    String((chat as unknown as Record<string, unknown>).toolCallId || ""),
    String((chat as unknown as Record<string, unknown>).messageId || ""),
  ].filter(Boolean));
  const visit = (task?: CHAT.Task): CHAT.Task | undefined => {
    if (!task) {
      return undefined;
    }
    const taskRecord = task as unknown as Record<string, unknown>;
    if (
      identityKeys.has(String(taskRecord.toolCallId || ""))
      || identityKeys.has(String(taskRecord.messageId || ""))
      || identityKeys.has(String(taskRecord.id || ""))
    ) {
      return task;
    }
    for (const child of task.children || []) {
      const found = visit(child as CHAT.Task);
      if (found) {
        return found;
      }
    }
    return undefined;
  };
  for (const group of chat.multiAgent?.tasks || []) {
    for (const task of group || []) {
      const found = visit(task as CHAT.Task);
      if (found) {
        return found;
      }
    }
  }
  return undefined;
}

/**
 * 所有 Agent 预览入口共用的身份解析。
 *
 * 优先级固定为：调用方解析出的来源会话实时卡 → tab 兜底卡 →
 * 当前 / 兜底会话里同 toolCallId 的卡 → 打开时生成的身份快照。
 *
 * 身份是 `(childSessionId, childRequestId)` 元组：一旦选中某个候选，
 * 就整对使用它自己的字段，禁止把 A 的 session 和 B 的 request 拼在一起。
 */
export function resolveAgentPreviewIdentity({
  tab,
  resolvedTool,
  resolvedChat,
}: AgentPreviewIdentitySource): ResolvedAgentPreviewIdentity {
  const preview = tab.previewIdentity as AgentPreviewIdentity | undefined;
  const toolCallId = preview?.toolCallId || tab.toolCallId;
  const resolvedToolId = readTaskIdentity(resolvedTool).toolCallId;
  const candidates = [
    readTaskIdentity(resolvedTool),
    readTaskIdentity(tab.fallbackTool),
    readTaskIdentity(findTaskInChat(resolvedChat, toolCallId)),
    readTaskIdentity(findTaskInChat(tab.fallbackChat, toolCallId)),
    preview,
  ];

  const withIdentity = candidates.find(
    (candidate) => Boolean(candidate?.childSessionId)
  );
  return {
    childSessionId: withIdentity?.childSessionId,
    childRequestId: withIdentity?.childRequestId,
    toolCallId: preview?.toolCallId || resolvedToolId || tab.toolCallId || undefined,
    sourceSessionId:
      resolvedChat?.sessionId
      || preview?.sourceSessionId
      || undefined,
    sourceRequestId:
      resolvedChat?.requestId
      || preview?.sourceRequestId
      || undefined,
  };
}

/** 所有入口打开 Agent 预览时共用的身份快照生成函数。 */
export function buildAgentPreviewIdentity({
  task,
  chat,
  fallbackSessionId,
}: {
  task: CHAT.Task;
  chat: CHAT.ChatItem;
  fallbackSessionId?: string;
}): ResolvedAgentPreviewIdentity {
  const identity = readTaskIdentity(task);
  return {
    childSessionId: identity.childSessionId,
    childRequestId: identity.childRequestId,
    toolCallId: identity.toolCallId || task.id || task.messageId || undefined,
    sourceSessionId: chat.sessionId || fallbackSessionId || undefined,
    sourceRequestId: chat.requestId || undefined,
  };
}
