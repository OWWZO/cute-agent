// Adapted from AIHOT open-source frontend (MIT): routes/item.tsx helpers, features/item/
// {ItemChrome,ReaderTools,StoryFollowups}.tsx, features/feed/{parts,ReadingGroup}.tsx and
// components/ui/{Menu,MentionText,OutlineSheet,TopicLinks}.tsx. Brand stays AI热点.
import { Fragment, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type {
  GroupInfo,
  GroupReport,
  SiteItemDetail,
  StoryFollowupsResponse,
  StoryRef,
} from "@/services/hotspot/types";
import { useHotspotShell } from "../shell/context";
import {
  IconArrowUpRight,
  IconBookmark,
  IconChevronDown,
  IconChevronRight,
  IconExternal,
  IconList,
  IconShare,
} from "../shell/icons";
import { MoreLink, RailSection, Sheet, showHotspotToast, useContainedScroll } from "../shell/ui";
import { useHotspotReadingStore } from "../readingStore";

type L = (zh: string, en: string) => string;

/* ---------------- formatting helpers (lib/format.ts) ---------------- */

function beijingParts(iso: string): { date: string; time: string } | null {
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return null;
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  }).formatToParts(parsed);
  const get = (type: string) => parts.find((p) => p.type === type)?.value ?? "";
  return {
    date: `${get("year")}-${get("month")}-${get("day")}`,
    time: `${get("hour")}:${get("minute")}`,
  };
}

export function beijingDate(iso: string | null | undefined): string {
  if (!iso) return "";
  return beijingParts(iso)?.date ?? "";
}

export function beijingTime(iso: string | null | undefined): string {
  if (!iso) return "";
  return beijingParts(iso)?.time ?? "";
}

export function fullDateTime(iso: string | null | undefined): string {
  if (!iso) return "";
  const parts = beijingParts(iso);
  return parts ? `${parts.date} ${parts.time}` : "";
}

const MONTHS_EN = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** "9月28日" / "Sep 28" of a calendar date (YYYY-MM-DD); another year than Beijing's today carries it. */
export function monthDayLabel(day: string, english: boolean): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day);
  if (!match) return day;
  const [, year, month, date] = match;
  const thisYear = beijingDate(new Date().toISOString()).slice(0, 4);
  if (english) {
    const base = `${MONTHS_EN[Number(month) - 1]} ${Number(date)}`;
    return year === thisYear ? base : `${base}, ${year}`;
  }
  const base = `${Number(month)}月${Number(date)}日`;
  return year === thisYear ? base : `${year}年${base}`;
}

/** "9月24日 10:51" / "Sep 24, 10:51" (Beijing), for lists that span days. */
export function monthDayTime(iso: string | null | undefined, english: boolean): string {
  if (!iso) return "";
  const parts = beijingParts(iso);
  if (!parts) return "";
  const date = monthDayLabel(parts.date, english);
  return english ? `${date}, ${parts.time}` : `${date} ${parts.time}`;
}

/** "3 天前" / "3d ago" while that is under a month, else null. */
export function timeAgo(iso: string, l: L, now = Date.now()): string | null {
  const parsed = Date.parse(iso);
  if (Number.isNaN(parsed)) return null;
  const s = Math.max(0, Math.round((now - parsed) / 1000));
  if (s < 60) return l("刚刚", "just now");
  const m = Math.round(s / 60);
  if (m < 60) return l(`${m} 分钟前`, `${m}m ago`);
  const h = Math.round(m / 60);
  if (h < 24) return l(`${h} 小时前`, `${h}h ago`);
  const d = Math.round(h / 24);
  return d < 30 ? l(`${d} 天前`, `${d}d ago`) : null;
}

export function relativeTime(iso: string | null | undefined, l: L): string {
  if (!iso) return "";
  return timeAgo(iso, l) ?? beijingDate(iso);
}

export function hostOf(url: string | null | undefined): string {
  if (!url) return "";
  try {
    return new URL(url).hostname.replace(/^www\./, "");
  } catch {
    return "";
  }
}

/** The byline, unless the source's name already says it. */
export function bylineOf(author: string | null, source: string): string | null {
  const key = (s: string) => s.toLowerCase().replace(/[\s\p{P}]/gu, "");
  const a = author ? key(author) : "";
  const s = key(source);
  return a && !s.includes(a) && !a.includes(s) ? author : null;
}

/** "12月22日 AI日报 · 头条" / "AI Daily, Dec 22 · Lead story" — never the bare daily key. */
export function dailyName(daily: NonNullable<SiteItemDetail["daily"]>, l: L): string {
  const dated = /^\d{4}-\d{2}-\d{2}$/.test(daily.key);
  if (!dated) return l(`AI日报${daily.lead ? " · 头条" : ""}`, `AI Daily${daily.lead ? " · Lead story" : ""}`);
  return l(
    `${monthDayLabel(daily.key, false)} AI日报${daily.lead ? " · 头条" : ""}`,
    `AI Daily, ${monthDayLabel(daily.key, true)}${daily.lead ? " · Lead story" : ""}`
  );
}

/* ---------------- clipboard / share (lib/clipboard.ts, ItemChrome) ---------------- */

export async function copyText(text: string): Promise<void> {
  if (navigator.clipboard?.writeText) {
    await navigator.clipboard.writeText(text);
    return;
  }
  const area = document.createElement("textarea");
  area.value = text;
  area.style.position = "fixed";
  area.style.opacity = "0";
  document.body.appendChild(area);
  area.select();
  try {
    if (!document.execCommand("copy")) throw new Error("copy failed");
  } finally {
    area.remove();
  }
}

