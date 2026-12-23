/**
 * 输入框上方计划条的唯一模型。
 *
 * <p>两个来源：canonical HITL 行的 `PlanApprovalHitlCardModel`（待审批计划），
 * 以及 `sessionState.plan`（结构化执行计划）。不再扫描旧任务树。</p>
 */

import type { PlanApprovalHitlCardModel } from "@/conversation/render/hitlCardModel";

const PLAN_STEP_MARKS: Record<string, string> = {
  completed: "[x]",
  in_progress: "[~]",
};

export type ComposerPlanSource = "plan_approval" | "structured_plan";

export type ComposerPlanModel = {
  source: ComposerPlanSource;
  title: string;
  planContent: string;
  planFilePath?: string;
  approvalId?: string;
  status?: string;
  approved?: boolean;
  feedback?: string;
  /** 结构化步骤（可选） */
  steps?: string[];
  stepStatus?: string[];
};

export function isPlanApprovalApproved(
  status?: string,
  approved?: boolean
): boolean {
  const normalized = String(status || "").trim().toLowerCase();
  return (
    normalized === "approved" ||
    (normalized === "decided" && approved !== false)
  );
}

/** 待审批计划 → 计划条模型；已决策的审批不再回到底部。 */
export function composerPlanFromApproval(
  approval?: PlanApprovalHitlCardModel
): ComposerPlanModel | null {
  if (!approval || !approval.pending) {
    return null;
  }
  if (!approval.planContent.trim() && !approval.approvalId) {
    return null;
  }
  return {
    source: "plan_approval",
    title: "实现计划",
    planContent: approval.planContent,
    planFilePath: approval.planFilePath || undefined,
    approvalId: approval.approvalId || undefined,
    status: approval.status,
    approved: approval.approved,
    feedback: approval.feedback || undefined,
  };
}

export type StructuredPlan = {
  title?: string;
  steps?: string[];
  stages?: string[];
  stepStatus?: string[];
  status?: string;
};

/** 结构化执行计划 → 计划条模型。 */
export function composerPlanFromStructured(
  plan?: StructuredPlan
): ComposerPlanModel | null {
  if (!plan?.stages?.length && !plan?.steps?.length) {
    return null;
  }
  const steps = plan.steps?.length ? plan.steps : plan.stages || [];
  const lines = steps.map((step, index) => {
    const status = plan.stepStatus?.[index] || "not_started";
    const mark = PLAN_STEP_MARKS[status] ?? "[ ]";
    return `${mark} ${step}`;
  });
  return {
    source: "structured_plan",
    title: plan.title || "研究路线",
    planContent: lines.join("\n"),
    steps: plan.steps,
    stepStatus: plan.stepStatus,
  };
}

export function buildComposerPlanModel(params: {
  approval?: PlanApprovalHitlCardModel;
  structuredPlan?: StructuredPlan;
}): ComposerPlanModel | null {
  return (
    composerPlanFromApproval(params.approval) ??
    composerPlanFromStructured(params.structuredPlan)
  );
}

export type PlanContentSummary = {
  stepCount: number;
  fileCount: number;
  /** 前几步原文（已去掉列表标记），供审批条内嵌预览。 */
  previewSteps: string[];
  /** 全部步骤原文，展开时展示。 */
  steps: string[];
};

const PLAN_STEP_LINE =
  /^\s*(?:[-*+]\s+(?:\[[ xX~]\]\s*)?|\d+[.)、]\s+)(.+)$/;
const PLAN_FILE_PATH =
  /(?:[\w.-]+\/)+[\w.-]+\.[A-Za-z0-9]{1,10}\b/g;

/**
 * 从计划正文里提取审批摘要：只数真实写出的步骤行与文件路径，
 * 不编造步骤数。正文没有列表时 stepCount 为 0，调用方只展示已有信息。
 */
export function summarizePlanContent(
  planContent: string,
  planFilePath?: string
): PlanContentSummary {
  const steps: string[] = [];
  for (const line of (planContent || "").split(/\r?\n/)) {
    const match = PLAN_STEP_LINE.exec(line);
    const text = match?.[1]?.trim();
    if (text) {
      steps.push(text);
    }
  }
  const files = new Set<string>();
  for (const match of (planContent || "").matchAll(PLAN_FILE_PATH)) {
    files.add(match[0]);
  }
  if (planFilePath?.trim()) {
    files.add(planFilePath.trim());
  }
  return {
    stepCount: steps.length,
    fileCount: files.size,
    previewSteps: steps.slice(0, 3),
    steps,
  };
}
