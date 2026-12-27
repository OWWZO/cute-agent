// Adapted from AIHOT open-source frontend features/hot/* and lib/format.ts (MIT).
// Brand text stays AI热点; classes are scoped to the cute hotspot design system.
import { useEffect, useId, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import type { HotParticipant } from "@/services/hotspot/types";
import { useHotspotShell } from "../shell/context";
import { SourceAvatar } from "../shell/ui";

/* ---------------- Beijing date / count formatting (lib/format.ts) ---------------- */

const BEIJING = "Asia/Shanghai";

function beijingParts(date: Date): { y: number; m: number; d: number; hh: string; mm: string } {
  const parts = new Intl.DateTimeFormat("en-GB", {
    timeZone: BEIJING,
    year: "numeric",
    month: "numeric",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  }).formatToParts(date);
  const get = (type: string) => parts.find((p) => p.type === type)?.value ?? "";
  return {
    y: Number(get("year")),
    m: Number(get("month")),
    d: Number(get("day")),
    hh: get("hour"),
    mm: get("minute"),
  };
}

const MONTHS_EN = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** "9月28日" / "Nov 28" of a Beijing calendar date (YYYY-MM-DD) or ISO instant; another year carries its year. */
export function monthDay(value: string, english: boolean): string {
  let y: number;
  let m: number;
  let d: number;
  const dayMatch = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (dayMatch) {
    y = Number(dayMatch[1]);
    m = Number(dayMatch[2]);
    d = Number(dayMatch[3]);
  } else {
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) return "";
    ({ y, m, d } = beijingParts(date));
  }
  const thisYear = beijingParts(new Date()).y;
  if (english) return y === thisYear ? `${MONTHS_EN[m - 1]} ${d}` : `${MONTHS_EN[m - 1]} ${d}, ${y}`;
  return y === thisYear ? `${m}月${d}日` : `${y}年${m}月${d}日`;
}

/** Beijing "HH:MM" of an ISO instant. */
export function beijingTime(iso: string | null | undefined): string {
  if (!iso) return "";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "";
  const { hh, mm } = beijingParts(date);
  return `${hh}:${mm}`;
}

/** "9月24日 10:51" / "Sep 24, 10:51" (Beijing). */
export function monthDayTime(iso: string | null | undefined, english: boolean): string {
  if (!iso) return "";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "";
  return english ? `${monthDay(iso, true)}, ${beijingTime(iso)}` : `${monthDay(iso, false)} ${beijingTime(iso)}`;
}

