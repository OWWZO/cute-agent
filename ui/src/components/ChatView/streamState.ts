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

const WORKSPACE_PREVIEW_KINDS = new Set<WorkspaceItem["kind"]>([
  "deep_search",
  "plan",
]);

/**
 * 当前工具项是否有资格自动占用右侧工作区。
 *
 * MCP、Bash、Search、Todo 等工具卡的正文已经在时间线里展示，结果可能包含
 * 原始 JSON；它们不是右侧预览的产物，不能在流式过程中被自动打开成任务 tab。
 */
export function isWorkspacePreviewableTask(item?: WorkspaceItem): boolean {
  if (!item) {
    return false;
  }
  if (item.files.length > 0) {
    return true;
  }
  if (isRunSqlTask(item)) {
    return isRunSqlPanelWorthy(item);
  }
  if (item.display.kind === "browser") {
    const display = item.display;
    return Boolean(
      display.url ||
        display.title ||
        (display.steps?.length ?? 0) > 0
    );
  }
  return WORKSPACE_PREVIEW_KINDS.has(item.kind);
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

/**
 * 计划类工具行是否需要占据右侧工作区。
 *
 * 计划正文已经由时间线里的只读计划卡承载，右侧面板应由用户点「查看完整计划」
 * 显式打开，而不是在流式过程中自动弹出一个空白 tab。
 */
export function isPlanTask(item?: WorkspaceItem): boolean {
  if (!item) {
    return false;
  }
  return item.display.kind === "plan" || resolveTaskToolName(item) === "exit_plan_mode";
}
