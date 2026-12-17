/**
 * 面板展示文件：只从 canonical `display.files` / 单文件 `display` 字段派生。
 *
 * <p>URL 不进入展示模型；真实预览地址由文件侧栏的 workspace catalog 提供。</p>
 */

import type { WorkspaceFileItem, WorkspaceItem } from "@/conversation/render/workspaceItem";

/** 面板主文件：多文件取第一个，单文件读 `display.path`。 */
export function resolvePrimaryFile(
  item?: WorkspaceItem
): WorkspaceFileItem | undefined {
  if (!item) {
    return undefined;
  }
  if (item.files.length) {
    return item.files[0];
  }
  const display = item.display;
  if (display.kind === "file_diff" || display.kind === "read") {
    const path = display.path;
    if (!path) {
      return undefined;
    }
    const name = path.split("/").pop() || path;
    return { name, path };
  }
  return undefined;
}
