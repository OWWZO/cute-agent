import type {
  DeepSearchChapterWorkspaceModel,
  DeepSearchStage,
} from "@/types/deepSearch";
import {
  buildDeepSearchChapterWorkspaceModel,
  buildDeepSearchExtendMarkdown,
  buildDeepSearchResultItems,
  resolveTaskDeepSearchStage,
} from "@/utils/deepSearch";
import { buildSubAgentMarkdown, isSubAgentParentTask } from "@/utils/chat/subagent";
import {
  isTaskToolFinal,
  isTerminalToolStatus,
  resolveEffectiveToolStatus,
  resolveTaskFields,
  resolveTaskToolResult,
  resolveTaskToolResultText,
} from "@/utils/chat/toolCalls";
import { normalizeToolName } from "@/components/Dialogue/tools/toolMeta";
import type { PanelItemType, SearchListItem } from "./type";

/**
 * 右侧预览面板的只读视图模型。
 *
 * <p>面板里出现过重复渲染、状态闪回、字段各取各的根源，是 5 个文件各自
 * 下钻 `task`。这里把读取集中到唯一适配边界：
 * 渲染器只认这个扁平模型，不再关心字段原先躺在哪一层信封里。</p>
 */
export type PanelTaskModel = {
  task: PanelItemType;
  messageType: string;
  /** 已归一化的工具名（小写）；MCP 原名仍保留在 `rawToolName`。 */
  toolName: string;
  rawToolName: string;
  /** 生命周期最靠后的状态，迟到的 running 帧不会把终态改回去。 */
  status: string;
  isFinal: boolean;
  isSettled: boolean;
  toolCallId: string;
  isAgentParent: boolean;
  toolResultText: string;
  parsedToolResult?: unknown;
  isToolResultJsonValid: boolean;
  /** 面板主 Markdown 内容，已按 messageType 选好来源。 */
  markdown: string;
  codeOutput: string;
  summary: string;
  answer: string;
  reasoningContent: string;
  code: string;
  searchList: SearchListItem[];
  deepSearchStage: DeepSearchStage | null;
  deepSearchChapter: DeepSearchChapterWorkspaceModel | null;
  browserViewport?: { url: string; title: string; tree: string };
  desktop: { streamUrl: string; status: string };
  errorMsg: string;
};

function firstString(...values: unknown[]): string {
  for (const value of values) {
    if (typeof value === "string" && value.trim()) {
      return value;
    }
  }
  return "";
}

function parseToolResult(value: unknown): unknown {
  if (typeof value !== "string" || !value.trim()) {
    return undefined;
  }
  try {
    return JSON.parse(value);
  } catch {
    return undefined;
  }
}

/** 搜索结果可能本身就是数组，也可能包在 data / hits / results 字段里。 */
function pickSearchRows(value: unknown): unknown[] {
  if (Array.isArray(value)) {
    return value;
  }
  if (!value || typeof value !== "object") {
    return [];
  }
  const record = value as Record<string, unknown>;
  for (const candidate of [record.data, record.hits, record.results]) {
    if (Array.isArray(candidate)) {
      return candidate;
    }
  }
  return [];
}

function buildToolCallMarkdown(summary: string, toolName: string): string {
  if (summary) {
    return summary;
  }
  return toolName ? `正在调用 \`${toolName}\`` : "";
}

function resolveMarkdown(params: {
  task: PanelItemType;
  messageType: string;
  resultMap: Record<string, unknown>;
  toolResultText: string;
  isAgentParent: boolean;
}): string {
  const { task, messageType, resultMap, toolResultText, isAgentParent } = params;
  if (
    (messageType === "tool_call" || messageType === "tool_result") &&
    isAgentParent
  ) {
    return buildSubAgentMarkdown(task);
  }

  const codeOutput = firstString(resultMap.codeOutput);
  const answer = firstString(resultMap.answer);
  switch (messageType) {
    case "tool_result":
      return toolResultText;
    case "llm_reasoning":
      return firstString(
        task.reasoningContent,
        resultMap.reasoningContent,
        task.toolThought
      );
    case "tool_thought":
      return firstString(task.toolThought);
    case "tool_call":
      return buildToolCallMarkdown(
        firstString(resultMap.summary).trim(),
        firstString(resultMap.toolName)
      );
    case "code":
      return codeOutput || (firstString(resultMap.code) ? `\`\`\`\n${firstString(resultMap.code)}\n\`\`\`` : "");
    case "markdown":
    case "html":
    case "data_analysis":
      return codeOutput;
    case "deep_search":
    case "report":
      if (
        messageType === "deep_search" &&
        resolveTaskDeepSearchStage(task) === "extend" &&
        !answer
      ) {
        return buildDeepSearchExtendMarkdown(
          (resultMap.searchResult as { query?: unknown } | undefined)?.query
        );
      }
      return answer;
    default:
      return "";
  }
}

