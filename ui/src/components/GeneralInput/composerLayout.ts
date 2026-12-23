/**
 * 欢迎页居中输入框 → 对话页底部输入框的 Shared Layout（FLIP）身份。
 *
 * 同一 sessionId 在两页拿到同一 layoutId，Motion 才能把两个 GeneralInput
 * 实例读作「同一个输入框沉到底部」；打开历史会话 / 新建会话时 sessionId
 * 不同，不会误飞。Chat 侧只在首发后的短窗口内挂 layoutId，窗口结束即
 * 摘掉，避免工作区拖拽、输入增高、任务条出现等日常布局变化被 layout
 * 弹簧追赶。审批期间 composer 本就不渲染（ChatView 的 hitlDockSlot
 * 替换逻辑），本模块不改变「审批期间不许发消息」的既有行为。
 */
export const COMPOSER_FLIP_WINDOW_MS = 800;

export function composerLayoutId(sessionId: string): string {
  return `composer-${sessionId}`;
}

/**
 * Chat 侧当前应挂的 layoutId：仅当首发会话与当前会话一致且未减弱
 * 动态时才返回，否则 undefined（不参与 shared layout）。
 */
export function resolveComposerFlipLayoutId(
  flipSessionId: string | null,
  currentSessionId: string,
  reduceMotion: boolean
): string | undefined {
  if (reduceMotion || !flipSessionId || flipSessionId !== currentSessionId) {
    return undefined;
  }
  return composerLayoutId(currentSessionId);
}
