import { Moon, Sun } from "lucide-react";
import { useThemePreference } from "@/lib/theme";
import { useHotspotReadingStore } from "./readingStore";

export function resolveHotspotTheme(
  theme: "light" | "dark" | "system",
  prefersDark: boolean
): "light" | "dark" {
  if (theme === "system") return prefersDark ? "dark" : "light";
  return theme;
}

export function useResolvedHotspotTheme(): "light" | "dark" {
  const pref = useThemePreference();
  if (pref === "dark") return "dark";
  if (pref === "light") return "light";
  return typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-color-scheme: dark)").matches
    ? "dark"
    : "light";
}

export function ThemeModeSwitch() {
  const dark = useResolvedHotspotTheme() === "dark";
  const setTheme = useHotspotReadingStore((state) => state.setTheme);
  return (
    <button
      type="button"
      onClick={() => setTheme(dark ? "light" : "dark")}
      aria-label={dark ? "切换到浅色" : "切换到深色"}
      className="inline-flex h-8 items-center gap-1.5 rounded-full bg-card px-2.5 text-ui-xs text-foreground-subtle shadow-xs transition-colors hover:text-foreground"
    >
      {dark ? <Moon size={12} /> : <Sun size={12} />}
      {dark ? "深色" : "浅色"}
    </button>
  );
}

export default function ReadingControls() {
  return <ThemeModeSwitch />;
}
