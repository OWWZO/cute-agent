import type { ReactNode } from "react";
import {
  toAgentToolCardModel,
  toReadToolCardModel,
  type ToolCardModel,
} from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";
import { AskUserToolCard } from "./AskUserToolCard";
import { AskUserToolCall } from "./AskUserToolCall";
import { ArtifactsToolCall } from "./ArtifactsToolCall";
import { BrowserToolCall } from "./BrowserToolCall";
import DesktopControlCard from "../DesktopControlCard";
import { DescribeToolCall } from "./DescribeToolCall";
import { EditToolCall } from "./EditToolCall";
import { EnterPlanModeToolCall } from "./EnterPlanModeToolCall";
import { ExitPlanModeToolCall } from "./ExitPlanModeToolCall";
import { GenericToolCall } from "./GenericToolCall";
import { KeyValueToolCall } from "./KeyValueToolCall";
import { ListToolCall } from "./ListToolCall";
import { McpToolCall } from "./McpToolCall";
import { ReadToolCall } from "./ReadToolCall";
import { SchemaToolCall } from "./SchemaToolCall";
import { SearchToolCall } from "./SearchToolCall";
import { SendMessageToolCall } from "./SendMessageToolCall";
import { SkillToolCall } from "./SkillToolCall";
import { SubAgentToolCall } from "./SubAgentToolCall";
import { TaskStopToolCall } from "./TaskStopToolCall";
import { TableToolCall } from "./TableToolCall";
import { TerminalToolCall } from "./TerminalToolCall";
import { TodoToolCall } from "./TodoToolCall";
import type { OpenToolPreviewHandler } from "./toolPreviewSource";
import { ToolRowDurationProvider, type ToolRowStackPosition } from "./ToolRow";
import { useToolEntranceAnimation } from "./useToolEntranceAnimation";
import { WebFetchToolCall } from "./WebFetchToolCall";
import { WebSearchToolCall } from "./WebSearchToolCall";

export type ToolCallViewProps = {
  model: ToolCardModel;
  previewRef: ToolPreviewRef;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
  /**
   * 当前对话是否正在流式输出。为 true 时，首次出现的工具卡会播一次进场淡入
   * （对齐 ZCode `streamingEntranceActive`）；历史回放 / 完成后重挂不播。
   */
  streaming?: boolean;
  /** 工具行所属会话；send_message 据此广播真实发送事件给集群树。 */
  sessionId?: string;
  /** 通用工具卡上的「打开工作区」入口（canvas / artifacts 预览）。 */
  onOpenWorkspace?: () => boolean | void;
  /** 产物卡里的图片 / 文件小窗点击后打开预览。 */
  onOpenFile?: CHAT.OpenFileHandler;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    model: ToolCardModel
  ) => void;
};

export type ToolRendererKind =
  | "edit"
  | "read"
  | "agent"
  | "askuser"
  | "ask_user"
  | "desktop"
  | "mcp"
  | "exec_command"
  | "write_stdin"
  | "code_execution"
  | "code_mode"
  | "host_cli"
  | "search"
  | "web_search"
  | "web_fetch"
  | "list"
  | "schema"
  | "describe"
  | "keyvalue"
  | "table"
  | "artifacts"
  | "todo"
  | "task_stop"
  | "message"
  | "plan_guidance"
  | "plan"
  | "skill"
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
    content = <EditToolCall {...props} />;
  } else if (kind === "read") {
    const readModel = toReadToolCardModel(props.model);
    content = readModel ? (
      <ReadToolCall
        model={readModel}
        stackPosition={props.stackPosition}
        onOpenToolDiff={props.onOpenToolDiff}
      />
    ) : null;
  } else if (kind === "mcp") {
    content = <McpToolCall {...props} />;
  } else if (
    kind === "exec_command" ||
    kind === "write_stdin" ||
    kind === "code_execution" ||
    kind === "code_mode" ||
    kind === "host_cli"
  ) {
    content = <TerminalToolCall {...props} />;
  } else if (kind === "list") {
    content = <ListToolCall {...props} />;
  } else if (kind === "schema") {
    content = <SchemaToolCall {...props} />;
  } else if (kind === "describe") {
    content = <DescribeToolCall {...props} />;
  } else if (kind === "keyvalue") {
    content = <KeyValueToolCall {...props} />;
  } else if (kind === "table") {
    content = <TableToolCall {...props} />;
  } else if (kind === "artifacts") {
    content = <ArtifactsToolCall {...props} />;
  } else if (kind === "search") {
    content = <SearchToolCall {...props} />;
  } else if (kind === "web_search") {
    content = <WebSearchToolCall {...props} />;
  } else if (kind === "web_fetch") {
    content = <WebFetchToolCall {...props} />;
  } else if (kind === "todo") {
    content = <TodoToolCall {...props} />;
  } else if (kind === "task_stop") {
    content = <TaskStopToolCall {...props} />;
  } else if (kind === "message") {
    content = (
      <SendMessageToolCall
        {...props}
        sessionId={props.sessionId}
        streaming={props.streaming}
      />
    );
  } else if (kind === "plan_guidance") {
    content = <EnterPlanModeToolCall {...props} />;
  } else if (kind === "plan") {
    content = (
      <ExitPlanModeToolCall
        model={props.model}
        onOpenWorkspace={props.onOpenWorkspace}
      />
    );
  } else if (kind === "ask_user") {
    content = <AskUserToolCard {...props} />;
  } else if (kind === "skill") {
    content = <SkillToolCall {...props} />;
  } else if (kind === "agent") {
    const agentModel = toAgentToolCardModel(props.model);
    content = agentModel ? (
      <SubAgentToolCall
        model={agentModel}
        previewRef={props.previewRef}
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
    content = (
      <BrowserToolCall
        model={props.model}
        stackPosition={props.stackPosition}
        defaultExpanded={props.defaultExpanded}
      />
    );
  } else {
    content = <GenericToolCall {...props} />;
  }

  return (
    <div
      className="w-full"
      data-cute-tool-stream-animate={shouldAnimateEntrance ? "true" : undefined}
    >
      <ToolRowDurationProvider durationMs={props.model.durationMs}>
        {content}
      </ToolRowDurationProvider>
    </div>
  );
}

