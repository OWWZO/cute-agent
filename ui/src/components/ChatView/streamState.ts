/**
 * canonical 工具项（`WorkspaceItem`）的展示判定。
 *
 * <p>这里只读服务端行已经给出的 `toolName` / `display`，不再解析旧任务树、
 * `resultMap` 或 `toolResult`。</p>
 */

import type { WorkspaceItem } from "@/conversation/render/workspaceItem";

export function resolveTaskToolName(item?: WorkspaceItem): string {
  return String(item?.toolName || "").toLowerCase();
}

export function isRunSqlTask(item?: WorkspaceItem): boolean {
  return resolveTaskToolName(item) === "run_sql";
}

/** 只有成功且带结果的 run_sql 才值得打开右侧面板。 */
export function isRunSqlPanelWorthy(item?: WorkspaceItem): boolean {
  if (!isRunSqlTask(item)) {
    return false;
  }
  return item?.status === "ok";
}

/** canvas_publish 的产物由 canonical `display.artifacts` 声明。 */
export function isCanvasPublishPreviewTask(item?: WorkspaceItem): boolean {
  if (!item) {
    return false;
  }
  if (resolveTaskToolName(item) !== "canvas_publish") {
    return false;
  }
  return item.display.kind === "artifacts" && (item.display.files?.length ?? 0) > 0;
}
