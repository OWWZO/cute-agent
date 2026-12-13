/**
 * 新 run 的本地占位轮判断。
 *
 * <p>占位文本只认本次提交快照，不能从 canonical 的上一轮 query 推导；
 * 一旦投影已经带出同一 requestId 或同一句运行中提示词，占位轮立即退场。</p>
 */

export function resolvePendingTurnQuery(
  pendingSubmitQuery: string,
  activeChatQuery?: string
): string {
  return String(pendingSubmitQuery || activeChatQuery || "").trim();
}

export type PendingTurnGate = {
  mainRowsMode: boolean;
  loading: boolean;
  requestId: string;
  query: string;
  turnIds: readonly string[];
  lastTurnStatus?: string;
  lastTurnText?: string;
  isContinuation: boolean;
};

export function shouldShowPendingTurn(gate: PendingTurnGate): boolean {
  if (!gate.mainRowsMode || !gate.loading || !gate.query) {
    return false;
  }
  if (gate.isContinuation) {
    return false;
  }
  if (gate.requestId && gate.turnIds.includes(gate.requestId)) {
    return false;
  }
  return !(
    gate.lastTurnStatus === "RUNNING" && gate.lastTurnText === gate.query
  );
}
