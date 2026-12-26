// Names, dates and grouping for daily/weekly/monthly reports.
// Adapted from AIHOT open-source frontend features/report/format.ts (MIT);
// brand copy uses AI热点, metric units follow the cute backend's metric keys.
import {
  beijingDate,
  beijingTime,
  longDateEn,
  monthDay,
  monthNameEn,
  pad,
  weekdayLong,
  weekdayShort,
} from "./shared";

export type ReportKind = "daily" | "weekly" | "monthly";
export const KINDS: readonly ReportKind[] = ["daily", "weekly", "monthly"];
export const KIND_PATH: Record<ReportKind, string> = {
  daily: "/daily",
  weekly: "/weekly",
  monthly: "/monthly",
};

export function kindName(kind: ReportKind, english: boolean): string {
  if (english) return { daily: "Daily", weekly: "Weekly", monthly: "Monthly" }[kind];
  return { daily: "日报", weekly: "周报", monthly: "月报" }[kind];
}

export function reportPath(kind: ReportKind, key: string): string {
  return `${KIND_PATH[kind]}/${key}`;
}

/* ---------------- ISO week helpers ---------------- */

/** Monday..Sunday (YYYY-MM-DD) of an ISO week key like 2026-W39. */
export function isoWeekRange(key: string): { start: string; end: string } {
  const year = Number(key.slice(0, 4));
  const week = Number(key.slice(6));
  // Jan 4 always falls in ISO week 1; back up to that week's Monday.
  const jan4 = Date.UTC(year, 0, 4);
  const jan4Day = (new Date(jan4).getUTCDay() + 6) % 7;
  const monday = jan4 - jan4Day * 86_400_000 + (week - 1) * 7 * 86_400_000;
  const fmt = (ms: number) => {
    const d = new Date(ms);
    return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())}`;
  };
  return { start: fmt(monday), end: fmt(monday + 6 * 86_400_000) };
}

export function isoWeeksInYear(year: number): number {
  // 28 December always falls in its year's last ISO week.
  const dec28 = Date.UTC(year, 11, 28);
  const day = (new Date(dec28).getUTCDay() + 6) % 7;
  const thursday = dec28 + (3 - day) * 86_400_000;
  const firstThursday = Date.UTC(new Date(thursday).getUTCFullYear(), 0, 4);
  const firstDay = (new Date(firstThursday).getUTCDay() + 6) % 7;
  const first = firstThursday + (3 - firstDay) * 86_400_000;
  return Math.round((thursday - first) / (7 * 86_400_000)) + 1;
}

/** "9月8日—14日" / "Sep 8–14" for a weekly key. */
export function reportDateLabel(kind: ReportKind, key: string, english: boolean): string {
  if (kind === "daily") return monthDay(key, english);
  if (kind === "monthly") {
    return english ? `${monthNameEn(key)} ${key.slice(0, 4)}` : `${key.slice(0, 4)} 年 ${Number(key.slice(5, 7))} 月`;
  }
  const { start, end } = isoWeekRange(key);
  if (english) {
    const s = monthDay(start, true);
    const e = start.slice(0, 7) === end.slice(0, 7) ? String(Number(end.slice(8, 10))) : monthDay(end, true);
    return `${s}–${e}`;
  }
  const s = `${Number(start.slice(5, 7))}月${Number(start.slice(8, 10))}日`;
  const e = start.slice(5, 7) === end.slice(5, 7) ? `${Number(end.slice(8, 10))}日` : `${Number(end.slice(5, 7))}月${Number(end.slice(8, 10))}日`;
  return `${s}—${e}`;
}

/* ---------------- Archive grouping ---------------- */

export interface ArchiveEntry {
  key: string;
  issueNumber: number;
  title?: string | null;
  count?: number;
}

export interface ArchiveGroup {
  id: string;
  label: string;
  entries: ArchiveEntry[];
}

/** Days grouped by month, weeks by their Monday's month, months by year. Newest first. */
export function archiveGroups(kind: ReportKind, index: ArchiveEntry[], english: boolean): ArchiveGroup[] {
  const groups: ArchiveGroup[] = [];
  for (const entry of index) {
    const id =
      kind === "weekly" ? isoWeekRange(entry.key).start.slice(0, 7) : entry.key.slice(0, kind === "daily" ? 7 : 4);
    const previous = groups.at(-1);
    if (previous?.id === id) previous.entries.push(entry);
    else {
      const label =
        kind === "monthly"
          ? english
            ? id
            : `${id} 年`
          : english
            ? longDateEn(id)
            : `${id.slice(0, 4)} 年 ${Number(id.slice(5))} 月`;
      groups.push({ id, label, entries: [entry] });
    }
  }
  return groups;
}

/** An issue's mark in the archive column: a large number over a small word. */
export function archiveMark(
  kind: ReportKind,
  key: string,
  english: boolean
): { big: string; small: string | null } {
  if (kind === "daily") return { big: key.slice(8, 10), small: weekdayShort(key, english) };
  if (kind === "weekly") {
    const { start } = isoWeekRange(key);
    return {
      big: key.slice(6),
      small: english ? monthDay(start, true) : `${Number(start.slice(5, 7))}.${Number(start.slice(8, 10))} 起`,
    };
  }
  return { big: key.slice(5, 7), small: null };
}

/** The phone's three newest issues, labelled from the same archive. */
export function recentIssues(
  kind: ReportKind,
  groups: ArchiveGroup[],
  today: string,
  english: boolean
): Array<{ key: string; label: string }> {
  const recent: Array<{ key: string; label: string }> = [];
  for (const group of groups) {
    for (const issue of group.entries) {
      const { key } = issue;
      let label: string;
      if (kind === "daily") label = key === today ? (english ? "Today" : "今天") : monthDay(key, english);
      else if (kind === "weekly") label = reportDateLabel("weekly", key, english);
      else label = english ? monthNameEn(key) : `${Number(key.slice(5, 7))} 月`;
      recent.push({ key, label });
      if (recent.length === 3) return recent;
    }
  }
  return recent;
}

/* ---------------- Masthead pieces ---------------- */

/** The masthead's date block: a large figure and two small lines beside it. */
export function dateMark(
  kind: ReportKind,
  key: string,
  english: boolean
): { figure: string; top: string; bottom: string } {
  if (kind === "daily") {
    return {
      figure: key.slice(8, 10),
      top: english ? longDateEn(key.slice(0, 7)) : `${key.slice(0, 4)} 年 ${Number(key.slice(5, 7))} 月`,
      bottom: weekdayLong(key, english),
    };
  }
  if (kind === "weekly") {
    const { start, end } = isoWeekRange(key);
    return {
      figure: key.slice(6),
      top: english ? `Week ${Number(key.slice(6))}, ${key.slice(0, 4)}` : `${key.slice(0, 4)} 年第 ${Number(key.slice(6))} 周`,
      bottom: english
        ? reportDateLabel("weekly", key, true)
        : `${start.slice(5).replace("-", ".")} — ${end.slice(5).replace("-", ".")}`,
    };
  }
  return {
    figure: key.slice(5, 7),
    top: english ? key.slice(0, 4) : `${key.slice(0, 4)} 年`,
    bottom: english ? monthNameEn(key) : `${Number(key.slice(5, 7))} 月`,
  };
}

/** The line above the nameplate. */
export function dateLine(kind: ReportKind, key: string, english: boolean): string {
  const m = dateMark(kind, key, english);
  if (kind === "daily") {
    return english ? `${m.bottom}, ${longDateEn(key)}` : `${m.top} ${Number(key.slice(8, 10))} 日 · ${m.bottom}`;
  }
  if (kind === "weekly") return `${m.top} · ${m.bottom}`;
  return english ? `${m.bottom} ${m.top}` : `${m.top} ${m.bottom}`;
}

/** "收录 12月7日 08:00 — 12月8日 08:00" for a daily's masthead. */
export function dailyWindowLabel(
  windowStart: string | null | undefined,
  windowEnd: string | null | undefined,
  english: boolean
): string | null {
  if (!windowStart || !windowEnd) return null;
  if (!Number.isFinite(Date.parse(windowStart)) || !Number.isFinite(Date.parse(windowEnd))) return null;
  const startDay = beijingDate(windowStart);
  const endDay = beijingDate(windowEnd);
  const startTime = beijingTime(windowStart);
  const endTime = beijingTime(windowEnd);
  return english
    ? `Covers ${monthDay(startDay, true)}, ${startTime} – ${monthDay(endDay, true)}, ${endTime} (GMT+8)`
    : `收录 ${monthDay(startDay, false)} ${startTime} — ${monthDay(endDay, false)} ${endTime}`;
}

export function editionLine(kind: ReportKind, english: boolean): string {
  if (english) {
    return { daily: "Published daily", weekly: "Published every Monday", monthly: "Published on the 1st of each month" }[kind];
  }
  return { daily: "每日出刊", weekly: "每周一出刊", monthly: "每月 1 日出刊" }[kind];
}

export function mottoLine(kind: ReportKind, english: boolean): string {
  if (english) {
    return { daily: "AI Hot · Daily briefing", weekly: "AI Hot · Weekly roundup", monthly: "AI Hot · Monthly review" }[kind];
  }
  return { daily: "AI热点 · 每日要闻", weekly: "AI热点 · 每周综述", monthly: "AI热点 · 每月盘点" }[kind];
}

export function imprintLine(kind: ReportKind, english: boolean): string {
  if (english) return "Compiled automatically from public reporting";
  return { daily: "根据公开报道自动整理", weekly: "根据公开报道自动汇总", monthly: "根据公开报道自动汇总" }[kind];
}

/** "这一天的 4 件大事" / "The day's 4 top stories" (front-page fallback headline). */
export function headline(kind: ReportKind, key: string, count: number, english: boolean): string {
  if (english) {
    const stories = `${count} top ${count === 1 ? "story" : "stories"}`;
    if (kind === "daily") return `The day's ${stories}`;
    if (kind === "weekly") return `The week's ${stories}`;
    return `${monthNameEn(key)}'s ${stories}`;
  }
  if (kind === "daily") return `这一天的 ${count} 件大事`;
  if (kind === "weekly") return `本周的 ${count} 件大事`;
  return `${Number(key.slice(5, 7))} 月的 ${count} 件大事`;
}

