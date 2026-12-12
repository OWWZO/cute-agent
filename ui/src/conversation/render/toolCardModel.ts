import type { ConversationRow } from "../protocol/rows";
import { toConversationToolTask } from "./conversationToolTask";
import {
  resolveTaskFields,
  resolveTaskToolResult,
} from "@/utils/chat/toolCalls";
import {
  isSubAgentParentTask,
  isRejectedDispatch,
  resolveSubAgentDisplay,
  type SubAgentDisplay,
} from "@/utils/chat/subagent";
import { projectAgentMember } from "@/utils/chat/agentRuntimeProjector";
import type { AgentPhase } from "@/types/agentRuntime";
import { getTaskFiles } from "@/utils/taskArtifacts";
import {
  resolveTaskToolArg,
  resolveTaskToolName,
  resolveTaskToolOutput,
  resolveTaskToolPatch,
  resolveTaskToolStatus,
  resolveToolKey,
} from "@/components/Dialogue/tools/toolTaskAdapter";
import {
  isToolArgStreaming,
  shouldShowToolArgStream,
} from "@/components/Dialogue/tools/toolStreamPreview";
import { normalizeToolName } from "@/components/Dialogue/tools/toolMeta";
import { isMcpToolName } from "@/components/Dialogue/tools/mcpToolName";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import { buildDeepSearchTimelineCardModel } from "@/utils/deepSearch";
import type { AskUserHitlCardModel, DesktopHitlCardModel } from "./hitlCardModel";
import { askUserCardModelFromTask } from "./askUserCardModel";
import { desktopCardModelFromTask } from "./desktopCardModel";
import {
  browserCardModelFromTask,
  type BrowserToolCardView,
} from "./browserCardModel";
import {
  extractReadNotice,
  extractReadSnippet,
  type ReadSnippet,
} from "@/components/Dialogue/tools/toolPreviewSource";

export type ToolCardStatus = "running" | "ok" | "error" | "suspended";

export type ToolCardKind =
  | "generic"
  | "edit"
  | "read"
  | "mcp"
  | "agent"
  | "askuser"
  | "desktop"
  | "deep_search"
  | "browser";

type ToolCardBase = {
  /** 稳定身份：折叠状态持久化与进场动画去重共用。 */
  rowId: string;
  toolCallId: string;
  toolName: string;
  messageType: string;
  status: ToolCardStatus;
  /** 原始入参文本（流式期间可能尚未闭合）。 */
  inputText: string;
  /** 展示用输出行；已去重、已按行拆分。 */
  output: string[];
  /** 工具结果原文；read 卡片拿它做错误兜底。 */
  resultText: string;
  /** 原始结果对象/文本；仅“无参数无输出”时的 raw JSON 兜底使用。 */
  rawResult: unknown;
  /** 工具失败正文；不参与“是否失败”的判断，只用于展示。 */
  errorMessage: string;
  /** 后端 unified diff；拿不到时由卡片自己回退 LCS。 */
  patch: string | null;
  truncated: boolean;
  argsStreaming: boolean;
  showArgStream: boolean;
  /** 仅 canvas/html 卡需要的工作区文件列表。 */
  files: CHAT.TFile[];
  progressText?: string;
  progressPercent?: number;
};

export type ToolCardModel =
  | (ToolCardBase & { presentation: { kind: "generic" } })
  | (ToolCardBase & { presentation: { kind: "edit" } })
  | (ToolCardBase & { presentation: { kind: "mcp" } })
  | (ToolCardBase & {
      presentation: {
        kind: "read";
        snippet: ReadSnippet | null;
        notice: string | null;
      };
    })
  | (ToolCardBase & {
      presentation: {
        kind: "agent";
        view: SubAgentDisplay;
        meta: {
          rejectedDispatch: boolean;
          phase: AgentPhase | null;
          nestedCount: number;
        };
      };
    })
  | (ToolCardBase & {
      presentation: { kind: "askuser"; view: AskUserHitlCardModel };
    })
  | (ToolCardBase & {
      presentation: { kind: "desktop"; view: DesktopHitlCardModel };
    })
  | (ToolCardBase & {
      presentation: { kind: "browser"; view: BrowserToolCardView };
    })
  | (ToolCardBase & {
      presentation: {
        kind: "deep_search";
        view: DeepSearchTimelineCardModel | undefined;
      };
    });

export type ReadToolCardModel = Extract<
  ToolCardModel,
  { presentation: { kind: "read" } }
>;
export type AgentToolCardModel = Extract<
  ToolCardModel,
  { presentation: { kind: "agent" } }
>;

/** discriminated union 的嵌套属性无法反向收窄父对象，统一在这里断言一次。 */
export function toReadToolCardModel(
  model: ToolCardModel
): ReadToolCardModel | null {
  return model.presentation.kind === "read"
    ? (model as ReadToolCardModel)
    : null;
}

export function toAgentToolCardModel(
  model: ToolCardModel
): AgentToolCardModel | null {
  return model.presentation.kind === "agent"
    ? (model as AgentToolCardModel)
    : null;
}

const CANVAS_TOOL_NAMES = new Set(["canvas_publish", "html"]);

function firstString(...values: unknown[]): string {
  for (const value of values) {
    if (typeof value === "string" && value.trim()) {
      return value;
    }
  }
  return "";
}

