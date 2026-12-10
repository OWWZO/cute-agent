type NavigationEntry = {
  type?: string;
};

/**
 * 判断当前页面是 renderer reload（F5 / 刷新）还是应用冷启动。
 *
 * 只有刷新才应该恢复“用户上次正在看的会话”；新标签页、新窗口和
 * 应用冷启动都应回到新建任务。测试允许注入 entries，避免依赖真实导航。
 */
export function isRendererReloadNavigation(
  entries?: readonly NavigationEntry[]
): boolean {
  if (entries) {
    return entries[0]?.type === "reload";
  }
  if (
    typeof performance === "undefined" ||
    typeof performance.getEntriesByType !== "function"
  ) {
    return false;
  }
  const navEntries = performance.getEntriesByType(
    "navigation"
  ) as NavigationEntry[];
  return navEntries[0]?.type === "reload";
}