export function entriesUnit(count: number, english: boolean): string {
  return english ? (count === 1 ? "story" : "stories") : "件大事";
}

/** "09.16" / "Sep 16" for a story inside a week or month. */
export function shortDay(iso: string, english: boolean): string {
  return english ? monthDay(beijingDate(iso), true) : beijingDate(iso).slice(5).replace("-", ".");
}

/** The masthead's figures, in reading order; zero models are left out. */
const METRICS: Array<[key: string, zh: string, enOne: string, enMany: string]> = [
  ["totalEvents", "件大事", "top story", "top stories"],
  ["totalStories", "件大事", "top story", "top stories"],
  ["sourcesCount", "个信源", "source", "sources"],
  ["firstPartyEvents", "件一手报道", "official report", "official reports"],
  ["modelsReleased", "个新模型", "new model", "new models"],
  ["selectedCount", "条精选", "top pick", "top picks"],
  ["reportsCovered", "期", "issue", "issues"],
];

export function metricItems(
  metrics: Record<string, number>,
  english: boolean
): Array<{ value: number; unit: string }> {
  const seen = new Set<string>();
  const out: Array<{ value: number; unit: string }> = [];
  for (const [key, zh, enOne, enMany] of METRICS) {
    const value = metrics[key];
    if (typeof value !== "number" || seen.has(zh)) continue;
    if (key === "modelsReleased" && value <= 0) continue;
    seen.add(zh);
    out.push({ value, unit: english ? (value === 1 ? enOne : enMany) : zh });
  }
  return out;
}