/** Touch screens with a system share sheet share through it; elsewhere sharing is copying the link. */
export function sharesBySheet(): boolean {
  return (
    typeof navigator !== "undefined" &&
    !!navigator.share &&
    typeof matchMedia === "function" &&
    matchMedia("(pointer: coarse)").matches
  );
}

/** WeChat's in-app browser cannot save downloads: there the Markdown is copied instead. */
export function inWeChat(): boolean {
  return typeof navigator !== "undefined" && /MicroMessenger/i.test(navigator.userAgent);
}

export async function shareOrCopy(title: string, url: string, l: L): Promise<void> {
  if (sharesBySheet()) {
    try {
      await navigator.share({ title, url });
      return;
    } catch (e) {
      if (e instanceof DOMException && e.name === "AbortError") return;
    }
  }
  try {
    await copyText(`${title}\n${url}`);
    showHotspotToast(l("链接已复制", "Link copied"));
  } catch {
    showHotspotToast(l("复制失败", "Couldn't copy"));
  }
}

/* ---------------- anchor jumps (lib/motion.ts, simplified) ---------------- */

export function scrollToAnchor(id: string) {
  const target = document.getElementById(id);
  if (!target) return;
  const reduced = matchMedia("(prefers-reduced-motion: reduce)").matches;
  target.scrollIntoView({ behavior: reduced ? "auto" : "smooth", block: "start" });
  history.replaceState(history.state, "", `${location.pathname}${location.search}#${id}`);
}

export function jumpTo(
  e: { button: number; metaKey: boolean; ctrlKey: boolean; shiftKey: boolean; altKey: boolean; preventDefault: () => void },
  id: string
) {
  if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
  if (!document.getElementById(id)) return;
  e.preventDefault();
  scrollToAnchor(id);
}

/* ---------------- X post narrowing ----------------
 * SiteItemDetail omits `x` in the cute types, so the runtime payload is narrowed defensively:
 * only string/boolean/array fields of the expected shape are read, everything else is ignored
 * and the page falls back to the plain article presentation. */

export interface XMedia {
  kind: string;
  url: string;
  poster: string | null;
  srcSet: string | null;
  fullUrl: string | null;
  width: number | null;
  height: number | null;
  alt: string | null;
}

export interface XQuoted {
  authorName: string | null;
  handle: string | null;
  html: string | null;
  translationHtml: string | null;
  text: string | null;
  translation: string | null;
  url: string | null;
}

