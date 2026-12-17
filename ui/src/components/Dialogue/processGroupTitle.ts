/**
 * 工具组标题只依赖步骤数与运行态，不再引入旧过程模型。
 */
export function buildGroupTitle(
  stepCount: number,
  isPlanSolve: boolean,
  active: boolean
): string {
  if (isPlanSolve) {
    return active ? "正在执行计划" : "已执行计划";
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