/** "前一日 · 9月25日" / "上一期 · 9月8日—14日" neighbour labels. */
export function neighbourLabel(
  kind: ReportKind,
  key: string,
  direction: "prev" | "next",
  english: boolean
): string {
  if (kind === "daily") {
    return english
      ? `${direction === "prev" ? "Previous" : "Next"} · ${monthDay(key, true)}`
      : `${direction === "prev" ? "前一日" : "后一日"} · ${monthDay(key, false)}`;
  }
  const which = english ? (direction === "prev" ? "Previous" : "Next") : direction === "prev" ? "上一期" : "下一期";
  return kind === "weekly"
    ? `${which} · ${reportDateLabel("weekly", key, english)}`
    : `${which} · ${english ? monthNameEn(key) : `${Number(key.slice(5, 7))} 月`}`;
}

/* ---------------- Issue dot grid (masthead 报眼) ---------------- */

export interface PeriodCell {
  key: string | null;
  label: string;
  state: "current" | "issue" | "none" | "pad";
}

const CN = "零一二三四五六七八九十";
function cnNumber(n: number): string {
  if (n <= 10) return CN[n]!;
  if (n < 20) return `${CN[10]}${CN[n - 10]}`;
  return `${CN[Math.floor(n / 10)]}${CN[10]}${n % 10 ? CN[n % 10] : ""}`;
}