export interface XPost {
  authorName: string;
  handle: string | null;
  avatarUrl: string | null;
  article: boolean;
  media: XMedia[];
  quoted: XQuoted | null;
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function asString(value: unknown): string | null {
  return typeof value === "string" && value.trim() ? value : null;
}

function asNumber(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

export function parseXPost(item: SiteItemDetail): XPost | null {
  if (item.channel !== "x") return null;
  const raw = asRecord((item as SiteItemDetail & { x?: unknown }).x);
  if (!raw) return null;
  const authorName = asString(raw.authorName) ?? asString(raw.author) ?? asString(raw.name);
  const handle = asString(raw.handle) ?? asString(raw.username);
  if (!authorName && !handle) return null;
  const media: XMedia[] = [];
  if (Array.isArray(raw.media)) {
    for (const entry of raw.media) {
      const m = asRecord(entry);
      const url = m && (asString(m.url) ?? asString(m.poster));
      if (!m || !url) continue;
      media.push({
        kind: asString(m.kind) ?? asString(m.type) ?? "image",
        url,
        poster: asString(m.poster),
        srcSet: asString(m.srcSet),
        fullUrl: asString(m.fullUrl),
        width: asNumber(m.width),
        height: asNumber(m.height),
        alt: asString(m.alt),
      });
    }
  }
  let quoted: XQuoted | null = null;
  const q = asRecord(raw.quoted);
  if (q) {
    quoted = {
      authorName: asString(q.authorName) ?? asString(q.author) ?? asString(q.name),
      handle: asString(q.handle) ?? asString(q.username),
      html: asString(q.html),
      translationHtml: asString(q.translationHtml),
      text: asString(q.text),
      translation: asString(q.translation),
      url: asString(q.url),
    };
    if (!quoted.html && !quoted.translationHtml && !quoted.text && !quoted.translation) quoted = null;
  }
  return {
    authorName: authorName ?? `@${handle}`,
    handle,
    avatarUrl: asString(raw.avatarUrl),
    article: Boolean(raw.article),
    media,
    quoted,
  };
}

/* ---------------- mentions (contracts/mentions, narrowed) ----------------
 * `mentions` is Array<Record<string, unknown>> in the cute types; accept the plausible field
 * spellings and only link when both a label and a safe target are present. Bare URLs in the
 * summary are linked short, as the original's addressRuns does. */

export type MentionRun = string | { text: string; href: string };

function mentionTarget(record: Record<string, unknown>, to: (path: string) => string): string | null {
  const slug = asString(record.slug) ?? asString(record.topicSlug) ?? asString(record.topic);
  if (slug) return to(`/topics/${encodeURIComponent(slug)}`);
  const href = asString(record.href) ?? asString(record.url) ?? asString(record.to) ?? asString(record.path);
  if (!href) return null;
  if (/^https?:\/\//.test(href)) return href;
  if (href.startsWith("/") && !href.startsWith("//")) {
    return to(href.replace(/^\/hotspot(\/en)?(?=\/|$)/, "") || "/");
  }
  return null;
}

export function linkMentions(
  text: string | null | undefined,
  mentions: Array<Record<string, unknown>>,
  to: (path: string) => string
): MentionRun[] {
  if (!text) return [];
  const links = mentions
    .flatMap((record) => {
      const label =
        asString(record.text) ?? asString(record.name) ?? asString(record.label) ?? asString(record.term);
      const href = label ? mentionTarget(record, to) : null;
      return label && href ? [{ label, href }] : [];
    })
    .sort((a, b) => b.label.length - a.label.length);
  let runs: MentionRun[] = [text];
  for (const { label, href } of links) {
    const next: MentionRun[] = [];
    let linked = false;
    for (const run of runs) {
      if (linked || typeof run !== "string" || !run.includes(label)) {
        next.push(run);
        continue;
      }
      const at = run.indexOf(label);
      if (at > 0) next.push(run.slice(0, at));
      next.push({ text: label, href });
      const rest = run.slice(at + label.length);
      if (rest) next.push(rest);
      linked = true;
    }
    runs = next;
  }
  // Bare web addresses become short links to themselves.
  const withUrls: MentionRun[] = [];
  for (const run of runs) {
    if (typeof run !== "string") {
      withUrls.push(run);
      continue;
    }
    const parts = run.split(/(https?:\/\/[^\s<>"'）】]+)/g);
    for (const part of parts) {
      if (!part) continue;
      if (/^https?:\/\//.test(part)) {
        withUrls.push({ text: part.replace(/^https?:\/\/(www\.)?/, ""), href: part });
      } else {
        withUrls.push(part);
      }
    }
  }
  return withUrls;
}

/** A text with its links drawn as links in a sentence (MentionText). */
export function MentionText({ runs }: { runs: MentionRun[] }) {
  return (
    <>
      {runs.map((run, i) =>
        typeof run === "string" ? (
          run
        ) : /^https?:\/\//.test(run.href) ? (
          <a key={i} href={run.href} target="_blank" rel="noopener noreferrer nofollow" className="text-action hover:underline">
            {run.text.split(/(?=[./?#&][\p{L}\p{N}])/u).map((part, index) => (
              <Fragment key={index}>
                {index > 0 && <wbr />}
                {part}
              </Fragment>
            ))}
          </a>
        ) : (
          <Link key={i} to={run.href} className="text-action hover:underline">
            {run.text}
          </Link>
        )
      )}
    </>
  );
}

export function TopicLinks({ topics }: { topics: Array<{ slug: string; name: string }> }) {
  const { to } = useHotspotShell();
  return (
    <>
      {topics.map((topic) => (
        <Link key={topic.slug} to={to(`/topics/${encodeURIComponent(topic.slug)}`)} className="chip">
          {topic.name}
        </Link>
      ))}
    </>
  );
}

/* ---------------- reading progress (ItemChrome) ---------------- */

/** A 2px accent line across the top that follows long bodies. */
export function ReadingProgress() {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    let frame = 0;
    const update = () => {
      frame = 0;
      const max = document.documentElement.scrollHeight - window.innerHeight;
      if (ref.current) {
        ref.current.style.transform = `scaleX(${max > 0 ? Math.min(1, Math.max(0, window.scrollY / max)) : 0})`;
      }
    };
    const schedule = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener("scroll", schedule, { passive: true });
    window.addEventListener("resize", schedule);
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener("scroll", schedule);
      window.removeEventListener("resize", schedule);
    };
  }, []);
  return (
    <div
      ref={ref}
      aria-hidden="true"
      className="fixed inset-x-0 top-0 z-50 h-[2px] origin-left bg-action"
      style={{ transform: "scaleX(0)" }}
    />
  );
}

/* ---------------- star / favourite (feed/parts useStar + StarButton) ---------------- */

export function useStar(item: Pick<SiteItemDetail, "id" | "title" | "source">) {
  const on = useHotspotReadingStore((s) => s.favorites.some((f) => f.id === item.id));
  const toggleFavorite = useHotspotReadingStore((s) => s.toggleFavorite);
  const [pulse, setPulse] = useState(0);
  const toggle = () => {
    if (!on) setPulse((p) => p + 1);
    toggleFavorite({ id: item.id, title: item.title, sourceName: item.source.name });
  };
  return { on, toggle, pulse };
}

/** Bookmark toggle kept in this browser (收藏): 26px, or sized by `className`. */
export function StarButton({
  item,
  className = "size-[26px]",
}: {
  item: Pick<SiteItemDetail, "id" | "title" | "source">;
  className?: string;
}) {
  const { on, toggle, pulse } = useStar(item);
  const { l } = useHotspotShell();
  const label = on ? l("取消收藏", "Remove from Saved") : l("收藏", "Save");
  return (
    <button
      type="button"
      aria-pressed={on}
      aria-label={label}
      title={label}
      onClick={(e) => {
        e.preventDefault();
        e.stopPropagation();
        toggle();
      }}
      className={`relative z-10 inline-flex shrink-0 items-center justify-center rounded-sm hs-press ${
        on ? "text-action" : "text-foreground-subtle hover:bg-surface-sunken hover:text-foreground"
      } ${className}`}
    >
      <span key={pulse} className={`flex ${pulse ? "anim-bump" : ""}`}>
        <IconBookmark size={16} filled={on} />
      </span>
    </button>
  );
}

/* ---------------- more-actions menu (components/ui/Menu.tsx) ----------------
 * The panel stays mounted while closed (hidden + inert) so its links remain in the DOM. */

export function MoreMenu({ label, trigger, children }: { label: string; trigger: ReactNode; children: (close: () => void) => ReactNode }) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const firstFocus = useRef<"first" | "last">("first");
  const close = () => {
    setOpen(false);
    triggerRef.current?.focus();
  };
  useEffect(() => {
    if (!open) return;
    const items = menuRef.current?.querySelectorAll<HTMLElement>('[role="menuitem"]');
    (firstFocus.current === "last" ? items?.[items.length - 1] : items?.[0])?.focus();
    const onDown = (e: PointerEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        setOpen(false);
        triggerRef.current?.focus();
      }
    };
    document.addEventListener("pointerdown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("pointerdown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [open ]);
  return (
    <div ref={ref} className="relative">
      <button
        ref={triggerRef}
        type="button"
        aria-label={label}
        title={label}
        aria-haspopup="menu"
        aria-expanded={open}
        onClick={() => {
          firstFocus.current = "first";
          setOpen(!open);
        }}
        onKeyDown={(e) => {
          if (e.key !== "ArrowDown" && e.key !== "ArrowUp") return;
          e.preventDefault();
          firstFocus.current = e.key === "ArrowUp" ? "last" : "first";
          setOpen(true);
          if (open) {
            const items = menuRef.current?.querySelectorAll<HTMLElement>('[role="menuitem"]');
            (e.key === "ArrowUp" ? items?.[items.length - 1] : items?.[0])?.focus();
          }
        }}
        className={`inline-flex size-8 items-center justify-center rounded-sm transition-colors hs-touch:size-11 ${
          open ? "bg-surface-sunken text-foreground" : "text-foreground-subtle hover:bg-surface-sunken hover:text-foreground"
        }`}
      >
        {trigger}
      </button>
      <div inert={!open} aria-hidden={!open || undefined} className={open ? undefined : "hidden"}>
        <div
          ref={menuRef}
          role="menu"
          aria-label={label}
          onKeyDown={(e) => {
            if (e.key === "Tab") {
              setOpen(false);
              return;
            }
            if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(e.key)) return;
            e.preventDefault();
            const items = Array.from(e.currentTarget.querySelectorAll<HTMLElement>('[role="menuitem"]'));
            const current = items.indexOf(document.activeElement as HTMLElement);
            const next =
              e.key === "Home"
                ? 0
                : e.key === "End"
                  ? items.length - 1
                  : (current + (e.key === "ArrowDown" ? 1 : -1) + items.length) % items.length;
            items[next]?.focus();
          }}
          className="absolute right-0 top-[calc(100%+8px)] z-50 min-w-[168px] origin-top-right overflow-hidden rounded-md border border-line bg-surface-raised py-1 shadow-elevated"
        >
          {children(close)}
        </div>
      </div>
    </div>
  );
}

export function MenuItem({
  icon,
  children,
  onSelect,
  href,
  download,
}: {
  icon?: ReactNode;
  children: ReactNode;
  onSelect?: () => void;
  href?: string;
  download?: boolean;
}) {
  const cls =
    "flex w-full items-center gap-2.5 px-3 py-2 text-left text-ui-caption text-foreground transition-colors hover:bg-surface-sunken hover:text-foreground focus-visible:bg-surface-sunken focus-visible:text-foreground hs-touch:min-h-11";
  const inner = (
    <>
      {icon && <span className="text-foreground-subtle">{icon}</span>}
      {children}
    </>
  );
  if (href) {
    return (
      <a role="menuitem" tabIndex={-1} href={href} download={download} onClick={onSelect} className={cls}>
        {inner}
      </a>
    );
  }
  return (
    <button role="menuitem" tabIndex={-1} type="button" onClick={onSelect} className={cls}>
      {inner}
    </button>
  );
}

/* ---------------- outline (routes/item.tsx ArticleOutline + OutlineSheet) ---------------- */

export type OutlineEntry = SiteItemDetail["outline"][number];

/**
 * The outline takes what is left of its rail and scrolls within it; with room for fewer than six
 * entries it keeps six and the rail scrolls instead.
 */
export function ArticleOutline({ outline }: { outline: OutlineEntry[] }) {
  const { l } = useHotspotShell();
  const [nav, overscroll] = useContainedScroll<HTMLElement>();
  const containKeys = (e: React.KeyboardEvent<HTMLElement>) => {
    const el = e.currentTarget;
    if (el.scrollHeight <= el.clientHeight || e.altKey || e.ctrlKey || e.metaKey) return;
    const up = ["ArrowUp", "PageUp", "Home"].includes(e.key) || (e.key === " " && e.shiftKey);
    const down = ["ArrowDown", "PageDown", "End"].includes(e.key) || (e.key === " " && !e.shiftKey);
    if ((up && el.scrollTop <= 0) || (down && el.scrollTop + el.clientHeight >= el.scrollHeight - 1)) {
      e.preventDefault();
    }
  };
  return (
    <RailSection title={l("本文目录", "Contents")} shrink>
      <nav
        ref={nav}
        data-scroll-top=""
        aria-label={l("本文目录", "Contents")}
        tabIndex={overscroll ? 0 : undefined}
        onKeyDown={containKeys}
        className={`scrollbar-thin min-h-[calc(6*(12.5px*1.375+8px))] overflow-y-auto hs-touch:min-h-[calc(6*2.75rem)] ${overscroll}`}
      >
        <ol className="space-y-0.5 border-l border-line">
          {outline.map((o) => (
            <li key={o.id}>
              <a
                href={`#${o.id}`}
                onClick={(e) => jumpTo(e, o.id)}
                className={`-ml-px block border-l border-transparent py-1 text-ui-sm leading-snug text-foreground-subtle transition-colors hover:border-action-bd hover:text-foreground focus-visible:outline-offset-[-2px] hs-touch:flex hs-touch:min-h-11 hs-touch:items-center ${
                  o.level > 2 ? "pl-5" : "pl-3"
                }`}
              >
                {o.text}
              </a>
            </li>
          ))}
        </ol>
      </nav>
    </RailSection>
  );
}

/** The section being read: the last heading whose start has reached the landing line. */
function useCurrentSection(ids: string[], watch: boolean): string | null {
  const [current, setCurrent] = useState<string | null>(null);
  const key = ids.join(" ");
  useEffect(() => {
    if (!watch) return;
    let frame = 0;
    const update = () => {
      frame = 0;
      let at: string | null = null;
      for (const id of key.split(" ")) {
        const el = document.getElementById(id);
        if (el && el.getBoundingClientRect().top <= 96) at = id;
      }
      setCurrent(at);
    };
    const schedule = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener("scroll", schedule, { passive: true });
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener("scroll", schedule);
    };
  }, [key, watch]);
  return current;
}

export function OutlineSheet({
  open,
  onClose,
  outline,
}: {
  open: boolean;
  onClose: () => void;
  outline: OutlineEntry[];
}) {
  const { l } = useHotspotShell();
  const current = useCurrentSection(
    outline.map((o) => o.id),
    open
  );
  let n = 0;
  return (
    <Sheet open={open} onClose={onClose} title={l("目录", "Contents")}>
      <ol className="px-3">
        {outline.map((o) => {
          const top = o.level <= 2;
          if (top) n += 1;
          const mark = top ? String(n).padStart(2, "0") : "";
          const on = o.id === current;
          return (
            <li key={o.id}>
              <a
                href={`#${o.id}`}
                onClick={(e) => {
                  e.preventDefault();
                  onClose();
                  requestAnimationFrame(() => scrollToAnchor(o.id));
                }}
                aria-current={on ? "location" : undefined}
                className={`flex min-h-12 items-center gap-3 rounded-md px-2 py-2 transition-colors active:bg-surface-sunken ${
                  on ? "bg-action-soft/60 text-action" : ""
                } ${top ? "" : "pl-9"}`}
              >
                {top && <span className={`mono w-5 shrink-0 text-ui-caption ${on ? "font-bold" : "text-foreground-subtle"}`}>{mark}</span>}
                <span
                  className={`min-w-0 flex-1 leading-[1.45] ${top ? "text-ui-base" : "text-ui-base"} ${
                    on ? "font-semibold" : top ? "text-foreground" : "text-foreground-subtle"
                  }`}
                >
                  {o.text}
                </span>
                {on && <span className="shrink-0 text-ui-xs font-semibold">{l("正在读", "Now reading")}</span>}
              </a>
            </li>
          );
        })}
      </ol>
    </Sheet>
  );
}

/* ---------------- reader toolbar + actions sheet (ReaderTools) ---------------- */

/** True while the reader is scrolling down through the page (not near its top or end). */
function useReadingDown(): boolean {
  const [down, setDown] = useState(false);
  useEffect(() => {
    let last = window.scrollY;
    let frame = 0;
    const update = () => {
      frame = 0;
      const y = window.scrollY;
      const end = document.documentElement.scrollHeight - window.innerHeight;
      if (y < 80 || y > end - 120) {
        setDown(false);
        last = y;
      } else if (Math.abs(y - last) > 12) {
        setDown(y > last);
        last = y;
      }
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener("scroll", onScroll);
    };
  }, []);
  return down;
}

function Tool({
  icon,
  label,
  onClick,
  href,
  pressed,
}: {
  icon: ReactNode;
  label: string;
  onClick?: () => void;
  href?: string;
  pressed?: boolean;
}) {
  const cls = `flex flex-col items-center justify-center gap-[2px] text-ui-xs transition-[color,opacity] active:opacity-50 disabled:opacity-40 ${
    pressed ? "font-semibold text-action" : "text-foreground-subtle"
  }`;
  return href ? (
    <a href={href} target="_blank" rel="noopener noreferrer" className={cls}>
      {icon}
      {label}
    </a>
  ) : (
    <button type="button" onClick={onClick} disabled={!onClick} aria-pressed={pressed} className={cls}>
      {icon}
      {label}
    </button>
  );
}

export function ReaderToolbar({
  item,
  originalUrl,
  originalLabel,
  onOutline,
  onShare,
}: {
  item: Pick<SiteItemDetail, "id" | "title" | "source">;
  originalUrl?: string | null;
  originalLabel: string;
  onOutline?: () => void;
  onShare: () => void;
}) {
  const { l } = useHotspotShell();
  const hidden = useReadingDown();
  const star = useStar(item);
  return (
    <nav
      aria-label={l("阅读工具", "Reading tools")}
      className={`fixed inset-x-0 bottom-0 z-40 hotspot-material pb-[env(safe-area-inset-bottom)] pl-[env(safe-area-inset-left)] pr-[env(safe-area-inset-right)] shadow-[0_-1px_0_var(--line)]  transition-transform duration-(--dur-move) hs-lg:hidden ${
        hidden ? "translate-y-full" : ""
      }`}
    >
      <div className={`mx-auto grid h-[50px] max-w-[var(--container-composer)] ${onOutline ? "grid-cols-4" : "grid-cols-3"}`}>
        <Tool
          pressed={star.on}
          onClick={star.toggle}
          label={star.on ? l("已收藏", "Saved") : l("收藏", "Save")}
          icon={
            <span key={star.pulse} className={`flex ${star.pulse ? "anim-bump" : ""}`}>
              <IconBookmark size={22} filled={star.on} />
            </span>
          }
        />
        {onOutline && <Tool onClick={onOutline} label={l("目录", "Contents")} icon={<IconList size={22} />} />}
        <Tool onClick={onShare} label={l("分享", "Share")} icon={<IconShare size={22} />} />
        {originalUrl ? (
          <Tool href={originalUrl} label={originalLabel} icon={<IconExternal size={22} />} />
        ) : (
          <Tool label={originalLabel} icon={<IconExternal size={22} />} />
        )}
      </div>
    </nav>
  );
}

export interface ActionRow {
  key: string;
  label: string;
  icon: ReactNode;
  onSelect?: () => void;
  href?: string;
  download?: boolean;
}

/** The article's further actions as a sheet of rows (phones; desktop keeps its menu). */
export function ActionsSheet({ open, onClose, rows }: { open: boolean; onClose: () => void; rows: ActionRow[] }) {
  const { l } = useHotspotShell();
  const row =
    "flex h-[52px] w-full items-center gap-3.5 rounded-md px-3 text-left text-ui-lg text-foreground transition-colors active:bg-surface-sunken";
  return (
    <Sheet open={open} onClose={onClose} title={l("更多操作", "More actions")}>
      <ul className="px-2 pt-2">
        {rows.map((r) => (
          <li key={r.key}>
            {r.href ? (
              <a href={r.href} download={r.download} onClick={onClose} className={row}>
                <span className="text-foreground-subtle">{r.icon}</span>
                {r.label}
              </a>
            ) : (
              <button
                type="button"
                onClick={() => {
                  onClose();
                  r.onSelect?.();
                }}
                className={row}
              >
                <span className="text-foreground-subtle">{r.icon}</span>
                {r.label}
              </button>
            )}
          </li>
        ))}
      </ul>
    </Sheet>
  );
}

/* ---------------- reading group (feed/ReadingGroup.tsx, simplified) ----------------
 * Desktop expands inline; phones use one sheet. The original's per-history-entry open-state
 * restore is dropped; reports load on first open through hotspotPublicApi.groupReports. */

function groupLabel(group: GroupInfo, l: L): string {
  const others = group.additionalSourceCount;
  return others > 0
    ? l(`另外 ${others} 家也报道了`, `Also covered by ${others} other ${others === 1 ? "source" : "sources"}`)
    : l(`${group.reportCount} 篇报道`, `${group.reportCount} ${group.reportCount === 1 ? "report" : "reports"}`);
}

function developmentsLabel(count: number, l: L): string {
  return l(`${count} 条进展`, `${count} ${count === 1 ? "update" : "updates"}`);
}

export function showsSources(group: GroupInfo | null | undefined): group is GroupInfo {
  return !!group && !!group.factId && (group.additionalSourceCount > 0 || group.reportCount > 1);
}

function useGroupReports(group: GroupInfo | null) {
  const [state, setState] = useState<{ reports: GroupReport[] | null; loading: boolean; error: boolean }>({
    reports: null,
    loading: false,
    error: false,
  });
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);
  const load = async () => {
    if (!group?.factId) return;
    request.current?.abort();
    const controller = new AbortController();
    request.current = controller;
    setState((s) => ({ ...s, loading: true, error: false }));
    try {
      const response = await hotspotPublicApi.groupReports(
        group.factId,
        { also: group.alsoFactIds?.length ? group.alsoFactIds : undefined },
        controller.signal
      );
      if (!controller.signal.aborted) {
        setState({ reports: response.reports ?? [], loading: false, error: false });
      }
    } catch {
      if (!controller.signal.aborted) {
        setState((s) => ({ reports: s.reports, loading: false, error: !s.reports }));
      }
    }
  };
  return { ...state, load };
}

