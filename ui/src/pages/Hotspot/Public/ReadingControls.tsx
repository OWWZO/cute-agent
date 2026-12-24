import { useEffect, useState } from "react";
import { Monitor, Moon, Sun, Type } from "lucide-react";
import {
  useHotspotReadingStore,
  type HotspotFont,
  type HotspotTheme,
} from "./readingStore";

export function resolveHotspotTheme(
  theme: HotspotTheme,
  prefersDark: boolean
): "light" | "dark" {
  if (theme === "system") {
    return prefersDark ? "dark" : "light";
  }
  return theme;
}

export function useResolvedHotspotTheme(): "light" | "dark" {
  const theme = useHotspotReadingStore((state) => state.theme);
  const [prefersDark, setPrefersDark] = useState(false);
  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") {
      return;
    }
    const media = window.matchMedia("(prefers-color-scheme: dark)");
    const update = () => setPrefersDark(media.matches);
    update();
    media.addEventListener?.("change", update);
    return () => media.removeEventListener?.("change", update);
  }, []);
  return resolveHotspotTheme(theme, prefersDark);
}

const THEME_LABELS: Record<HotspotTheme, string> = {
  light: "浅色",
  dark: "深色",
  system: "跟随系统",
};

const FONT_LABELS: Record<HotspotFont, string> = {
  system: "系统默认",
  sans: "无衬线",
  serif: "衬线",
};

const THEME_ICONS = {
  light: Sun,
  dark: Moon,
  system: Monitor,
} as const;

export default function ReadingControls({ compact = false }: { compact?: boolean }) {
  const theme = useHotspotReadingStore((state) => state.theme);
  const font = useHotspotReadingStore((state) => state.font);
  const setTheme = useHotspotReadingStore((state) => state.setTheme);
  const setFont = useHotspotReadingStore((state) => state.setFont);
  const ThemeIcon = THEME_ICONS[theme];

  return (
    <div className="flex items-center gap-1.5">
      <label className="relative inline-flex items-center">
        <ThemeIcon
          className="pointer-events-none absolute left-2 size-3.5 text-foreground-subtle"
          aria-hidden="true"
        />
        <select
          aria-label="切换深浅色主题"
          value={theme}
          onChange={(event) => setTheme(event.target.value as HotspotTheme)}
          className="h-8 appearance-none rounded-full border border-card-border bg-surface pl-7 pr-2 text-ui-caption text-foreground-subtle outline-none hover:text-foreground focus-visible:ring-2 focus-visible:ring-action"
        >
          {Object.entries(THEME_LABELS).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </select>
      </label>
      {compact ? null : (
        <label className="relative inline-flex items-center">
          <Type
            className="pointer-events-none absolute left-2 size-3.5 text-foreground-subtle"
            aria-hidden="true"
          />
          <select
            aria-label="切换阅读字体"
            value={font}
            onChange={(event) => setFont(event.target.value as HotspotFont)}
            className="h-8 appearance-none rounded-full border border-card-border bg-surface pl-7 pr-2 text-ui-caption text-foreground-subtle outline-none hover:text-foreground focus-visible:ring-2 focus-visible:ring-action"
          >
            {Object.entries(FONT_LABELS).map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
        </label>
      )}
    </div>
  );
}
