import { buildAction } from "@/utils/chat";

export type BrowserStepView = {
  goal: string;
  status: string;
};

export type BrowserToolCardView = {
  action: string;
  steps: BrowserStepView[];
};

/** 旧任务袋 → 浏览器卡视图；canonical 行走同一函数。 */
export function browserCardModelFromTask(
  tool: CHAT.Task
): BrowserToolCardView {
  const steps = Array.isArray(tool.steps)
    ? tool.steps
        .filter(
          (step): step is { goal: string; status: string } =>
            Boolean(step) && typeof step.goal === "string"
        )
        .map((step) => ({
          goal: step.goal,
          status: typeof step.status === "string" ? step.status : "",
        }))
    : [];
  return {
    action: buildAction(tool).action,
    steps,
  };
}