/**
 * The dot grid beside the date: days of this issue's month (Monday first),
 * weeks of its year, or months of its year.
 */
export function periodGrid(
  kind: ReportKind,
  key: string,
  index: ArchiveEntry[],
  current: number,
  english: boolean
): { title: string; note: string; columns: number; heads: string[] | null; cells: PeriodCell[] } {
  const numbers = new Map(index.map((e) => [e.key, e.issueNumber]));
  const cell = (k: string, name: string): PeriodCell => {
    const n = k === key ? current : numbers.get(k);
    return {
      key: k,
      label: n
        ? english
          ? `${name} · Issue ${n}`
          : `${name} · 第 ${n} 期`
        : english
          ? `${name} · No issue`
          : `${name} · 未出刊`,
      state: k === key ? "current" : n !== undefined ? "issue" : "none",
    };
  };
  const count = (cells: PeriodCell[]) => cells.filter((c) => c.state === "issue" || c.state === "current").length;
  const issuesNote = (cells: PeriodCell[], zhPrefix: string) =>
    english ? `${count(cells)} ${count(cells) === 1 ? "issue" : "issues"}` : `${zhPrefix} ${count(cells)} 期`;
  const year = key.slice(0, 4);
  if (kind === "daily") {
    const m = Number(key.slice(5, 7));
    const days = new Date(Date.UTC(Number(year), m, 0)).getUTCDate();
    const lead = (new Date(Date.UTC(Number(year), m - 1, 1)).getUTCDay() + 6) % 7;
    const cells: PeriodCell[] = [
      ...Array.from({ length: lead }, (): PeriodCell => ({ key: null, label: "", state: "pad" })),
      ...Array.from({ length: days }, (_, i) => {
        const day = `${key.slice(0, 7)}-${pad(i + 1)}`;
        return cell(day, monthDay(day, english));
      }),
    ];
    return {
      title: english ? monthNameEn(key).slice(0, 3) : `${cnNumber(m)}月`,
      note: issuesNote(cells, "本月"),
      columns: 7,
      heads: english ? ["M", "T", "W", "T", "F", "S", "S"] : ["一", "二", "三", "四", "五", "六", "日"],
      cells,
    };
  }
  if (kind === "weekly") {
    const weeks = isoWeeksInYear(Number(year));
    const cells = Array.from({ length: weeks }, (_, i) => {
      const k = `${year}-W${pad(i + 1)}`;
      return cell(k, english ? `Week ${i + 1} (${reportDateLabel("weekly", k, true)})` : `第 ${i + 1} 周（${reportDateLabel("weekly", k, false)}）`);
    });
    return { title: english ? year : `${year} 年`, note: issuesNote(cells, "全年"), columns: 13, heads: null, cells };
  }
  const cells = Array.from({ length: 12 }, (_, i) =>
    cell(`${year}-${pad(i + 1)}`, english ? monthNameEn(`${year}-${pad(i + 1)}`) : `${i + 1} 月`)
  );
  return { title: english ? year : `${year} 年`, note: issuesNote(cells, "全年"), columns: 6, heads: null, cells };
}
