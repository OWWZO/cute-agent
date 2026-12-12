import type { AgentPhase } from "@/types/agentRuntime";
import type { SubAgentDisplay } from "@/utils/chat/subagent";

import type { ToolCardModel, ToolCardStatus } from "./toolCardModel";
import { toToolCardModelFromTask } from "./toolCardModel";

export type ToolPreviewRef = {
  rowId: string;
  toolCallId: string;
  toolName: string;
  messageType: string;
  status: ToolCardStatus;
  displayName?: string;
  childSessionId?: string;
  childRequestId?: string;
  agent?: {
    view: SubAgentDisplay;
    rejectedDispatch: boolean;
    phase: AgentPhase | null;
    nestedCount: number;
  };
};

/**
 * 预览身份只从强类型模型取：不再回头扫父会话任务、也不再猜字段。
 */
export function toolPreviewRefFromModel(model: ToolCardModel): ToolPreviewRef {
  if (model.presentation.kind === "agent") {
    const { view, meta } = model.presentation;
    return {
      rowId: model.rowId,
      toolCallId: model.toolCallId || model.rowId,
      toolName: model.toolName,
      messageType: model.messageType,
      status: model.status,
      displayName: view.description || view.subagentType || model.toolName,
      childSessionId: view.childSessionId || undefined,
      childRequestId: view.childRequestId || undefined,
      agent: {
        view,
        rejectedDispatch: meta.rejectedDispatch,
        phase: meta.phase,
        nestedCount: meta.nestedCount,
      },
    };
  }
  return {
    rowId: model.rowId,
    toolCallId: model.toolCallId || model.rowId,
    toolName: model.toolName,
    messageType: model.messageType,
    status: model.status,
    displayName: model.toolName,
  };
}

/** 旧任务袋入口（Timeline / Home）走同一模型后再取身份。 */
export function toolPreviewRefFromTask(task: CHAT.Task): ToolPreviewRef {
  return toolPreviewRefFromModel(toToolCardModelFromTask(task));
}
