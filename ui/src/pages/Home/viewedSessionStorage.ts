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

/**
 * 刷新恢复必须与首帧同步。
 *
 * <p>ZCode 在模块加载阶段同步读取 pane 绑定会话，因此不会先渲染欢迎页再
 * 异步找回会话。这里只负责同一 renderer reload 的首次绑定；冷启动和
 * workspace-only 入口仍然进入新任务。</p>
 */
export function readInitialViewedSessionId(
  scope: string,
  restoreReason: "reload" | "cold_start"
): string | null {
  return restoreReason === "reload" ? readViewedSessionId(scope) : null;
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