function GroupToggle({ open, onToggle, children }: { open: boolean; onToggle: () => void; children: ReactNode }) {
  return (
    <button
      type="button"
      aria-expanded={open}
      onClick={(e) => {
        e.preventDefault();
        e.stopPropagation();
        onToggle();
      }}
      className={`relative z-10 inline-flex items-center gap-0.5 text-ui-sm transition-colors hover:text-action ${
        open ? "text-action" : "text-foreground-subtle"
      }`}
    >
      {children}
      <IconChevronDown size={13} className={`hs-turn ${open ? "rotate-180" : ""}`} />
    </button>
  );
}

function GroupPanel({ open, children }: { open: boolean; children: ReactNode }) {
  if (!open) return null;
  return (
    <div className="relative z-10 order-last w-full">
      <div className="mt-2 rounded-sm bg-fill-2 px-3 py-2">{children}</div>
    </div>
  );
}

function GroupLoadState({
  loading,
  error,
  onRetry,
  empty,
  rows,
  tall = false,
}: {
  loading: boolean;
  error: boolean;
  onRetry: () => void;
  empty: boolean;
  rows: number;
  tall?: boolean;
}) {
  const { l } = useHotspotShell();
  const n = Array.from({ length: Math.max(1, Math.min(6, rows)) }, (_, i) => i);
  if (loading && empty) {
    return tall ? (
      <ul aria-hidden="true" className="divide-y divide-line/60">
        {n.map((i) => (
          <li key={i} className="py-3">
            <span className="skeleton block w-28 text-ui-sm">&nbsp;</span>
            <span className="skeleton mt-1.5 block text-ui-lg leading-[1.3]">&nbsp;</span>
            <span className="skeleton mt-1 block w-2/3 text-ui-lg leading-[1.3]">&nbsp;</span>
          </li>
        ))}
      </ul>
    ) : (
      <ul aria-hidden="true">
        {n.map((i) => (
          <li key={i} className="flex items-baseline gap-2 py-1.5 text-ui-caption">
            <span className="skeleton w-[108px] shrink-0">&nbsp;</span>
            <span className="skeleton min-w-0 flex-1">&nbsp;</span>
          </li>
        ))}
      </ul>
    );
  }
  if (error) {
    return (
      <button
        type="button"
        onClick={onRetry}
        className="min-h-11 py-1 text-ui-sm text-danger hs-lg:min-h-0 hs-touch:min-h-11"
      >
        {l("加载失败，重试", "Couldn't load. Retry")}
      </button>
    );
  }
  return null;
}