/** "3 天前" / "3d ago" while under a month, else the Beijing date. */
export function relativeTime(iso: string, english: boolean): string {
  const s = Math.max(0, Math.round((Date.now() - Date.parse(iso)) / 1000));
  if (Number.isNaN(s)) return "";
  if (s < 60) return english ? "just now" : "刚刚";
  const m = Math.round(s / 60);
  if (m < 60) return english ? `${m}m ago` : `${m} 分钟前`;
  const h = Math.round(m / 60);
  if (h < 24) return english ? `${h}h ago` : `${h} 小时前`;
  const d = Math.round(h / 24);
  if (d < 30) return english ? `${d}d ago` : `${d} 天前`;
  const { y, m: mo, d: day } = beijingParts(new Date(iso));
  return `${y}-${String(mo).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
}

/** A count as the page's language writes it: 1240 in Chinese, 1,240 in English. */
export function formatCount(n: number, english: boolean): string {
  return english ? n.toLocaleString("en-US") : String(n);
}

/* ---------------- Monotone curve geometry (features/hot/curve.ts) ---------------- */

export type Pt = readonly [x: number, y: number];

/** Runs of consecutive observed values, as their indexes; an unobserved hour (null) ends a run. */
export function observedRuns(values: ReadonlyArray<number | null>): number[][] {
  const runs: number[][] = [];
  let run: number[] = [];
  values.forEach((v, i) => {
    if (v !== null) run.push(i);
    else if (run.length) {
      runs.push(run);
      run = [];
    }
  });
  if (run.length) runs.push(run);
  return runs;
}

const f = (n: number) => +n.toFixed(2);

/** Monotone cubic through the points (Fritsch–Carlson tangents). One point is a dot for a round cap. */
export function curvePath(pts: readonly Pt[]): string {
  const n = pts.length;
  if (n === 0) return "";
  if (n === 1) return `M${f(pts[0]![0])} ${f(pts[0]![1])}h0`;
  const slope: number[] = [];
  for (let i = 0; i < n - 1; i++) slope.push((pts[i + 1]![1] - pts[i]![1]) / (pts[i + 1]![0] - pts[i]![0] || 1));
  const tangent = pts.map((_, i) => {
    if (i === 0) return slope[0]!;
    if (i === n - 1) return slope[n - 2]!;
    const a = slope[i - 1]!;
    const b = slope[i]!;
    return a * b <= 0 ? 0 : (2 * a * b) / (a + b);
  });
  let d = `M${f(pts[0]![0])} ${f(pts[0]![1])}`;
  for (let i = 0; i < n - 1; i++) {
    const [x0, y0] = pts[i]!;
    const [x1, y1] = pts[i + 1]!;
    const h = (x1 - x0) / 3;
    d += `C${f(x0 + h)} ${f(y0 + tangent[i]! * h)} ${f(x1 - h)} ${f(y1 - tangent[i + 1]! * h)} ${f(x1)} ${f(y1)}`;
  }
  return d;
}

/** The curve closed down to the baseline, for the wash under it; nothing for a single point. */
export function areaPath(pts: readonly Pt[], base: number): string {
  if (pts.length < 2) return "";
  return `${curvePath(pts)}L${f(pts[pts.length - 1]![0])} ${f(base)}L${f(pts[0]![0])} ${f(base)}Z`;
}

/* ---------------- Sparkline (features/hot/Sparkline.tsx) ---------------- */

// The small 24-hour heat curve beside a hot-list entry, over a wash of its colour that fades to the
// baseline, ending in a dot for now. Hours without a comparable snapshot break the curve rather than
// being drawn as zero; with fewer than three observed hours nothing is drawn.
export function Sparkline({ values, className = "h-6 w-[88px]" }: { values: Array<number | null>; className?: string }) {
  const id = `spark${useId().replace(/[^\w-]/g, "")}`;
  const { l } = useHotspotShell();
  const W = 100;
  const H = 100;
  const seen = values.filter((v): v is number => v !== null);
  if (seen.length < 3) return <span className={`block ${className}`} aria-hidden="true" />;
  const max = Math.max(...seen) || 1;
  const x = (i: number) => (i / Math.max(1, values.length - 1)) * W;
  const y = (v: number) => (1 - v / max) * H;
  const runs = observedRuns(values).map((run) => run.map((i): Pt => [x(i), y(values[i]!)]));
  const end = runs[runs.length - 1]!.at(-1)!;
  const dot = `M${end[0]} ${end[1]}h0`;
  const gaps = seen.length < values.length;
  return (
    <svg
      viewBox={`0 0 ${W} ${H}`}
      preserveAspectRatio="none"
      className={`overflow-visible text-action ${className}`}
      role="img"
      aria-label={l(
        `近 24 小时热度走势${gaps ? "，部分时段不可比较" : ""}`,
        `Heat over the last 24 hours${gaps ? ", some hours not comparable" : ""}`
      )}
    >
      <defs>
        <linearGradient id={id} x1="0" x2="0" y1="0" y2="1">
          <stop offset="0" stopColor="currentColor" stopOpacity="0.2" />
          <stop offset="1" stopColor="currentColor" stopOpacity="0" />
        </linearGradient>
      </defs>
      {runs.map((pts) => (
        <path key={`a${pts[0]![0]}`} d={areaPath(pts, H)} fill={`url(#${id})`} />
      ))}
      {runs.map((pts) => (
        <path
          key={`l${pts[0]![0]}`}
          d={curvePath(pts)}
          fill="none"
          stroke="currentColor"
          strokeWidth="1.75"
          strokeLinejoin="round"
          strokeLinecap="round"
          vectorEffect="non-scaling-stroke"
        />
      ))}
      <path d={dot} stroke="currentColor" strokeOpacity="0.18" strokeWidth="11" strokeLinecap="round" vectorEffect="non-scaling-stroke" />
      <path d={dot} stroke="var(--surface)" strokeWidth="6.5" strokeLinecap="round" vectorEffect="non-scaling-stroke" />
      <path d={dot} stroke="currentColor" strokeWidth="4.5" strokeLinecap="round" vectorEffect="non-scaling-stroke" />
    </svg>
  );
}

/* ---------------- Delta (features/hot/Delta.tsx) ---------------- */

/** Change against six hours before the ranking: up in the hot tone, down quiet, new stories marked new. */
export function Delta({ trend, pct, className = "" }: { trend: string; pct: number | null; className?: string }) {
  const { l } = useHotspotShell();
  const base = `inline-flex h-[22px] shrink-0 items-center gap-0.5 rounded-full px-2 text-ui-xs font-normal tabular-nums ${className}`;
  if (trend === "unknown")
    return (
      <span
        className={`${base} bg-fill-2 text-foreground-subtle`}
        title={l("部分来源更新稍慢，暂不与 6 小时前对比", "Some sources are delayed, so the 6-hour change isn't shown right now")}
      >
        {l("暂不比较", "Not comparable")}
      </span>
    );
  if (trend === "new" || pct === null) return <span className={`${base} bg-action-soft text-action`}>{l("新上榜", "New")}</span>;
  if (trend === "flat")
    return (
      <span className={`${base} bg-fill-2 text-foreground-subtle`} title={l("较 6 小时前", "Compared with 6 hours ago")}>
        {l("持平", "Steady")}
      </span>
    );
  const up = trend === "up";
  return (
    <span className={`${base} ${up ? "bg-danger-soft text-danger" : "bg-fill-2 text-foreground-subtle"}`} title={l("较 6 小时前", "Compared with 6 hours ago")}>
      {up ? "↑" : "↓"} {Math.abs(Math.round(pct))}%
    </span>
  );
}

/* ---------------- Faces (features/hot/Faces.tsx) ---------------- */

