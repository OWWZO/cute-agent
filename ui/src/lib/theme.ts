import { useSyncExternalStore } from "react";

export type ThemePreference = "system" | "light" | "dark";

const STORAGE_KEY = "cute:theme";
/** 与 lib/motion.ts DURATION.theme / global.css --duration-theme 同值（250ms）。
 * 不 import motion.ts：那会把 motion/react 拉进主题模块的全部消费者。 */
const THEME_TRANSITION_MS = 250;
let themeSwitchTimer: ReturnType<typeof setTimeout> | null = null;
/** 快速连切代次：View Transition 更新回调可能延迟执行，
 * 旧回调不得把明暗翻回过期偏好，以最后一次切换为准。 */
let themeApplyGeneration = 0;
let activeViewTransition: { skipTransition?: () => void } | null = null;

function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}
const listeners = new Set<() => void>();
let preference: ThemePreference = readStored();
let media: MediaQueryList | null = null;

function readStored(): ThemePreference {
  try {
    const v = window.localStorage.getItem(STORAGE_KEY);
    return v === "light" || v === "dark" || v === "system" ? v : "system";
  } catch {
    return "system";
  }
}

export function resolveDark(pref: ThemePreference): boolean {
  if (pref === "dark") return true;
  if (pref === "light") return false;
  return typeof window !== "undefined" && typeof window.matchMedia === "function" && window.matchMedia("(prefers-color-scheme: dark)").matches;
}

/** 同时翻 dark class（Tailwind/token）、data-theme（自研组件）与
 * data-openui-theme（旧 OpenUI 组件）。
 * animate=true 且实际明暗变化时整屏 250ms 交叉过渡：优先 View
 * Transitions 快照（合成器播放），不支持时挂临时 data-theme-switching
 * 给全站颜色 transition 兜底。首屏 init 不动画，reduced-motion 瞬切。 */
export function applyTheme(
  pref: ThemePreference = preference,
  animate = false
) {
  if (typeof document === "undefined") return;
  const dark = resolveDark(pref);
  const root = document.documentElement;
  if (!root) return;
  const generation = ++themeApplyGeneration;
  const changed = root.classList.contains("dark") !== dark;
  const crossfade = changed && animate && !prefersReducedMotion();
  const flip = () => {
    if (generation !== themeApplyGeneration) return;
    root.classList.toggle("dark", dark);
    root.dataset.theme = dark ? "dark" : "light";
    root.dataset.openuiTheme = dark ? "dark" : "light";
    root.style.colorScheme = dark ? "dark" : "light";
  };
  // 新切换接管：跳过上一轮未完成的快照过渡，避免回调排队翻旧值。
  activeViewTransition?.skipTransition?.();
  activeViewTransition = null;
  if (crossfade) {
    const startViewTransition = (
      document as Document & {
        startViewTransition?: (callback: () => void) => { skipTransition?: () => void } | unknown;
      }
    ).startViewTransition;
    if (typeof startViewTransition === "function") {
      // View Transitions 快照交叉淡入（global.css 定 250ms）：合成器
      // 播放，不给全站 * 挂颜色 transition。旧路径在重页面每帧
      // style/paint 100-300ms（ego 实测 longtask 313ms 起），250ms
      // 过渡被长任务吃成单帧瞬切；快照路径与主线程忙闲无关。
      if (themeSwitchTimer) {
        clearTimeout(themeSwitchTimer);
        themeSwitchTimer = null;
        delete root.dataset.themeSwitching;
      }
      const transition = startViewTransition.call(document, flip);
      activeViewTransition =
        transition && typeof transition === "object" ? transition : null;
      return;
    }
    // 无 View Transitions 的浏览器走临时类全站过渡：先挂类并强制
    // 一次 style flush，让 transition-property 先进入 before-change
    // style，再翻色，避免挂类与翻色的整站 recalc 挤在同一长任务、
    // 过渡起点被推迟到时间线已走完。
    root.dataset.themeSwitching = "true";
    void root.offsetWidth;
  }
  flip();
  if (crossfade) {
    if (themeSwitchTimer) clearTimeout(themeSwitchTimer);
    themeSwitchTimer = setTimeout(() => {
      delete root.dataset.themeSwitching;
      themeSwitchTimer = null;
    }, THEME_TRANSITION_MS + 50);
  }
}

export function setThemePreference(next: ThemePreference) {
  preference = next;
  try {
    // 三态都显式落盘（含 system）：刷新后读到的就是用户选的那一态，
    // 不靠「键缺失 = 跟随系统」的隐含约定。
    window.localStorage.setItem(STORAGE_KEY, next);
  } catch { /* 隐私模式下仅本次会话生效 */ }
  applyTheme(next, true);
  listeners.forEach((fn) => fn());
  if (typeof window !== "undefined" && typeof window.dispatchEvent === "function") {
    window.dispatchEvent(new CustomEvent("cute:theme-change", { detail: next }));
  }
}

export function getThemePreference(): ThemePreference {
  return preference;
}

/**
 * 明暗直达切换：按**当前实际明暗**翻转，一次点击必有视觉变化。
 * 旧的 system → light → dark 循环在「跟随系统且系统为亮色」时，
 * 第一击落到 light（画面不变），要点两次才暗 —— 已废弃。
 * 回到跟随系统走三态菜单显式选，不藏在循环里。
 */
export function toggleThemePreference() {
  setThemePreference(resolveDark(preference) ? "light" : "dark");
}

/** 应用启动时调用：落主题 + 系统跟随监听。 */
if (typeof window !== "undefined" && typeof window.addEventListener === "function") {
  window.addEventListener("cute:theme-change", ((event: CustomEvent<ThemePreference>) => {
    if (event.detail && event.detail !== preference) {
      preference = event.detail;
      applyTheme(preference, false);
      listeners.forEach((fn) => fn());
    }
  }) as EventListener);
}

export function initTheme() {
  applyTheme();
  if (!media && typeof window !== "undefined" && typeof window.matchMedia === "function") {
    media = window.matchMedia("(prefers-color-scheme: dark)");
    media.addEventListener("change", () => {
      if (preference === "system") applyTheme("system", true);
    });
  }
}

export function useThemePreference(): ThemePreference {
  return useSyncExternalStore(
    (fn) => { listeners.add(fn); return () => listeners.delete(fn); },
    () => preference,
    () => "system" as ThemePreference
  );
}
