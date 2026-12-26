// Hotspot shell context: language/base path for the AIHOT-replica public site.
import { createContext, useContext, useMemo, type ReactNode } from "react";
import { useLocation } from "react-router-dom";
import { ROUTES } from "@/router/routes";

export interface HotspotShell {
  english: boolean;
  base: string;
  l: (zh: string, en: string) => string;
  /** Path inside the hotspot site ("/all") -> full router path with language prefix. */
  to: (path: string) => string;
  /** Current path stripped to site-local form ("/all", "/" for home). */
  localPath: string;
  counterpart: () => string;
}

const Ctx = createContext<HotspotShell | null>(null);

export function useHotspotShell(): HotspotShell {
  const ctx = useContext(Ctx);
  if (ctx) return ctx;
  // Standalone render (tests, embedded cards): derive from the address bar.
  const pathname = typeof window !== "undefined" ? window.location.pathname : "/hotspot";
  const english = pathname === ROUTES.HOTSPOT_EN || pathname.startsWith(`${ROUTES.HOTSPOT_EN}/`);
  const base = english ? ROUTES.HOTSPOT_EN : ROUTES.HOTSPOT;
  const localPath = pathname.replace(/^\/hotspot(\/en)?/, "") || "/";
  const cacheKey = `${base}|${localPath}`;
  if (fallbackCache?.key === cacheKey) return fallbackCache.value;
  const value: HotspotShell = {
    english,
    base,
    l: (zh, en) => (english ? en : zh),
    to: (path) => (path === "/" ? base : `${base}${path}`),
    localPath,
    counterpart: () =>
      `${english ? ROUTES.HOTSPOT : ROUTES.HOTSPOT_EN}${localPath === "/" ? "" : localPath}`,
  };
  fallbackCache = { key: cacheKey, value };
  return value;
}

let fallbackCache: { key: string; value: HotspotShell } | null = null;

export function HotspotShellProvider({ children }: { children: ReactNode }) {
  const location = useLocation();
  const english =
    location.pathname === ROUTES.HOTSPOT_EN ||
    location.pathname.startsWith(`${ROUTES.HOTSPOT_EN}/`);
  const base = english ? ROUTES.HOTSPOT_EN : ROUTES.HOTSPOT;
  const localPath = location.pathname.replace(/^\/hotspot(\/en)?/, "") || "/";
  const value = useMemo<HotspotShell>(
    () => ({
      english,
      base,
      l: (zh, en) => (english ? en : zh),
      to: (path) => (path === "/" ? base : `${base}${path}`),
      localPath,
      counterpart: () =>
        `${english ? ROUTES.HOTSPOT : ROUTES.HOTSPOT_EN}${localPath === "/" ? "" : localPath}${location.search}${location.hash}`,
    }),
    [english, base, localPath, location.search, location.hash]
  );
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

/** Ring mark + wordmark, sized like AIHOT's sidebar logo (brand text stays AI热点). */
export function HotspotWordmark({ size = 26 }: { size?: number }) {
  const { l } = useHotspotShell();
  return (
    <span className="inline-flex items-center gap-2" style={{ fontSize: size }}>
      <svg
        width={size}
        height={size}
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth={2.2}
        aria-hidden="true"
        className="shrink-0 text-accent"
      >
        <circle cx="12" cy="12" r="8.5" />
        <circle cx="12" cy="12" r="2.6" fill="currentColor" stroke="none" />
      </svg>
      <span className="font-semibold leading-none tracking-[-0.01em] text-ink">
        {l("AI热点", "AI Hot")}
      </span>
    </span>
  );
}

export function HotspotRingMark({ className = "size-7" }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={2.2}
      aria-hidden="true"
      className={className}
    >
      <circle cx="12" cy="12" r="8.5" />
      <circle cx="12" cy="12" r="2.6" fill="currentColor" stroke="none" />
    </svg>
  );
}
