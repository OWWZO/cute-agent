/**
 * 工具组标题只依赖步骤数与运行态，不再引入旧过程模型。
 */
export function buildGroupTitle(
  stepCount: number,
  isPlanSolve: boolean,
  active: boolean,
  summary?: string
): string {
  const suffix = summary?.trim() ? ` · ${summary.trim()}` : "";
  if (isPlanSolve) {
    return `${active ? "正在执行计划" : "已执行计划"}${suffix}`;
  }
  // 只有会话通知（Todo）没有真实工具时，不制造「执行了 0 个步骤」这种空标题。
  if (stepCount === 0) {
    return active ? "更新任务清单" : "";
  }
  if (active) {
    return stepCount > 0 ? `正在执行 · ${stepCount} 个步骤${suffix}` : "正在执行";
  }
  return `执行了 ${stepCount} 个步骤${suffix}`;
}

/**
 * 过程行汇总（P1）：思考 Xs · N 工具 · 共 Ys。
 * 只写有真实数据的段：思考时长来自 reasoning 行起止时间戳，
 * 工具数来自 toolCall 行，总时长来自轮 durationMs；全无数据返回 undefined，
 * 调用方回退原状态文案，不编数字。
 */
export function buildProcessSummary(_input: {
  thinkingMs?: number;
  toolCount: number;
  totalMs?: number;
}): string | undefined {
  // 2026-12-23 王定版：过程行不再报工具计数/总秒数，只留状态文案「已工作 X」。
  return undefined;
}