function buildSearchList(
  messageType: string,
  toolName: string,
  toolResultText: string,
  resultMap: Record<string, unknown>,
  deepSearchStage: DeepSearchStage | null
): SearchListItem[] {
  if (messageType === "tool_result") {
    if (toolName !== "search") {
      return [];
    }
    const parsed = parseToolResult(toolResultText);
    const rows = pickSearchRows(parsed);
    return rows.map((item) => {
      const row =
        item && typeof item === "object"
          ? (item as Record<string, unknown>)
          : {};
      return {
        name: firstString(row.pageName, row.name, row.title),
        pageContent: firstString(
          row.pageContent,
          row.page_content,
          row.snippet,
          row.content
        ),
        url: firstString(row.sourceUrl, row.source_url, row.url, row.link),
      };
    });
  }
  if (messageType === "knowledge") {
    const refList = Array.isArray(resultMap.refList) ? resultMap.refList : [];
    return refList
      .filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === "object")
      .map((item) => ({
        name: firstString(item.name),
        pageContent: firstString(item.pageContent),
        url: firstString(item.sourceUrl),
      }));
  }
  if (messageType !== "deep_search") {
    return [];
  }
  if (deepSearchStage !== "search" && deepSearchStage !== "chapter_summary") {
    return [];
  }
  return buildDeepSearchResultItems(
    (resultMap.searchResult as { docs?: unknown } | undefined)?.docs
  ) as SearchListItem[];
}

/**
 * 旧任务 → 面板只读模型。唯一允许接触 `resultMap` 的地方。
 *
 * <p>Phase 5 删 `CHAT.Task` 时只改这个函数，面板渲染器不用动。</p>
 */
export function toPanelTaskModel(
  task?: PanelItemType
): PanelTaskModel | undefined {
  if (!task) {
    return undefined;
  }
  const messageType = String(task.messageType ?? "");
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const toolResult = resolveTaskToolResult(task);
  const toolResultText = resolveTaskToolResultText(task, toolResult);
  const rawToolName = firstString(
    toolResult?.toolName,
    resultMap.toolName,
    (task as unknown as Record<string, unknown>).toolName
  );
  const status = resolveEffectiveToolStatus(task);
  const isFinal = isTaskToolFinal(task);
  const isAgentParent = isSubAgentParentTask(task);
  const answer = firstString(resultMap.answer);
  const deepSearchStage =
    messageType === "deep_search"
      ? resolveTaskDeepSearchStage(task)
      : null;
  const deepSearchChapter =
    messageType === "deep_search"
      ? (buildDeepSearchChapterWorkspaceModel({
          ...resultMap,
        }) ?? null)
      : null;
  const browserViewport =
    messageType === "browser_viewport"
      ? {
          url: firstString(resultMap.url),
          title: firstString(resultMap.title),
          tree: firstString(resultMap.tree),
        }
      : undefined;
  const desktop =
    messageType === "desktop_control"
      ? {
          streamUrl: firstString(resultMap.streamUrl),
          status: firstString(resultMap.status, status) || "pending",
        }
      : { streamUrl: "", status: "" };

  return {
    task,
    messageType,
    toolName: normalizeToolName(rawToolName),
    rawToolName,
    status,
    isFinal,
    isSettled: isFinal || isTerminalToolStatus(status),
    toolCallId: firstString(
      toolResult?.toolCallId,
      resultMap.toolCallId,
      (task as unknown as Record<string, unknown>).toolCallId
    ),
    isAgentParent,
    toolResultText,
    parsedToolResult: parseToolResult(toolResultText),
    isToolResultJsonValid:
      messageType === "tool_result" &&
      Boolean(toolResultText) &&
      parseToolResult(toolResultText) !== undefined,
    markdown: resolveMarkdown({
      task,
      messageType,
      resultMap,
      toolResultText,
      isAgentParent,
    }),
    codeOutput: firstString(resultMap.codeOutput),
    summary: firstString(resultMap.summary),
    answer,
    reasoningContent: firstString(resultMap.reasoningContent),
    code: firstString(resultMap.code),
    searchList: buildSearchList(
      messageType,
      normalizeToolName(rawToolName),
      toolResultText,
      resultMap,
      deepSearchStage
    ),
    deepSearchStage,
    deepSearchChapter,
    browserViewport,
    desktop,
    errorMsg: firstString(resultMap.errorMsg, resultMap.error_message),
  };
}
