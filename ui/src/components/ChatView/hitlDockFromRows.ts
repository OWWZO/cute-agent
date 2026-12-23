/**
 * HITL Dock ← canonical 会话行。
 *
 * <p>dock 是否还在等用户，只由行自己说明；不再读旧任务树。历史任务树里一条
 * 旧的 pending 卡会在本轮已经回答后把输入框重新顶掉，或者行已经收口、dock
 * 却还是空态。</p>
 */

import { TASK_STATUS } from "@/components/Dialogue/taskStatus";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import {
  toHitlCardModel,
  type AskUserHitlCardModel,
  type DesktopHitlCardModel,
  type HitlCardModel,
  type PlanApprovalHitlCardModel,
} from "@/conversation/render/hitlCardModel";

/** HITL Dock 槽位：pending Question / Approval 互斥替换 Composer。 */
export type HitlDockSlot = "ask" | "approval" | "desktop" | "composer";

export type HitlDockFromRows = {
  slot: HitlDockSlot;
  /** 行里出现过的全部 HITL 卡片，按发生顺序；供计划条复用同一份事实。 */
  models: HitlCardModel[];
  /** 全部仍在等待用户的 HITL（按发生顺序），dock 头计数/切换用。 */
  pendingModels: HitlCardModel[];
  desktopModel?: DesktopHitlCardModel;
  askModel?: AskUserHitlCardModel;
  approvalModel?: PlanApprovalHitlCardModel;
};

function collectHitlModels(turns: TurnRenderUnit[]): HitlCardModel[] {
  const byIdentity = new Map<string, HitlCardModel>();
  for (const turn of turns || []) {
    for (const row of turn.rows || []) {
      if (row.kind !== "hitl") continue;
      const model = toHitlCardModel(row);
      byIdentity.delete(model.identity);
      byIdentity.set(model.identity, model);
    }
  }
  return [...byIdentity.values()];
}

/**
 * Dock 决策槽：desktop > ask > approval > composer，与 kimi ChatDock 顺序一致。
 */
export function resolveHitlDockFromRows(
  turns: TurnRenderUnit[],
  /**
   * 服务端 state.pendingInteractions 的 rowId 索引。传入时以它为准：
   * 不在集合里的行即使行状态还是 WAITING_INPUT，也不能再顶掉输入框。
   */
  pendingRowIds?: ReadonlySet<string>
): HitlDockFromRows {
  const models = collectHitlModels(turns);
  let desktopModel: DesktopHitlCardModel | undefined;
  let askModel: AskUserHitlCardModel | undefined;
  let approvalModel: PlanApprovalHitlCardModel | undefined;

  for (let index = models.length - 1; index >= 0; index -= 1) {
    const model = models[index];
    const statePending = pendingRowIds
      ? pendingRowIds.has(model.rowId)
      : undefined;
    const pending = statePending === undefined ? model.pending : statePending;
    if (!pending) continue;
    const effective =
      statePending === true && !model.pending
        ? {
            ...model,
            pending: true,
            settled: false,
            status: TASK_STATUS.pending,
          }
        : model;
    models[index] = effective;
    if (effective.kind === "desktop_control") {
      desktopModel ??= effective;
    } else if (effective.kind === "ask_user") {
      askModel ??= effective;
    } else {
      approvalModel ??= effective;
    }
  }

  const pendingModels = models.filter((model) => {
    const statePending = pendingRowIds
      ? pendingRowIds.has(model.rowId)
      : undefined;
    return statePending === undefined ? model.pending : statePending;
  });

  const slot: HitlDockSlot = desktopModel
    ? "desktop"
    : askModel
      ? "ask"
      : approvalModel
        ? "approval"
        : "composer";

  return {
    slot,
    models,
    pendingModels,
    desktopModel,
    askModel,
    approvalModel,
  };
}