function readTone(read: boolean, unread: string): string {
  return read ? "text-foreground-subtle" : unread;
}

function Developments({ developments }: { developments: GroupReport[] }) {
  const [open, setOpen] = useState(false);
  const read = useHotspotReadingStore((s) => s.read);
  const { l, to } = useHotspotShell();
  const readIds = useMemo(() => new Set(read.map((r) => r.id)), [read]);
  return (
    <>
      <GroupToggle open={open} onToggle={() => setOpen(!open)}>
        {developmentsLabel(developments.length, l)}
      </GroupToggle>
      <GroupPanel open={open}>
        <ul>
          {developments.map((d) => (
            <li key={d.id} className="flex items-baseline gap-3 py-[5px] text-ui-caption">
              <time dateTime={d.timelineAt ?? undefined} className="mono w-[38px] shrink-0 text-ui-sm text-foreground-subtle">
                {beijingTime(d.timelineAt)}
              </time>
              <Link
                to={to(`/items/${encodeURIComponent(d.id)}`)}
                className={`min-w-0 flex-1 truncate transition-colors hover:text-action ${readTone(readIds.has(d.id), "text-foreground")}`}
              >
                {d.title}
              </Link>
              <span className="w-2/5 shrink-0 truncate text-ui-sm text-foreground-subtle">{d.source.name}</span>
            </li>
          ))}
        </ul>
      </GroupPanel>
    </>
  );
}

