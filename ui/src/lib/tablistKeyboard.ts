/**
 * tablist roving tabindex 的方向键导航（WAI-ARIA tabs pattern，自动激活）。
 *
 * 工作区标签与 Xlsx 工作表已有各自实现；能力库 / 工具分类 / 提问步骤
 * 这类横向 tablist 共用这里，避免每个 tablist 再写一套 Home/End/环绕。
 * 用法：选中 tab tabIndex=0、其余 -1，onKeyDown 里调 handleTablistKeyDown。
 */

export function nextTabIndex(params: {
  currentIndex: number;
  key: string;
  tabCount: number;
}): number | null {
  const { currentIndex, key, tabCount } = params;
  if (tabCount < 1 || currentIndex < 0 || currentIndex >= tabCount) {
    return null;
  }
  switch (key) {
    case "ArrowRight":
    case "ArrowDown":
      return (currentIndex + 1) % tabCount;
    case "ArrowLeft":
    case "ArrowUp":
      return (currentIndex - 1 + tabCount) % tabCount;
    case "Home":
      return 0;
    case "End":
      return tabCount - 1;
    default:
      return null;
  }
}

/**
 * 处理一次 tab 上的按键：命中导航键时选中并聚焦目标 tab，返回 true；
 * 其余按键（Enter/Space 等）不拦截，交给按钮原生行为。
 */
export function handleTablistKeyDown(
  event: {
    key: string;
    preventDefault: () => void;
    currentTarget: HTMLElement;
  },
  params: {
    currentIndex: number;
    tabCount: number;
    onSelect: (index: number) => void;
  }
): boolean {
  const next = nextTabIndex({
    currentIndex: params.currentIndex,
    key: event.key,
    tabCount: params.tabCount,
  });
  if (next === null) return false;
  event.preventDefault();
  params.onSelect(next);
  const tabs =
    event.currentTarget
      .closest('[role="tablist"]')
      ?.querySelectorAll<HTMLElement>('[role="tab"]') ?? [];
  tabs[next]?.focus();
  return true;
}