// AIHOT caps the overlapping faces via HOT_FACE_LIMIT from its contracts package,
// which is not part of the copied web source; 5 matches the visible layout.
const HOT_FACE_LIMIT = 5;

/**
 * Who is talking about a hot story: overlapping faces of the editorial sources in the order the
 * server gives, then a count for everyone else. A tap or Enter opens the full name list.
 */
export function Faces({
  participants,
  total,
  size = 24,
  interactive = true,
}: {
  participants: HotParticipant[];
  total: number;
  size?: number;
  interactive?: boolean;
}) {
  const { l } = useHotspotShell();
  const shown = participants.filter((p) => p.kind === "editorial").slice(0, HOT_FACE_LIMIT);
  const rest = total - shown.length;
  const names = participants.map((p) => p.name).join(l("、", ", "));
  const faces = (
    <>
      {shown.map((p, i) => (
        <span key={p.sourceId ?? p.name} className={`rounded-full border-2 border-solid border-card ${i ? "-ml-1.5" : ""}`}>
          <SourceAvatar id={p.sourceId} name={p.name} iconUrl={p.iconUrl} size={size} />
        </span>
      ))}
      {rest > 0 && (
        <span
          className="-ml-1.5 inline-flex items-center justify-center rounded-full bg-surface-sunken px-1.5 text-ui-xs font-normal text-foreground-subtle border-2 border-solid border-card dark:bg-fill-2"
          style={{ height: size, minWidth: size }}
        >
          +{rest}
        </span>
      )}
    </>
  );
  if (!interactive || participants.length === 0) {
    return (
      <span className="relative z-10 flex shrink-0 items-center" title={names || undefined}>
        {faces}
      </span>
    );
  }
  return (
    <FacesButton participants={participants} total={total} names={names}>
      {faces}
    </FacesButton>
  );
}

function FacesButton({
  participants,
  total,
  names,
  children,
}: {
  participants: HotParticipant[];
  total: number;
  names: string;
  children: ReactNode;
}) {
  const { l, english } = useHotspotShell();
  const [at, setAt] = useState<{ top?: number; bottom?: number; left: number; below: boolean } | null>(null);
  const open = at !== null;
  const root = useRef<HTMLSpanElement>(null);
  const popup = useRef<HTMLSpanElement>(null);
  const id = useId();
  useEffect(() => {
    if (!open) return;
    const close = () => setAt(null);
    const onDown = (e: PointerEvent) => {
      if (!root.current?.contains(e.target as Node) && !popup.current?.contains(e.target as Node)) close();
    };
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && close();
    document.addEventListener("pointerdown", onDown);
    document.addEventListener("keydown", onKey);
    window.addEventListener("scroll", close, { passive: true });
    window.addEventListener("resize", close);
    return () => {
      document.removeEventListener("pointerdown", onDown);
      document.removeEventListener("keydown", onKey);
      window.removeEventListener("scroll", close);
      window.removeEventListener("resize", close);
    };
  }, [open ]);
  const listed = [...participants.filter((p) => p.kind === "editorial"), ...participants.filter((p) => p.kind !== "editorial")];
  const more = total - participants.length;
  return (
    <span ref={root} className="relative z-10 inline-flex shrink-0">
      <button
        type="button"
        title={names}
        aria-expanded={open}
        aria-controls={id}
        aria-label={l(
          `${total} 位参与者，查看名单`,
          `${formatCount(total, true)} ${total === 1 ? "participant" : "participants"}, show the list`
        )}
        onClick={(e) => {
          e.preventDefault();
          e.stopPropagation();
          if (open) return setAt(null);
          const r = e.currentTarget.getBoundingClientRect();
          const below = window.innerHeight - r.bottom > 240;
          setAt({
            ...(below ? { top: r.bottom + 6 } : { bottom: window.innerHeight - r.top + 6 }),
            left: Math.min(Math.max(8, r.left), document.documentElement.clientWidth - 248),
            below,
          });
        }}
        className="-m-1 flex items-center rounded-full p-1 outline-offset-2"
      >
        {children}
      </button>
      {at &&
        createPortal(
          <span
            ref={popup}
            id={id}
            role="dialog"
            aria-label={l("参与讨论的来源", "Sources in the discussion")}
            style={{ top: at.top, bottom: at.bottom, left: at.left }}
            className={`fx-pop anim-pop-in fixed z-50 max-h-[240px] w-[240px] overflow-y-auto rounded-sm border border-line bg-surface-raised p-3 text-ui-sm leading-relaxed text-foreground shadow-elevated ${
              at.below ? "origin-top-left" : "origin-bottom-left"
            }`}
          >
            <span className="block">{listed.map((p) => p.name).join(l("、", ", "))}</span>
            {more > 0 && (
              <span className="mt-2 block text-ui-xs text-foreground-subtle">
                {english ? `${formatCount(more, true)} more not listed` : `另有 ${more} 位未列出`}
              </span>
            )}
          </span>,
          // Portal inside the hotspot scope so its design tokens resolve.
          document.querySelector(".hotspot-scope") ?? document.body
        )}
    </span>
  );
}