function Sources({
  group,
  listed,
  parentId,
}: {
  group: GroupInfo;
  listed: ReadonlySet<string>;
  parentId: string;
}) {
  const [open, setOpen] = useState(false);
  const reports = useGroupReports(group);
  const read = useHotspotReadingStore((s) => s.read);
  const { l, to } = useHotspotShell();
  const readIds = useMemo(() => new Set(read.map((r) => r.id)), [read]);
  const others = (reports.reports ?? []).filter((r) => r.id !== parentId && !listed.has(r.id));
  return (
    <>
      <GroupToggle
        open={open}
        onToggle={() => {
          setOpen(!open);
          if (!open && !reports.reports && !reports.loading) void reports.load();
        }}
      >
        {groupLabel(group, l)}
      </GroupToggle>
      <GroupPanel open={open}>
        <ul className="divide-y divide-line/60">
          {others.map((r) => (
            <li key={r.id} className="anim-fade-in flex items-baseline gap-2 py-1.5 text-ui-caption">
              <span className="w-[108px] shrink-0 truncate text-foreground-subtle">{r.source.name}</span>
              <Link
                to={to(`/items/${encodeURIComponent(r.id)}`)}
                className={`min-w-0 flex-1 truncate transition-colors hover:text-action ${readTone(readIds.has(r.id), "text-foreground")}`}
              >
                {r.title}
              </Link>
              {r.originalUrl && (
                <a
                  href={r.originalUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  aria-label={l("打开原文", "Open original")}
                  className="shrink-0 text-foreground-subtle transition-colors hover:text-action"
                >
                  <IconArrowUpRight size={13} />
                </a>
              )}
            </li>
          ))}
        </ul>
        <GroupLoadState
          loading={reports.loading}
          error={reports.error}
          empty={others.length === 0}
          onRetry={() => void reports.load()}
          rows={group.additionalSourceCount}
        />
      </GroupPanel>
    </>
  );
}

/** Desktop: one quiet line of toggles under the article's head, panel of whichever is open below. */
export function GroupSources({
  group,
  developments,
  parentId,
}: {
  group?: GroupInfo | null;
  developments?: GroupReport[];
  parentId: string;
}) {
  const listed = useMemo(() => new Set(developments?.map((d) => d.id)), [developments]);
  return (
    <div className="flex flex-wrap items-center gap-x-[18px]">
      {!!developments?.length && <Developments developments={developments} />}
      {showsSources(group) && <Sources group={group} listed={listed} parentId={parentId} />}
    </div>
  );
}

/** Phones: the same developments and other reports as the desktop expansions, in one sheet. */
export function GroupButton({
  group,
  developments,
  parentId,
}: {
  group?: GroupInfo | null;
  developments?: GroupReport[];
  parentId: string;
}) {
  const [open, setOpen] = useState(false);
  const [mounted, setMounted] = useState(false);
  const { l } = useHotspotShell();
  const sources = showsSources(group) ? group : null;
  const label = [
    developments?.length ? developmentsLabel(developments.length, l) : null,
    sources ? groupLabel(sources, l) : null,
  ]
    .filter(Boolean)
    .join(" · ");
  if (!label) return null;
  return (
    <>
      <button
        type="button"
        onClick={(e) => {
          e.preventDefault();
          e.stopPropagation();
          setMounted(true);
          setOpen(true);
        }}
        aria-expanded={open}
        aria-haspopup="dialog"
        className="relative z-10 mt-2 flex min-h-11 w-full items-center justify-between rounded-md bg-fill-2 px-3 py-2 text-left text-ui-sm text-foreground-subtle transition-colors active:bg-fill-2 hs-lg:hidden"
      >
        {label}
        <IconChevronRight size={14} />
      </button>
      {mounted && (
        <GroupSheet
          open={open}
          onClose={() => setOpen(false)}
          group={sources}
          developments={developments ?? []}
          parentId={parentId}
        />
      )}
    </>
  );
}

function GroupSheetRow({ report, read }: { report: GroupReport; read: boolean }) {
  const { l, english, to } = useHotspotShell();
  return (
    <li className="anim-fade-in flex items-start gap-2 py-3">
      <Link to={to(`/items/${encodeURIComponent(report.id)}`)} className="min-w-0 flex-1 active:opacity-60">
        <span className="block text-ui-sm text-foreground-subtle">
          {report.source.name} · <span className="num">{monthDayTime(report.timelineAt, english)}</span>
        </span>
        <span className={`mt-0.5 line-clamp-2 text-ui-lg leading-[1.5] ${readTone(read, "text-foreground")}`}>
          {report.title}
        </span>
      </Link>
      {report.originalUrl && (
        <a
          href={report.originalUrl}
          target="_blank"
          rel="noopener noreferrer"
          aria-label={l("打开原文", "Open original")}
          className="-mr-2 grid size-11 shrink-0 place-items-center rounded-full text-foreground-subtle active:bg-surface-sunken"
        >
          <IconArrowUpRight size={16} />
        </a>
      )}
    </li>
  );
}

function GroupSheet({
  open,
  onClose,
  group,
  developments,
  parentId,
}: {
  open: boolean;
  onClose: () => void;
  group: GroupInfo | null;
  developments: GroupReport[];
  parentId: string;
}) {
  const { l } = useHotspotShell();
  const reports = useGroupReports(group);
  useEffect(() => {
    if (open && group && !reports.reports && !reports.loading && !reports.error) void reports.load();
    // load is stable enough for this sheet; re-running on its identity would refetch.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, group]);
  const listed = new Set([parentId, ...developments.map((d) => d.id)]);
  const others = (reports.reports ?? []).filter((r) => !listed.has(r.id));
  const read = useHotspotReadingStore((s) => s.read);
  const readIds = useMemo(() => new Set(read.map((r) => r.id)), [read]);
  const title = !developments.length
    ? l("这件事的其他报道", "Other reports on this story")
    : group
      ? l("这件事的进展和其他报道", "Updates and other reports on this story")
      : l("这件事的进展", "Updates on this story");
  return (
    <Sheet open={open} onClose={onClose} title={title}>
      <div className="px-5">
        {developments.length > 0 && (
          <ul className="divide-y divide-line/60">
            {developments.map((d) => (
              <GroupSheetRow key={d.id} report={d} read={readIds.has(d.id)} />
            ))}
          </ul>
        )}
        {group && (
          <>
            {developments.length > 0 && (
              <h3 className="mt-2 border-t border-line pt-4 text-ui-sm font-semibold text-foreground-subtle">
                {groupLabel(group, l)}
              </h3>
            )}
            <ul className="divide-y divide-line/60">
              {others.map((r) => (
                <GroupSheetRow key={r.id} report={r} read={readIds.has(r.id)} />
              ))}
            </ul>
            <div className="py-2">
              <GroupLoadState
                loading={reports.loading}
                error={reports.error}
                empty={others.length === 0}
                onRetry={() => void reports.load()}
                rows={group.additionalSourceCount}
                tall
              />
            </div>
          </>
        )}
      </div>
    </Sheet>
  );
}

/* ---------------- story followups (features/item/StoryFollowups.tsx) ---------------- */

const MORE_HIT =
  "relative hs-touch:before:absolute hs-touch:before:inset-x-0 hs-touch:before:-top-5 hs-touch:before:h-11 hs-touch:before:content-['']";

/**
 * "事件后续": the other developments of the event this report belongs to, newest first, with a
 * link to the whole event. Without followups the所属事件 block still links to the event page
 * (the original hides it for non-indexable stories; cute keeps the link, as before).
 */
export function StoryFollowups({
  followups,
  story,
  currentId,
}: {
  followups: StoryFollowupsResponse | null;
  story: StoryRef;
  currentId: string;
}) {
  const { l, to } = useHotspotShell();
  const items = followups?.items.filter((d) => d.representative.id !== currentId) ?? [];
  if (items.length === 0) {
    return (
      <section className="mt-10 border-t border-line pt-5">
        <div className="flex items-baseline justify-between gap-3">
          <h2 className="shrink-0 text-ui-base font-semibold text-foreground">{l("所属事件", "Part of the story")}</h2>
          <MoreLink to={to(`/story/${encodeURIComponent(story.publicId)}`)} className={MORE_HIT}>
            {l("查看完整事件", "See the full story")}
          </MoreLink>
        </div>
        <Link
          to={to(`/story/${encodeURIComponent(story.publicId)}`)}
          className="mt-2 block text-ui-base leading-snug text-foreground transition-colors hover:text-action"
        >
          {story.title}
        </Link>
      </section>
    );
  }
  return (
    <section className="mt-10 border-t border-line pt-5">
      <div className="mb-2 flex items-center justify-between">
        <h2 className="text-ui-base font-semibold text-foreground">
          {l("事件后续 ", "Updates on this story ")}
          <span className="num font-normal text-foreground-subtle">
            · {items.length}
            {followups?.more ? "+" : ""}
          </span>
        </h2>
        <MoreLink to={to(`/story/${encodeURIComponent(story.publicId)}`)} className={MORE_HIT}>
          {l("查看完整事件", "See the full story")}
        </MoreLink>
      </div>
      <ul className="divide-y divide-line/60">
        {items.map((d, i) => (
          <li key={d.factId ?? `${d.representative.id}-${i}`}>
            <Link
              to={to(`/items/${encodeURIComponent(d.representative.id)}`)}
              className="group flex flex-col gap-0.5 py-2.5 hs-sm:flex-row hs-sm:items-baseline hs-sm:gap-3"
            >
              <span className="min-w-0 flex-1 text-ui-caption leading-snug text-foreground group-hover:text-action hs-sm:truncate">
                {d.representative.title}
              </span>
              <span className="shrink-0 text-ui-caption text-foreground-subtle">
                {d.representative.source.name} · {relativeTime(d.representative.timelineAt, l)}
              </span>
            </Link>
          </li>
        ))}
      </ul>
    </section>
  );
}
