/**
 * 欢迎页居中输入框 → 对话页底部输入框的 Shared Layout（FLIP）身份。
 *
 * 同一 sessionId 在两页拿到同一 layoutId，Motion 才能把两个 GeneralInput
 * 实例读作「同一个输入框沉到底部」；打开历史会话 / 新建会话时 sessionId
 * 不同，不会误飞。两侧都只动画位置（layout="position"），尺寸差异
 * 不做 morph 拉伸。Chat 侧只在首发后的短窗口内挂 layoutId，窗口由
 * onLayoutAnimationComplete 结束（定时器只作动画未触发时的兜底），
 * 摘掉后避免工作区拖拽、输入增高、任务条出现等日常布局变化被
 * layout 弹簧追赶。欢迎侧同样只在首发窗口内武装：该会话的 FLIP
 * 完成过一次后不再挂 layoutId，回到欢迎页不误飞。审批期间 composer
 * 本就不渲染（ChatView 的 hitlDockSlot 替换逻辑），本模块不改变
 * 「审批期间不许发消息」的既有行为。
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

/**
 * 欢迎侧当前应挂的 layoutId：仅首发窗口内武装——当前会话还没完成
 * 过首发 FLIP 时才返回；完成过（completedFlipSessionId 命中）或
 * 减弱动态时返回 undefined，欢迎输入框不参与 shared layout。
 * 首发前必须先武装，Motion 才能在退场时拿到位置快照交给 Chat 侧。
 */
export function resolveWelcomeComposerFlipLayoutId(
  currentSessionId: string,
  completedFlipSessionId: string | null,
  reduceMotion: boolean
): string | undefined {
  if (
    reduceMotion ||
    !currentSessionId ||
    completedFlipSessionId === currentSessionId
  ) {
    return undefined;
  }
  return composerLayoutId(currentSessionId);
}
