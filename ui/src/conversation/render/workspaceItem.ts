/**
 * 工作区 / 右侧面板的唯一展示输入。
 *
 * <p>只从 canonical 的 `ToolCardModel` 派生，不再读旧任务树、`resultMap`、
 * `toolResult` 字符串。面板渲染器只认这个扁平模型。</p>
 */

import type { ConversationRow, ToolDisplay } from "../protocol/rows";
import type { TurnRenderUnit } from "./buildTurnRenderUnits";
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

/**
 * 模型 → 工作区项缓存。模型已按行缓存（引用稳定），这里再按模型引用
 * 缓存一层，workspaceItems 每帧只剩数组组装；项对象身份稳定也让
 * 下游 memo / mergeWorkspaceItems 不再每帧看到“新任务”。
 */
const workspaceItemCache = new WeakMap<ToolCardModel, WorkspaceItem>();

export function toWorkspaceItem(model: ToolCardModel): WorkspaceItem {
  const cached = workspaceItemCache.get(model);
  if (cached) {
    return cached;
  }
  const item = buildWorkspaceItem(model);
  workspaceItemCache.set(model, item);
  return item;
}

function buildWorkspaceItem(model: ToolCardModel): WorkspaceItem {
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

/**
 * 合并当前轮工具项到会话级缓存。
 *
 * <p>轮次结束后 summary 快照会隐藏 toolCall 行，右侧已打开的任务 tab 不能
 * 因此退回打开瞬间的空快照；缓存保留最后一次看到的完整任务。</p>
 */
export function mergeWorkspaceItems(
  previous: ReadonlyMap<string, WorkspaceItem>,
  current: readonly WorkspaceItem[]
): Map<string, WorkspaceItem> {
  const next = new Map(previous);
  for (const item of current) {
    next.set(item.key, item);
  }
  return next;
}

/**
 * 轮次 → 该轮工作区项缓存。未变化轮次 unit 引用稳定，流式每帧
 * 只重组尾轮的项，其余轮次直接复用数组片段再拼接。
 */
const turnWorkspaceItemsCache = new WeakMap<
  TurnRenderUnit,
  WorkspaceItem[]
>();

/**
 * 上一次的工作区项数组。纯文本流式时工具项逐项不变，复用旧数组引用，
 * 让下游 useMemo（任务 tab 合并、面板派生）在文本帧直接命中，
 * 不再每帧对全部工具项重建 Map。
 */
let lastWorkspaceItems: WorkspaceItem[] = [];

export function workspaceItemsForTurns(
  turns: readonly TurnRenderUnit[]
): WorkspaceItem[] {
  const items: WorkspaceItem[] = [];
  for (const turn of turns) {
    let turnItems = turnWorkspaceItemsCache.get(turn);
    if (!turnItems) {
      turnItems = [];
      for (const row of turn.rows) {
        if (row.kind === "toolCall" || row.kind === "subagent") {
          turnItems.push(toWorkspaceItem(toToolCardModel(row)));
        }
      }
      turnWorkspaceItemsCache.set(turn, turnItems);
    }
    for (const item of turnItems) {
      items.push(item);
    }
  }
  const previous = lastWorkspaceItems;
  if (
    previous.length === items.length &&
    items.every((item, index) => item === previous[index])
  ) {
    return previous;
  }
  lastWorkspaceItems = items;
  return items;
}
