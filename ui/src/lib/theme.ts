import { useSyncExternalStore } from "react";

export type ThemePreference = "system" | "light" | "dark";

const STORAGE_KEY = "cute:theme";
const listeners = new Set<() => void>();
let preference: ThemePreference = readStored();
let media: MediaQueryList | null = null;

function readStored(): ThemePreference {
  try {
    const v = window.localStorage.getItem(STORAGE_KEY);
    return v === "light" || v === "dark" ? v : "system";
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
  root.classList.toggle("dark", dark);
  root.dataset.theme = dark ? "dark" : "light";
  root.style.colorScheme = dark ? "dark" : "light";
}

export function setThemePreference(next: ThemePreference) {
  preference = next;
  try {
    if (next === "system") window.localStorage.removeItem(STORAGE_KEY);
    else window.localStorage.setItem(STORAGE_KEY, next);
  } catch { /* 隐私模式下仅本次会话生效 */ }
  applyTheme(next);
  listeners.forEach((fn) => fn());
}

export function cycleThemePreference() {
  setThemePreference(
    preference === "system" ? "light" : preference === "light" ? "dark" : "system"
  );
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
