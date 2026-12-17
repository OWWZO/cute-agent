export type { DeepSearchCardItem as SearchListItem } from "@/types/deepSearch";

/**
 * 面板可直接消费的展示项。
 *
 * <p>唯一来源是 canonical `ToolCardModel` 派生出的 `WorkspaceItem`：
 * 面板不再接触旧任务树、`resultMap` 或 `toolResult`。</p>
 */
export type { WorkspaceItem as PanelItemType } from "@/conversation/render/workspaceItem";
