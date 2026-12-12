import type { ReactNode } from "react";
import {
  toAgentToolCardModel,
  toReadToolCardModel,
  type ToolCardModel,
} from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";
import { AskUserToolCall } from "./AskUserToolCall";
import { BrowserToolCall } from "./BrowserToolCall";
import DesktopControlCard from "../DesktopControlCard";
import { EditToolCall } from "./EditToolCall";
import { GenericToolCall } from "./GenericToolCall";
import { McpToolCall } from "./McpToolCall";
import { ReadToolCall } from "./ReadToolCall";
import { SubAgentToolCall } from "./SubAgentToolCall";
import type { OpenToolPreviewHandler } from "./toolPreviewSource";
import type { ToolRowStackPosition } from "./ToolRow";
import { useToolEntranceAnimation } from "./useToolEntranceAnimation";

export type ToolCallViewProps = {
  model: ToolCardModel;
  /**
   * 文件 / 差异预览仍需要原始任务；只允许透传，不得再读展示字段。
   * Agent 预览已改走 `previewRef`，不再从这里取身份。
   */
  legacyTask: CHAT.Task;
  previewRef: ToolPreviewRef;
  chat: CHAT.SessionTurnSummary;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
  /**
   * 当前对话是否正在流式输出。为 true 时，首次出现的工具卡会播一次进场淡入
   * （对齐 ZCode `streamingEntranceActive`）；历史回放 / 完成后重挂不播。
   */
  streaming?: boolean;
  changeActiveChat: (task: CHAT.Task, chat: CHAT.SessionTurnSummary) => void;
  changeFile?: CHAT.OpenFileHandler;
  changePlan?: () => void;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    chat: CHAT.SessionTurnSummary,
    model: ToolCardModel
  ) => void;
};

export type ToolRendererKind =
  | "edit"
  | "read"
  | "agent"
  | "askuser"
  | "desktop"
  | "mcp"
  | "deep_search"
  | "browser"
  | "generic";

/** 分流规则已收口到 `buildToolCardModel`；这里只读模型，不再二次判定。 */
export function resolveToolRendererKind(
  model: ToolCardModel
): ToolRendererKind {
  return model.presentation.kind;
}

/** 时间线统一入口：按工具名分发 Edit / Read / MCP / Agent / AskUser / Generic */
export function ToolCallView(props: ToolCallViewProps) {
  const kind = props.model.presentation.kind;
  // 进场淡入挂在最外层：ZCode 也是包在 `div.w-full` 上，而不是卡片内部。
  // 去重按 toolId，避免历史重放 / 虚拟列表重挂时整屏闪。
  const shouldAnimateEntrance = useToolEntranceAnimation(
    props.model.rowId,
    Boolean(props.streaming)
  );

  let content: ReactNode;
  if (kind === "edit") {
    content = <EditToolCall {...props} previewTask={props.legacyTask} />;
  } else if (kind === "read") {
    const readModel = toReadToolCardModel(props.model);
    content = readModel ? (
      <ReadToolCall
        model={readModel}
        previewTask={props.legacyTask}
        chat={props.chat}
        stackPosition={props.stackPosition}
        onOpenToolDiff={props.onOpenToolDiff}
      />
    ) : null;
  } else if (kind === "mcp") {
    content = <McpToolCall {...props} />;
  } else if (kind === "agent") {
    const agentModel = toAgentToolCardModel(props.model);
    content = agentModel ? (
      <SubAgentToolCall
        model={agentModel}
        previewRef={props.previewRef}
        chat={props.chat}
        stackPosition={props.stackPosition}
        onOpenAgent={props.onOpenAgent}
      />
    ) : null;
  } else if (kind === "askuser") {
    content = (
      <AskUserToolCall
        model={props.model.presentation.view}
        stackPosition={props.stackPosition}
        defaultExpanded={props.defaultExpanded}
      />
    );
  } else if (kind === "desktop") {
    content = <DesktopControlCard model={props.model.presentation.view} />;
  } else if (kind === "browser") {
    content = <BrowserToolCall view={props.model.presentation.view} />;
  } else {
    content = <GenericToolCall {...props} previewTask={props.legacyTask} />;
  }

  return (
    <div
      className="w-full"
      data-zcode-tool-stream-animate={shouldAnimateEntrance ? "true" : undefined}
    >
      {content}
    </div>
  );
}

