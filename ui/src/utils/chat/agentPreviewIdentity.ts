import type { AgentPreviewIdentity } from "@/components/ActionView/workspaceFiles";
import type { WorkspaceAgentTab } from "@/components/ActionView/workspaceFiles";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";

type AgentPreviewIdentitySource = {
  tab: WorkspaceAgentTab;
  resolvedRef?: ToolPreviewRef;
  resolvedChat?: CHAT.SessionTurnSummary;
};

export type ResolvedAgentPreviewIdentity = {
  childSessionId?: string;
  childRequestId?: string;
  toolCallId?: string;
  sourceSessionId?: string;
  sourceRequestId?: string;
};

function readRefIdentity(
  ref?: ToolPreviewRef
): ResolvedAgentPreviewIdentity {
  if (!ref) {
    return {};
  }
  return {
    childSessionId: ref.childSessionId || undefined,
    childRequestId: ref.childRequestId || undefined,
    toolCallId: ref.toolCallId || ref.rowId || undefined,
  };
}

type IdentityCandidate = ResolvedAgentPreviewIdentity & {
  sourceSessionId?: string;
  sourceRequestId?: string;
};

function candidate(
  identity: ResolvedAgentPreviewIdentity,
  sourceChat?: CHAT.SessionTurnSummary
): IdentityCandidate {
  return {
    ...identity,
    sourceSessionId: sourceChat?.sessionId || undefined,
    sourceRequestId: sourceChat?.requestId || undefined,
  };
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
  resolvedRef,
  resolvedChat,
}: AgentPreviewIdentitySource): ResolvedAgentPreviewIdentity {
  const preview = tab.previewIdentity as AgentPreviewIdentity | undefined;
  const candidates = [
    candidate(readRefIdentity(resolvedRef), resolvedChat),
    candidate(readRefIdentity(tab.previewRef), tab.fallbackChat),
    {
      ...(preview || {}),
      sourceSessionId: preview?.sourceSessionId,
      sourceRequestId: preview?.sourceRequestId,
    },
  ];

  const withIdentity = candidates.find(
    (candidate) => Boolean(candidate?.childSessionId)
  );
  return {
    childSessionId: withIdentity?.childSessionId,
    childRequestId: withIdentity?.childRequestId,
    toolCallId:
      preview?.toolCallId ||
      resolvedRef?.toolCallId ||
      tab.toolCallId ||
      undefined,
    sourceSessionId:
      withIdentity?.sourceSessionId
      || resolvedChat?.sessionId
      || preview?.sourceSessionId,
    sourceRequestId:
      withIdentity?.sourceRequestId
      || resolvedChat?.requestId
      || preview?.sourceRequestId,
  };
}

/** 所有入口打开 Agent 预览时共用的身份快照生成函数。 */
export function buildAgentPreviewIdentity({
  ref,
  chat,
  fallbackSessionId,
}: {
  ref: ToolPreviewRef;
  chat: CHAT.SessionTurnSummary;
  fallbackSessionId?: string;
}): ResolvedAgentPreviewIdentity {
  const identity = readRefIdentity(ref);
  return {
    childSessionId: identity.childSessionId,
    childRequestId: identity.childRequestId,
    toolCallId: identity.toolCallId || ref.rowId || undefined,
    sourceSessionId: chat.sessionId || fallbackSessionId || undefined,
    sourceRequestId: chat.requestId || undefined,
  };
}

/**
 * 从一层预览里继续打开下一层 Agent 时，宿主会话的兜底值。
 *
 * 外层 tab 的主会话不是子会话面板的真实宿主；优先沿用当前 tab 解析出的
 * `childSessionId`，其次才是来源会话。否则从子会话点孙 Agent 会去主会话里找卡。
 */
export function resolveAgentPreviewFallbackSessionId(
  currentSessionId: string,
  hostSessionId?: string
): string {
  return hostSessionId || currentSessionId;
}
