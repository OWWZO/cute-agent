/**
 * HITL（AskUserQuestion / PlanApproval / DesktopControl）刷新恢复时的续跑意图判定。
 *
 * 后端把 ANSWERED / RESUMING / RESUME_PENDING 三种持久化状态统一压扁成客户端
 * `answered` / `decided`，原始状态放在 `persistenceStatus`。只看压扁后的值会把
 * 「续跑正在飞」（RESUMING）误判成「还没续跑」而重复 POST resume，撞后端 409
 * （`AgentConcurrentRunException: 续跑已在进行中`），409 还会经 `applyGuardError`
 * 把当前 chat 改成 FAILED 并覆盖 conclusion。
 */

/** submit＝确实需要补发 resume；observe＝续跑在飞，只挂观察；none＝已终态，什么都不做 */
export type HITLResumeIntent = "submit" | "observe" | "none";

export function resolveHitlResumeIntent(
  persistenceStatus?: string
): HITLResumeIntent {
  const status = String(persistenceStatus || "").toUpperCase();
  // 空＝老数据/答案已落库但续跑未发出，两种情况都只能补发。
  if (!status || status === "RESUME_PENDING") {
    return "submit";
  }
  if (status === "RESUMING") {
    return "observe";
  }
  return "none";
}

/**
 * 页内派发去重窗口：快速切会话 / StrictMode 双调用会在毫秒级重复派发同一个
 * resumeRequestId。窗口不宜过长，避免某次派发失败后连刷新都无法重试。
 */
const RESUME_DISPATCH_TTL_MS = 15_000;

const dispatchedAt = new Map<string, number>();

/** 返回 true 表示本次可以派发（已登记占位）。key 为空时不做去重。 */
export function claimHitlResumeDispatch(key: string): boolean {
  if (!key) {
    return true;
  }
  const now = Date.now();
  // 顺手清掉过期项，避免去重表随 resume 次数无限增长。
  for (const [entryKey, at] of dispatchedAt) {
    if (now - at >= RESUME_DISPATCH_TTL_MS) {
      dispatchedAt.delete(entryKey);
    }
  }
  const at = dispatchedAt.get(key);
  if (typeof at === "number" && now - at < RESUME_DISPATCH_TTL_MS) {
    return false;
  }
  dispatchedAt.set(key, now);
  return true;
}

/** 供单测清理去重表 */
export function resetHitlResumeDispatch(key?: string): void {
  if (key) {
    dispatchedAt.delete(key);
    return;
  }
  dispatchedAt.clear();
}

/** 下一帧派发并去重，确保 ChatView 已挂上 resume 事件监听。 */
export function scheduleHitlResumeDispatch<T extends { resumeRequestId: string }>(
  prefix: string,
  items: readonly T[],
  dispatch: (item: T) => void
): void {
  if (!items.length) {
    return;
  }
  window.setTimeout(() => {
    for (const item of items) {
      if (!claimHitlResumeDispatch(`${prefix}::${item.resumeRequestId}`)) {
        continue;
      }
      dispatch(item);
    }
  }, 0);
}

