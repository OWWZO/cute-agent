const DEFAULT_THINKING_EFFORT = "high";

/**
 * 组装发送载荷。
 * 标准 Agent 透传深度思考、文件、模型和计划模式等字段。
 */
export function buildSubmitPayload(params: {
  question: string;
  collaborationMode: "normal" | "cluster";
  agentKey?: string | null;
  uploadedFiles: CHAT.TFile[];
  model?: string;
  thinking?: boolean;
  thinkingEffort?: string | null;
  forcePlanMode?: boolean;
}) {
  const model = params.model?.trim() || undefined;
  const thinking = params.thinking;
  const thinkingEffort = params.thinking
    ? params.thinkingEffort?.trim() || DEFAULT_THINKING_EFFORT
    : undefined;
  const base = {
    message: params.question.trim(),
    files: params.uploadedFiles.length > 0 ? params.uploadedFiles : undefined,
    model,
    thinking,
    thinkingEffort,
  };

  return {
    ...base,
    collaborationMode: params.collaborationMode,
    ...(params.collaborationMode === "normal" && params.agentKey?.trim()
      ? { agentKey: params.agentKey.trim() }
      : {}),
    ...(params.forcePlanMode ? { forcePlanMode: true } : {}),
  };
}
