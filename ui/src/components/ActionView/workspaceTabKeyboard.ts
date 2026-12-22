/**
 * 工作区 tab 条的键盘导航（WAI-ARIA tabs pattern）：
 * 左右方向键循环切换、Home/End 跳首尾；其余按键返回 null 不拦截。
 * 返回目标下标，调用方负责 select + 把焦点移到目标 tab（roving tabindex）。
 */
export function resolveWorkspaceTabKeyboardIndex(
  key: string,
  currentIndex: number,
  tabCount: number
): number | null {
  if (tabCount <= 0 || currentIndex < 0 || currentIndex >= tabCount) {
    return null;
  }
  switch (key) {
    case "ArrowRight":
      return (currentIndex + 1) % tabCount;
    case "ArrowLeft":
      return (currentIndex - 1 + tabCount) % tabCount;
    case "Home":
      return 0;
    case "End":
      return tabCount - 1;
    default:
      return null;
  }
}