function toFiniteNumber(value: unknown): number | undefined {
  if (typeof value === "number" && Number.isFinite(value)) {
    return value;
  }
  if (typeof value === "string" && value.trim()) {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : undefined;
  }
  return undefined;
}

/**
 * 与 `toolRegistry.resolveToolRendererKind` 的历史规则逐条一致。
 *
 * MCP 必须用原始工具名判断：`normalizeToolName` 会小写化，破坏 server/tool 段大小写。
 */
function resolveToolCardKind(
  task: CHAT.Task,
  toolName: string,
  messageType: string
): ToolCardKind {
  if (isMcpToolName(toolName)) {
    return "mcp";
  }
  if (messageType === "deep_search") {
    return "deep_search";
  }
  if (messageType === "browser") {
    return "browser";
  }
  const normalized = normalizeToolName(toolName);
  if (normalized === "edit" || normalized === "write" || normalized === "multi_edit") {
    return "edit";
  }
  if (normalized === "read") {
    return "read";
  }
  if (isSubAgentParentTask(task)) {
    return "agent";
  }
  if (normalized === "askuserquestion" || messageType === "ask_user_question") {
    return "askuser";
  }
  if (normalized === "requestdesktopcontrol" || messageType === "desktop_control") {
    return "desktop";
  }
  return "generic";
}

/**
 * 唯一适配边界：把工具行解析成渲染器只读的命名视图模型。
 *
 * 这里允许暂时复用旧的解析器；Phase 5 删除 `resultMap` 时只改这一个函数，
 * 渲染器不需要再动。
 */
export function buildToolCardModel(task: CHAT.Task): ToolCardModel {
  const toolName = resolveTaskToolName(task);
  const messageType = String(task.messageType ?? "");
  const kind = resolveToolCardKind(task, toolName, messageType);
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const resolvedResult = resolveTaskToolResult(task);
  const isMigrated =
    kind === "generic" ||
    kind === "edit" ||
    kind === "read" ||
    kind === "mcp" ||
    kind === "deep_search";
  const needsPatch = kind === "edit" || kind === "generic";
  const normalizedName = normalizeToolName(toolName);
  const needsFiles =
    kind === "generic" &&
    (CANVAS_TOOL_NAMES.has(normalizedName) || messageType === "html");
  const base: ToolCardBase = {
    rowId: resolveToolKey(task),
    toolCallId: firstString(
      resultMap.toolCallId,
      (task as unknown as Record<string, unknown>).toolCallId
    ),
    toolName,
    messageType,
    status: resolveTaskToolStatus(task),
    inputText: isMigrated ? resolveTaskToolArg(task) : "",
    output: isMigrated ? resolveTaskToolOutput(task) : [],
    resultText:
      typeof resolvedResult?.toolResult === "string"
        ? resolvedResult.toolResult
        : "",
    rawResult:
      resultMap.toolResult ??
      resolvedResult?.toolResult ??
      (task as unknown as Record<string, unknown>).result ??
      null,
    errorMessage: isMigrated
      ? firstString(resultMap.errorMsg, resultMap.error_message)
      : "",
    patch: needsPatch ? resolveTaskToolPatch(task) : null,
    truncated: isMigrated && resultMap.truncated === true,
    argsStreaming: isMigrated && isToolArgStreaming(task),
    showArgStream: isMigrated && shouldShowToolArgStream(task),
    files: needsFiles ? getTaskFiles(task) : [],
    progressText:
      kind === "mcp" ? firstString(resultMap.progressText) || undefined : undefined,
    progressPercent: kind === "mcp" ? toFiniteNumber(resultMap.progressPercent) : undefined,
  };

  if (kind === "read") {
    return {
      ...base,
      presentation: {
        kind,
        snippet: extractReadSnippet(task),
        notice: extractReadNotice(task),
      },
    };
  }
  if (kind === "deep_search") {
    return {
      ...base,
      presentation: {
        kind,
        view: buildDeepSearchTimelineCardModel(task),
      },
    };
  }
  if (kind === "agent") {
    const member = projectAgentMember(task);
    return {
      ...base,
      presentation: {
        kind,
        view: resolveSubAgentDisplay(task),
        meta: {
          rejectedDispatch: isRejectedDispatch(task),
          phase: member?.phase ?? null,
          nestedCount: (task.children || []).length,
        },
      },
    };
  }
  if (kind === "askuser") {
    return {
      ...base,
      presentation: { kind, view: askUserCardModelFromTask(task) },
    };
  }
  if (kind === "desktop") {
    return {
      ...base,
      presentation: { kind, view: desktopCardModelFromTask(task) },
    };
  }
  if (kind === "browser") {
    return {
      ...base,
      presentation: { kind, view: browserCardModelFromTask(task) },
    };
  }
  return { ...base, presentation: { kind } } as ToolCardModel;
}

/** canonical 行 → 工具卡视图模型（新链路唯一入口）。 */
export function toToolCardModel(
  row: Extract<ConversationRow, { kind: "toolCall" | "subagent" }>
): ToolCardModel {
  return buildToolCardModel(toConversationToolTask(row));
}

/**
 * 旧 `CHAT.Task` → 视图模型。
 *
 * 只给尚未迁移的 Home/Timeline 入口用；新链路必须走 `toToolCardModel(row)`。
 */
export function toToolCardModelFromTask(task: CHAT.Task): ToolCardModel {
  return buildToolCardModel(task);
}
