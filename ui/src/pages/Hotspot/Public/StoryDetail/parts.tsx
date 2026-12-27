// Adapted from AIHOT open-source frontend features/story/HeatChart.tsx (MIT).
// Brand text stays AI热点; classes are scoped to the cute hotspot design system.
import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from "react";
import type { StoryDetail } from "@/services/hotspot/types";
import { useHotspotShell } from "../shell/context";
import { PillTabs } from "../shell/ui";
import { areaPath, beijingTime, curvePath, formatCount, monthDay, monthDayTime, type Pt } from "../Hot/parts";

export type HeatPoint = StoryDetail["heat"][number];

const HOUR = 3600 * 1000;
const BEIJING_OFFSET_MS = 8 * HOUR;

/** True once `value` has changed from its first render (a swap to fade in, not the entrance). */
export function useSwapped<T>(value: T): boolean {
  const first = useRef(value);
  const [swapped, setSwapped] = useState(false);
  useEffect(() => {
    if (value !== first.current) setSwapped(true);
  }, [value]);
  return swapped;
}

function niceStep(max: number): number {
  const raw = max / 4;
  const pow = 10 ** Math.floor(Math.log10(raw || 1));
  return ([1, 2, 2.5, 5, 10].map((m) => m * pow).find((s) => s >= raw) ?? raw) || 1;
}

const RANGES = [
  { hours: 24, zh: "24 小时", en: "24 hours" },
  { hours: 72, zh: "3 天", en: "3 days" },
  { hours: 168, zh: "7 天", en: "7 days" },
] as const;

/** The points of the last `hours` before the latest one. */
function inRange(points: HeatPoint[], hours: number): HeatPoint[] {
  if (!points.length) return [];
  const end = Date.parse(points[points.length - 1]!.hour);
  return points.filter((p) => Date.parse(p.hour) >= end - hours * HOUR);
}

