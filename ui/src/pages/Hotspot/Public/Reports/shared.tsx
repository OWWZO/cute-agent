// Shared helpers for the AIHOT-replica pages owned by this slice (reports,
// topics, starred, agent, feedback, static pages). Adapted from AIHOT
// open-source frontend lib/format.ts + lib/motion.ts (MIT).
import type { ReactNode } from "react";
import { HotspotRingMark, useHotspotShell, type HotspotShell } from "../shell/context";
import { buttonClass } from "../shell/ui";

/**
 * useHotspotShell, but tolerant of rendering outside PublicLayout (unit tests
 * render ReportView/Feedback bare; the agent route also mounts standalone).
 * Falls back to the Chinese edition rooted at /hotspot.
 */
export function useShellSafe(): HotspotShell {
  try {
    // eslint-disable-next-line react-hooks/rules-of-hooks -- useContext always runs before the throw
    return useHotspotShell();
  } catch {
    return {
      english: false,
      base: "/hotspot",
      l: (zh) => zh,
      to: (path) => (path === "/" ? "/hotspot" : `/hotspot${path}`),
      localPath: "/",
      counterpart: () => "/hotspot/en",
    };
  }
}

/** True when rendered under PublicLayout's shell provider. */
export function useInsideShell(): boolean {
  try {
    // eslint-disable-next-line react-hooks/rules-of-hooks -- useContext always runs before the throw
    useHotspotShell();
    return true;
  } catch {
    return false;
  }
}

/** Kicker identical to shell/ui's, but safe outside the shell provider. */
export function PaperKicker({ children, className = "" }: { children: ReactNode; className?: string }) {
  const { english } = useShellSafe();
  return (
    <div
      className={`flex items-center gap-2.5 text-ui-caption font-semibold ${
        english ? "uppercase tracking-[0.08em]" : "tracking-[0.3em]"
      } text-action ${className}`}
    >
      <span className="h-[2px] w-6 rounded-full bg-action" aria-hidden="true" />
      {children}
    </div>
  );
}

export function LoadingState({ label }: { label?: string }) {
  const { l } = useShellSafe();
  return (
    <div className="flex items-center justify-center gap-2.5 py-16 text-ui-caption text-foreground-subtle" role="status">
      <HotspotRingMark className="size-5 animate-spin text-action [animation-duration:var(--loop-spin)]" />
      <span>{label ?? l("加载中…", "Loading…")}</span>
    </div>
  );
}

export function ErrorState({ message, onRetry }: { message: string; onRetry?: () => void }) {
  const { l } = useShellSafe();
  return (
    <div className="hs-card flex flex-col items-center gap-3 px-6 py-12 text-center">
      <p className="text-ui-base text-foreground">{message}</p>
      {onRetry && (
        <button type="button" onClick={onRetry} className={buttonClass("secondary", "sm")}>
          {l("重试", "Retry")}
        </button>
      )}
    </div>
  );
}

/** Smooth-scroll to an in-page anchor, honouring reduced motion (AIHOT jumpTo). */
export function jumpTo(id: string) {
  const el = document.getElementById(id);
  if (!el) return;
  const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  el.scrollIntoView({ behavior: reduced ? "auto" : "smooth", block: "start" });
  window.history.replaceState(null, "", `#${id}`);
}

/* ---------------- Beijing-time date helpers (AIHOT lib/format.ts) ---------------- */

const pad = (n: number) => String(n).padStart(2, "0");

/** Beijing calendar date (YYYY-MM-DD) of an instant or date string. */
export function beijingDate(value: string | number): string {
  const ms = typeof value === "number" ? value : Date.parse(value);
  if (!Number.isFinite(ms)) return typeof value === "string" ? value.slice(0, 10) : "";
  return new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(new Date(ms));
}

export function beijingTime(iso: string): string {
  const ms = Date.parse(iso);
  if (!Number.isFinite(ms)) return "";
  return new Intl.DateTimeFormat("en-GB", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }).format(new Date(ms));
}

export function todayBeijing(): string {
  return beijingDate(Date.now());
}

const WEEKDAYS_ZH = ["星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"];
const WEEKDAYS_EN = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const MONTHS_EN = [
  "January", "February", "March", "April", "May", "June",
  "July", "August", "September", "October", "November", "December",
];

function utcDay(date: string): Date {
  const [y, m, d] = date.split("-").map(Number);
  return new Date(Date.UTC(y ?? 1970, (m ?? 1) - 1, d ?? 1));
}

export function weekdayLong(date: string, english: boolean): string {
  const day = utcDay(date).getUTCDay();
  return english ? WEEKDAYS_EN[day]! : WEEKDAYS_ZH[day]!;
}

export function weekdayShort(date: string, english: boolean): string {
  return english ? WEEKDAYS_EN[utcDay(date).getUTCDay()]!.slice(0, 3) : weekdayLong(date, false).replace("星期", "周");
}

/** "9月28日" / "Sep 28"; carries the year when it is not the current Beijing year. */
export function monthDay(date: string, english: boolean, now: number = Date.now()): string {
  const [y, m, d] = date.split("-").map(Number);
  if (!y || !m || !d) return date;
  const sameYear = beijingDate(now).slice(0, 4) === String(y);
  if (english) return sameYear ? `${MONTHS_EN[m - 1]!.slice(0, 3)} ${d}` : `${MONTHS_EN[m - 1]!.slice(0, 3)} ${d}, ${y}`;
  return sameYear ? `${m}月${d}日` : `${y}年${m}月${d}日`;
}

export function longDateEn(date: string): string {
  const [y, m, d] = date.split("-").map(Number);
  if (!y || !m) return date;
  return d ? `${MONTHS_EN[m - 1]} ${d}, ${y}` : `${MONTHS_EN[m - 1]} ${y}`;
}

export function monthNameEn(key: string): string {
  const m = Number(key.slice(5, 7));
  return MONTHS_EN[m - 1] ?? key;
}

export function relativeTime(iso: string, english: boolean, now: number = Date.now()): string {
  const s = Math.max(0, Math.round((now - Date.parse(iso)) / 1000));
  if (!Number.isFinite(s)) return beijingDate(iso);
  if (s < 60) return english ? "just now" : "刚刚";
  const min = Math.round(s / 60);
  if (min < 60) return english ? `${min}m ago` : `${min} 分钟前`;
  const h = Math.round(min / 60);
  if (h < 24) return english ? `${h}h ago` : `${h} 小时前`;
  const d = Math.round(h / 24);
  if (d < 30) return english ? `${d}d ago` : `${d} 天前`;
  return monthDay(beijingDate(iso), english, now);
}

/** "2026-09-24 10:51" (Beijing). */
export function fullDateTime(iso: string): string {
  return `${beijingDate(iso)} ${beijingTime(iso)}`;
}

/** "9月24日 10:51" / "Sep 24, 10:51" (Beijing). */
export function monthDayTime(iso: string, english: boolean): string {
  const date = monthDay(beijingDate(iso), english);
  return english ? `${date}, ${beijingTime(iso)}` : `${date} ${beijingTime(iso)}`;
}

export function formatCount(n: number, english: boolean): string {
  return english ? n.toLocaleString("en-US") : String(n);
}

export { pad };
