/**
 * 工作区 / 右侧面板的唯一展示输入。
 *
 * <p>只从 canonical 的 `ToolCardModel` 派生，不再读旧任务树、`resultMap`、
 * `toolResult` 字符串。面板渲染器只认这个扁平模型。</p>
 */

import type { ConversationRow, ToolDisplay } from "../protocol/rows";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import {
  toToolCardModel,
  type ToolCardModel,
  type ToolCardStatus,
} from "./toolCardModel";

export type WorkspaceFileItem = {
  name: string;
  path?: string;
  mime?: string;
  size?: number;
};

export type WorkspaceItem = {
  /** 稳定身份：`rowId`，用于 tab 键与渲染 key。 */
  key: string;
  toolCallId: string;
  toolName: string;
  status: ToolCardStatus;
  inputText: string;
  outputText: string;
  output: string[];
  display: ToolDisplay;
  errorMessage: string;
  truncated: boolean;
  /** 展示面语义（与 `presentation.kind` 对齐，便于面板分派）。 */
  kind: ToolCardModel["presentation"]["kind"];
  deepSearch?: DeepSearchTimelineCardModel;
  files: WorkspaceFileItem[];
};

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

/** `display` 里的文件只保留展示字段，URL 一律不进模型。 */
function displayFiles(display: ToolDisplay): WorkspaceFileItem[] {
  if (display.kind !== "artifacts") {
    return [];
  }
  return (display.files ?? []).map((file) => ({
    name: text(file.name),
    path: text(file.path) || undefined,
    mime: text(file.mime) || undefined,
    size: typeof file.size === "number" ? file.size : undefined,
  }));
}

export function toWorkspaceItem(model: ToolCardModel): WorkspaceItem {
  return {
    key: model.rowId,
    toolCallId: model.toolCallId || model.rowId,
    toolName: model.toolName,
    status: model.status,
    inputText: model.inputText,
    outputText: model.outputText,
    output: model.output,
    display: model.display,
    errorMessage: model.errorMessage,
    truncated: model.truncated,
    kind: model.presentation.kind,
    deepSearch:
      model.presentation.kind === "deep_search"
        ? model.presentation.view
        : undefined,
    files: displayFiles(model.display),
  };
}

/** 从 canonical 行直接产出工作区模型；非工具行返回 null。 */
export function workspaceItemFromRow(
  row: ConversationRow
): WorkspaceItem | null {
  if (row.kind !== "toolCall" && row.kind !== "subagent") {
    return null;
  }
  return toWorkspaceItem(toToolCardModel(row));
}