/** Only ranges that show a different set of points (a young story fills one range at most). */
function distinctRanges(points: HeatPoint[]) {
  const seen = new Set<string>();
  return RANGES.filter((r) => {
    const shown = inRange(points, r.hours);
    const key = `${shown.length}:${shown[0]?.hour ?? ""}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

/**
 * Time labels on whole Beijing hours: the finest step that leaves at most six; midnight reads as
 * the date. Beyond four, a phone shows every other one (`wide`: only from hs-sm up).
 */
function timeTicks(t0: number, t1: number, english: boolean): Array<{ t: number; label: string; wide: boolean }> {
  const span = (t1 - t0) / HOUR;
  const step = ([1, 2, 3, 6, 12, 24, 48].find((s) => span / s <= 6) ?? 72) * HOUR;
  const out: Array<{ t: number; label: string; wide: boolean }> = [];
  for (let t = Math.ceil((t0 + BEIJING_OFFSET_MS) / step) * step - BEIJING_OFFSET_MS; t <= t1; t += step) {
    const iso = new Date(t).toISOString();
    const time = beijingTime(iso);
    out.push({
      t,
      label: time === "00:00" ? monthDay(iso, english) : time,
      wide: Math.round((t + BEIJING_OFFSET_MS) / step) % 2 === 1,
    });
  }
  if (out.length <= 4) for (const tick of out) tick.wide = false;
  return out;
}

function Stat({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="min-w-0">
      <dt className="text-ui-caption text-foreground-subtle">{label}</dt>
      <dd className="mt-1.5 flex flex-wrap items-baseline gap-x-1.5 gap-y-0.5">{children}</dd>
    </div>
  );
}

/**
 * Hourly heat of one story over its comparable range. Hours that were not fully observed leave a
 * gap instead of being drawn as zero; with fewer than three observed hours there is no chart.
 */
export function HeatChart({ points: all }: { points: HeatPoint[] }) {
  const { l, english } = useHotspotShell();
  const wash = `heat${useId().replace(/[^\w-]/g, "")}`;
  const [active, setActive] = useState<number | null>(null);
  const ranges = useMemo(() => distinctRanges(all), [all]);
  const [hours, setHours] = useState<number>(168);
  const range = ranges.find((r) => r.hours === hours) ?? ranges[ranges.length - 1];
  const switched = useSwapped(range?.hours ?? null);
  const points = useMemo(() => inRange(all, range?.hours ?? 168), [all, range]);
  const [entrance, setEntrance] = useState(true);
  useEffect(() => {
    const timer = window.setTimeout(() => setEntrance(false), 1000);
    return () => window.clearTimeout(timer);
  }, []);

  const series = useMemo(() => {
    if (points.length === 0) return [];
    const byHour = new Map(points.map((p) => [Date.parse(p.hour), p]));
    const start = Date.parse(points[0]!.hour);
    const end = Date.parse(points[points.length - 1]!.hour);
    const out: Array<{ t: number; p: HeatPoint | null }> = [];
    for (let t = start; t <= end; t += HOUR) out.push({ t, p: byHour.get(t) ?? null });
    return out;
  }, [points]);

  const geometry = useMemo(() => {
    const seen = series.filter((s) => s.p);
    if (seen.length < 3) return null;
    const last = seen[seen.length - 1]!;
    const peak = seen.reduce((a, b) => (b.p!.heat > a.p!.heat ? b : a));
    const dayAgo = series.find((s) => s.t === last.t - 24 * HOUR)?.p;
    const change = dayAgo && dayAgo.heat > 0 ? Math.round(((last.p!.heat - dayAgo.heat) / dayAgo.heat) * 100) : null;
    const step = niceStep(peak.p!.heat);
    const top = Math.max(step, Math.ceil(peak.p!.heat / step) * step);
    const ticks = Array.from({ length: Math.round(top / step) + 1 }, (_, i) => i * step);
    const t0 = series[0]!.t;
    const t1 = series[series.length - 1]!.t;
    const span = Math.max(HOUR, t1 - t0);
    const x = (t: number) => ((t - t0) / span) * 100;
    const y = (v: number) => (1 - v / top) * 100;
    const runs: Pt[][] = [];
    let run: Pt[] = [];
    for (const s of series) {
      if (s.p) run.push([x(s.t), y(s.p.heat)]);
      else if (run.length) {
        runs.push(run);
        run = [];
      }
    }
    if (run.length) runs.push(run);
    const line = runs.map(curvePath).join("");
    const area = runs.map((r) => areaPath(r, 100)).join("");
    return { seen, last, peak, change, ticks, x, y, line, area, labels: timeTicks(t0, t1, english) };
  }, [series, english]);

  if (!geometry) {
    return (
      <p className="rounded-md bg-surface-sunken px-4 py-8 text-center text-ui-caption text-foreground-subtle">
        {l("数据还在积累中，暂时画不出趋势。", "Not enough data yet to draw a trend.")}
      </p>
    );
  }
  const { seen, last, peak, change, ticks, x, y, line, area, labels } = geometry;
  const cur = active !== null ? seen[active] : null;
  const pick = (clientX: number, rect: DOMRect) => {
    const px = ((clientX - rect.left) / rect.width) * 100;
    let best = 0;
    seen.forEach((s, i) => {
      if (Math.abs(x(s.t) - px) < Math.abs(x(seen[best]!.t) - px)) best = i;
    });
    setActive(best);
  };
  const at = (s: { t: number; p: HeatPoint | null }) => ({ left: `${x(s.t)}%`, top: `${y(s.p!.heat)}%` });

  return (
    <div>
      <div className="flex flex-col-reverse gap-4 hs-sm:flex-row hs-sm:items-start hs-sm:justify-between">
        <dl className="grid grid-cols-3 gap-x-5 hs-sm:flex hs-sm:gap-x-10">
          <Stat label={l("当前热度", "Now")}>
            <span className="mono text-display-sm font-semibold leading-none  text-foreground">
              {formatCount(Math.round(last.p!.heat), english)}
            </span>
          </Stat>
          <Stat label={l("最高热度", "Peak")}>
            <span className="mono text-display-sm font-semibold leading-none  text-foreground">
              {formatCount(Math.round(peak.p!.heat), english)}
            </span>
            <span className="num text-ui-caption text-foreground-subtle">{monthDayTime(new Date(peak.t).toISOString(), english)}</span>
          </Stat>
          <Stat label={l("近 24 小时变化", "24-hour change")}>
            <span
              className={`mono text-display-sm font-semibold leading-none  ${
                change === null ? "text-foreground-subtle" : change > 0 ? "text-danger" : "text-foreground"
              }`}
            >
              {change === null ? "–" : `${change > 0 ? "+" : ""}${change}%`}
            </span>
          </Stat>
        </dl>
        {ranges.length > 1 && (
          <PillTabs
            size="xs"
            layoutId="heat-range"
            label={l("时间范围", "Time range")}
            active={String(range!.hours)}
            onSelect={(key) => {
              setActive(null);
              setHours(Number(key));
            }}
            items={ranges.map((r) => ({ key: String(r.hours), label: l(r.zh, r.en) }))}
            className="self-start"
          />
        )}
      </div>

      <div className="relative mt-6 h-[176px] pl-9 hs-sm:h-[216px] hs-lg:h-[236px]">
        {ticks.map((v) => (
          <span
            key={v}
            className="num absolute left-0 w-7 -translate-y-1/2 text-right text-ui-xs leading-none text-foreground-subtle"
            style={{ top: `${y(v)}%` }}
            aria-hidden="true"
          >
            {formatCount(v, english)}
          </span>
        ))}
        <div
          className="relative size-full touch-pan-y select-none rounded-xs outline-offset-4"
          role="img"
          aria-label={l(
            `热度走势：当前热度 ${Math.round(last.p!.heat)}，最高热度 ${Math.round(peak.p!.heat)}`,
            `Heat over time: now ${formatCount(Math.round(last.p!.heat), true)}, peak ${formatCount(Math.round(peak.p!.heat), true)}`
          )}
          tabIndex={0}
          onKeyDown={(e) => {
            if (e.key === "ArrowRight") setActive((a) => Math.min(seen.length - 1, a === null ? seen.length - 1 : a + 1));
            else if (e.key === "ArrowLeft") setActive((a) => Math.max(0, a === null ? seen.length - 1 : a - 1));
            else if (e.key === "Escape") setActive(null);
            else return;
            e.preventDefault();
          }}
          onPointerMove={(e) => pick(e.clientX, e.currentTarget.getBoundingClientRect())}
          onPointerDown={(e) => pick(e.clientX, e.currentTarget.getBoundingClientRect())}
          onPointerLeave={(e) => e.pointerType === "mouse" && setActive(null)}
          onBlur={() => setActive(null)}
        >
          <svg viewBox="0 0 100 100" preserveAspectRatio="none" className="absolute inset-0 size-full overflow-visible" aria-hidden="true">
            {ticks.map((v) => (
              <line
                key={v}
                x1="0"
                x2="100"
                y1={y(v)}
                y2={y(v)}
                stroke={v === 0 ? "var(--line-strong)" : "var(--line-soft)"}
                vectorEffect="non-scaling-stroke"
              />
            ))}
          </svg>
          <svg
            key={range!.hours}
            viewBox="0 0 100 100"
            preserveAspectRatio="none"
            className={`absolute inset-0 size-full overflow-visible text-action ${switched ? "anim-fade-in" : entrance ? "anim-reveal" : ""}`}
            aria-hidden="true"
          >
            <defs>
              <linearGradient id={wash} x1="0" x2="0" y1="0" y2="1">
                <stop offset="0" stopColor="currentColor" stopOpacity="0.2" />
                <stop offset="1" stopColor="currentColor" stopOpacity="0" />
              </linearGradient>
            </defs>
            <path d={area} fill={`url(#${wash})`} />
            <path
              d={line}
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              strokeLinejoin="round"
              strokeLinecap="round"
              vectorEffect="non-scaling-stroke"
            />
          </svg>
          {cur && (
            <>
              <span className="anim-fade-in pointer-events-none absolute inset-y-0 w-px -translate-x-1/2 bg-line-strong" style={{ left: `${x(cur.t)}%` }} />
              <span className="anim-fade-in pointer-events-none absolute size-2.5 -translate-x-1/2 -translate-y-1/2 rounded-full bg-action border-2 border-solid border-card" style={at(cur)} />
            </>
          )}
          <span className={`pointer-events-none absolute -translate-x-1/2 -translate-y-1/2 transition-opacity ${cur ? "opacity-0" : ""}`} style={at(last)}>
            <span className={`grid size-5 place-items-center rounded-full bg-action-soft ${entrance ? "anim-fade-in" : ""}`} style={entrance ? { animationDelay: "var(--duration-panel)" } : undefined}>
              <span className="size-2.5 rounded-full bg-action border-2 border-solid border-card" />
            </span>
          </span>
          {cur && (
            <div
              className="anim-fade-in pointer-events-none absolute top-0 z-10 whitespace-nowrap rounded-sm border border-line bg-surface-raised px-2.5 py-1.5 text-ui-caption shadow-elevated"
              style={x(cur.t) > 55 ? { right: `calc(${100 - x(cur.t)}% + 10px)` } : { left: `calc(${x(cur.t)}% + 10px)` }}
            >
              <div className="num text-foreground-subtle">{monthDayTime(new Date(cur.t).toISOString(), english)}</div>
              <div className="text-foreground">
                {l("热度 ", "Heat ")}
                <b className="num font-semibold text-foreground">
                  {english
                    ? cur.p!.heat.toLocaleString("en-US", { minimumFractionDigits: 1, maximumFractionDigits: 1 })
                    : cur.p!.heat.toFixed(1)}
                </b>
                <span className="mx-1 text-foreground-subtle">·</span>
                <span className="num">{formatCount(cur.p!.participants, english)}</span>
                {l(" 位参与者", cur.p!.participants === 1 ? " participant" : " participants")}
              </div>
            </div>
          )}
        </div>
      </div>
      <div className="relative ml-9 mt-2.5 h-4" aria-hidden="true">
        {labels.map(({ t, label, wide }) => {
          const left = x(t);
          return (
            <span
              key={t}
              className={`num absolute whitespace-nowrap text-ui-xs leading-none text-foreground-subtle ${
                left < 6 ? "" : left > 94 ? "-translate-x-full" : "-translate-x-1/2"
              } ${wide ? "hs-max-sm:hidden" : ""}`}
              style={{ left: `${left}%` }}
            >
              {label}
            </span>
          );
        })}
      </div>
      <p className="mt-4 text-ui-caption leading-relaxed text-foreground-subtle">
        {l(
          "曲线仅统计同一批持续追踪的来源，数值可能与实时总热度不同。",
          "This chart only tracks a consistent set of sources, so its numbers may differ from the live total heat."
        )}
      </p>
    </div>
  );
}
