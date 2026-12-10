/**
 * 工具组标题只依赖展示任务和步骤数，不再引入整套旧过程模型。
 */
export function buildGroupTitle(
  container: CHAT.Task | undefined,
  stepCount: number,
  isPlanSolve: boolean,
  active: boolean
): string {
  if (isPlanSolve && container?.task?.trim()) {
    return container.task.trim();
  }
  // 只有会话通知（Todo）没有真实工具时，不制造「执行了 0 个步骤」这种空标题。
  if (stepCount === 0) {
    return active ? "更新任务清单" : "";
  }
  if (active) {
    return stepCount > 0 ? `正在执行 · ${stepCount} 个步骤` : "正在执行";
  }
  return `执行了 ${stepCount} 个步骤`;
}
