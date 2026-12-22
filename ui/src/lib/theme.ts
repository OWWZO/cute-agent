import { useSyncExternalStore } from "react";

export type ThemePreference = "system" | "light" | "dark";

const STORAGE_KEY = "cute:theme";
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

/** 同时翻 dark class（Tailwind/token）与 data-theme（OpenUI/github-markdown）。 */
export function applyTheme(pref: ThemePreference = preference) {
  if (typeof document === "undefined") return;
  const dark = resolveDark(pref);
  const root = document.documentElement;
  if (!root) return;
  const changed = root.classList.contains("dark") !== dark;
  // 切换帧禁用全部 transition：整屏同帧翻色，不出现按钮渐变、表面瞬切
  if (changed) root.dataset.themeSwitching = "true";
  root.classList.toggle("dark", dark);
  root.dataset.theme = dark ? "dark" : "light";
  root.style.colorScheme = dark ? "dark" : "light";
  if (changed) {
    const clear = () => { delete root.dataset.themeSwitching; };
    if (typeof requestAnimationFrame === "function") {
      requestAnimationFrame(() => requestAnimationFrame(clear));
    } else {
      setTimeout(clear, 0);
    }
  }
}

export function setThemePreference(next: ThemePreference) {
  preference = next;
  try {
    // 三态都显式落盘（含 system）：刷新后读到的就是用户选的那一态，
    // 不靠「键缺失 = 跟随系统」的隐含约定。
    window.localStorage.setItem(STORAGE_KEY, next);
  } catch { /* 隐私模式下仅本次会话生效 */ }
  applyTheme(next);
  listeners.forEach((fn) => fn());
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
export function initTheme() {
  applyTheme();
  if (!media && typeof window !== "undefined" && typeof window.matchMedia === "function") {
    media = window.matchMedia("(prefers-color-scheme: dark)");
    media.addEventListener("change", () => {
      if (preference === "system") applyTheme("system");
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
