const VIEWED_SESSION_PREFIX = "cute.viewedSession.v1:";

function storageKey(scope: string) {
  return `${VIEWED_SESSION_PREFIX}${scope || "default"}`;
}

/**
 * “用户当前正在看的会话”与“哪个 run 需要断线续跑”是两本账。
 *
 * 这里只回答前者：只要用户打开过某个会话，就记住它；不做 RUNNING 过滤。
 * 空草稿不写入，避免刷新后从一个从未提交的会话恢复。
 */
export function readViewedSessionId(scope: string): string | null {
  if (typeof window === "undefined") {
    return null;
  }
  try {
    const value = window.sessionStorage.getItem(storageKey(scope))?.trim();
    return value || null;
  } catch {
    return null;
  }
}

export function writeViewedSessionId(scope: string, sessionId: string) {
  if (!sessionId || typeof window === "undefined") {
    return;
  }
  try {
    window.sessionStorage.setItem(storageKey(scope), sessionId);
  } catch {
    // 存储不可用时只影响刷新恢复，不影响当前会话。
  }
}

export function clearViewedSessionId(scope: string) {
  if (typeof window === "undefined") {
    return;
  }
  try {
    window.sessionStorage.removeItem(storageKey(scope));
  } catch {
    // 存储不可用时无需处理。
  }
}
