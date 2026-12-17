/**
 * 右侧面板的唯一只读视图模型。
 *
 * <p>输入只有 canonical 的 `WorkspaceItem`（由 `ToolCardModel` 派生）：
 * 工具名、入参、出参、`display` 都是行自带事实，面板不再解析
 * `toolResult` / `resultMap`。</p>
 */

import type { ToolDisplay } from "@/conversation/protocol/rows";
import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import { normalizeToolName } from "@/components/Dialogue/tools/toolMeta";

export type PanelItemModel = {
  item: WorkspaceItem;
  /** 已归一化的工具名（小写）；MCP 原名仍保留在 `rawToolName`。 */
  toolName: string;
  rawToolName: string;
  status: WorkspaceItem["status"];
  settled: boolean;
  toolCallId: string;
  inputText: string;
  outputText: string;
  output: string[];
  display: ToolDisplay;
  errorMessage: string;
  deepSearch?: DeepSearchTimelineCardModel;
};

export function toPanelItemModel(item?: WorkspaceItem): PanelItemModel | undefined {
  if (!item) {
    return undefined;
  }
  return {
    item,
    toolName: normalizeToolName(item.toolName),
    rawToolName: item.toolName,
    status: item.status,
    settled: item.status !== "running",
    toolCallId: item.toolCallId,
    inputText: item.inputText,
    outputText: item.outputText,
    output: item.output,
    display: item.display,
    errorMessage: item.errorMessage,
    deepSearch: item.deepSearch,
  };
}
