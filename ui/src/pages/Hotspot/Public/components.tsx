// Feed building blocks adapted from AIHOT open-source frontend (MIT):
// features/feed/FeedItem.tsx, parts.tsx, ReadingGroup.tsx, Timeline.tsx (DayHeader/Slot).
import { memo, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { FeedItemSummary, GroupInfo, GroupReport } from "@/services/hotspot/types";
import { useHotspotReadingStore } from "./readingStore";
import { useHotspotShell } from "./shell/context";
import {
  IconArrowRight,
  IconArrowUpRight,
  IconBookmark,
  IconChevronDown,
  IconChevronRight,
  IconMinus,
  IconTrendDown,
  IconTrendUp,
} from "./shell/icons";
import { Badge, SameEventBadge, ScoreLabel, SelectedBadge, Sheet, SourceAvatar, buttonClass } from "./shell/ui";

/* ---------------- time helpers ---------------- */

export function formatDateTime(value: string | null | undefined): string {
  if (!value) return "";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  }).format(date);
}

export function formatDate(value: string | null | undefined): string {
  if (!value) return "";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(date);
}

export function beijingDay(value: string | null | undefined): string {
  if (!value) return "";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  return new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(date);
}

export function beijingTime(value: string | null | undefined): string {
  if (!value) return "";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }).format(date);
}

export function relativeTime(value: string | null | undefined, english = false): string {
  if (!value) return "";
  const then = new Date(value).getTime();
  if (Number.isNaN(then)) return "";
  const minutes = Math.max(0, Math.round((Date.now() - then) / 60000));
  if (minutes < 1) return english ? "just now" : "刚刚";
  if (minutes < 60) return english ? `${minutes}m ago` : `${minutes} 分钟前`;
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return english ? `${hours}h ago` : `${hours} 小时前`;
  const days = Math.floor(hours / 24);
  if (days < 30) return english ? `${days}d ago` : `${days} 天前`;
  return formatDate(value);
}

const CATEGORIES: Record<string, [string, string]> = {
  "ai-models": ["模型", "Models"],
  "ai-products": ["产品", "Products"],
  industry: ["行业", "Industry"],
  paper: ["论文", "Papers"],
  tip: ["教程", "Tutorials"],
  opinion: ["观点", "Opinions"],
};
export const CATEGORY_KEYS = Object.keys(CATEGORIES);
export function categoryLabel(key: string | null | undefined, english = false): string {
  if (!key) return "";
  const pair = CATEGORIES[key];
  return pair ? pair[english ? 1 : 0] : key;
}

/* ---------------- generic states (kept exports, AIHOT forms) ---------------- */

export function PageWidth({ children, className = "" }: { children: ReactNode; className?: string }) {
  return <div className={`pb-6 ${className}`}>{children}</div>;
}

export function PublicLoading({ label }: { label?: string }) {
  const { l } = useHotspotShell();
  return (
    <div className="flex items-center justify-center gap-2 py-16 text-ui-caption-lg text-ink-4" role="status">
      <span className="live-dot text-accent" aria-hidden="true" />
      <span>{label ?? l("加载中…", "Loading…")}</span>
    </div>
  );
}

export function PublicError({ message, onRetry }: { message: string; onRetry?: () => void }) {
  const { l } = useHotspotShell();
  return (
    <div className="hs-card flex flex-col items-center gap-3 px-6 py-12 text-center">
      <p className="text-ui-body text-ink-2">{message}</p>
      {onRetry && (
        <button type="button" onClick={onRetry} className={buttonClass("secondary", "sm")}>
          {l("重试", "Retry")}
        </button>
      )}
    </div>
  );
}

export function EmptyState({ text }: { text: string }) {
  return (
    <div className="hs-card px-6 py-14 text-center text-ui-label text-ink-4">{text}</div>
  );
}

export function Pill({
  children,
  tone = "neutral",
  className = "",
}: {
  children: ReactNode;
  tone?: "neutral" | "accent" | "success" | "warning" | "danger";
  className?: string;
}) {
  const map = {
    neutral: "neutral",
    accent: "accent",
    success: "ok",
    warning: "amber",
    danger: "hot",
  } as const;
  return (
    <Badge tone={map[tone]} className={className}>
      {children}
    </Badge>
  );
}

/* ---------------- feed parts ---------------- */

export const readTone = (read: boolean, unread: string) => (read ? "text-ink-4" : unread);

interface XInfo {
  authorName?: string;
  handle?: string;
  avatarUrl?: string | null;
  media?: Array<{ kind?: string; url?: string; poster?: string | null; alt?: string | null }>;
  quoted?: { text?: string | null; authorName?: string; handle?: string } | null;
}
export function xInfo(item: FeedItemSummary): XInfo | null {
  if (item.channel !== "x" || !item.x) return null;
  return item.x as XInfo;
}

export function SourceLine({
  item,
  className = "",
}: {
  item: Pick<FeedItemSummary, "source" | "x" | "channel">;
  className?: string;
}) {
  const x = xInfo(item as FeedItemSummary);
  if (x?.authorName) {
    return (
      <span className={`flex min-w-0 items-center gap-1.5 ${className}`}>
        <SourceAvatar name={x.authorName} iconUrl={x.avatarUrl} size={16} />
        <span className="truncate text-ink-3">{x.authorName}</span>
        {x.handle && <span className="hidden shrink-0 text-ink-4 min-[400px]:inline">@{x.handle}</span>}
      </span>
    );
  }
  return <span className={`min-w-0 truncate ${className}`}>{item.source.name}</span>;
}

export function StarButton({
  item,
  className = "size-[26px]",
  favorite,
  onToggleFavorite,
}: {
  item: FeedItemSummary;
  className?: string;
  favorite?: boolean;
  onToggleFavorite?: (item: FeedItemSummary) => void;
}) {
  const { l } = useHotspotShell();
  const storeOn = useHotspotReadingStore((s) => s.favorites.some((f) => f.id === item.id));
  const toggleFavorite = useHotspotReadingStore((s) => s.toggleFavorite);
  const on = favorite ?? storeOn;
  const [pulse, setPulse] = useState(0);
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
        if (onToggleFavorite) onToggleFavorite(item);
        else toggleFavorite({ id: item.id, title: item.title, sourceName: item.source.name });
        if (!on) setPulse((p) => p + 1);
      }}
      className={`relative z-10 inline-flex shrink-0 items-center justify-center rounded-control hs-press ${
        on ? "text-accent" : "text-ink-4 hover:bg-bg-sunk hover:text-ink-2"
      } ${className}`}
    >
      <span key={pulse} className={`flex ${pulse ? "anim-bump" : ""}`}>
        <IconBookmark size={16} filled={on} />
      </span>
    </button>
  );
}

function MediaThumbs({ media }: { media: NonNullable<XInfo["media"]> }) {
  const shown = media.filter((m) => m.url || m.poster).slice(0, 4);
  if (!shown.length) return null;
  return (
    <div className="mt-2.5 flex gap-1.5 overflow-hidden">
      {shown.map((m, i) => (
        <span
          key={`${m.url ?? m.poster}#${i}`}
          className={`relative shrink-0 overflow-hidden rounded-control border border-line-soft bg-bg-sunk ${
            shown.length === 1 ? "max-w-[240px]" : "w-[112px]"
          }`}
        >
          <img
            src={m.poster ?? m.url}
            alt={m.alt ?? ""}
            loading="lazy"
            decoding="async"
            className={`h-[112px] object-cover ${shown.length === 1 ? "w-auto max-w-[240px]" : "w-[112px]"}`}
          />
        </span>
      ))}
    </div>
  );
}

/* ---------------- ReadingGroup ---------------- */

export const showsSources = (group: GroupInfo | null | undefined): group is GroupInfo =>
  !!group && !!group.factId && (group.additionalSourceCount > 0 || group.reportCount > 1);

function useGroupReports(group: GroupInfo | null) {
  const [reports, setReports] = useState<GroupReport[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(false);
  const controllerRef = useRef<AbortController | null>(null);
  const factId = group?.factId ?? null;
  const alsoKey = (group?.alsoFactIds ?? []).join(",");
  const load = useCallback(async () => {
    if (!factId) return;
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setLoading(true);
    setError(false);
    try {
      const response = await hotspotPublicApi.groupReports(
        factId,
        { also: alsoKey ? alsoKey.split(",") : undefined },
        controller.signal
      );
      if (!controller.signal.aborted) setReports(response.reports ?? []);
    } catch {
      if (!controller.signal.aborted) setError(true);
    } finally {
      if (!controller.signal.aborted) setLoading(false);
    }
  }, [factId, alsoKey]);
  useEffect(() => () => controllerRef.current?.abort(), []);
  return { reports, loading, error, load };
}

function GroupToggle({
  open,
  onToggle,
  children,
}: {
  open: boolean;
  onToggle: () => void;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      aria-expanded={open}
      onClick={(e) => {
        e.preventDefault();
        e.stopPropagation();
        onToggle();
      }}
      className={`relative z-10 inline-flex items-center gap-0.5 text-ui-caption-lg transition-colors hover:text-accent ${
        open ? "text-accent" : "text-ink-4"
      }`}
    >
      {children}
      <IconChevronDown size={13} className={`hs-turn ${open ? "rotate-180" : ""}`} />
    </button>
  );
}

export function ReadingGroup({
  group,
  developments = [],
  parentId,
}: {
  group?: GroupInfo | null;
  developments?: GroupReport[];
  parentId: string;
}) {
  const { l, to } = useHotspotShell();
  const read = useHotspotReadingStore((s) => s.read);
  const readIds = useMemo(() => new Set(read.map((r) => r.id)), [read]);
  const [devOpen, setDevOpen] = useState(false);
  const [srcOpen, setSrcOpen] = useState(false);
  const [sheetOpen, setSheetOpen] = useState(false);
  const { reports, loading, error, load } = useGroupReports(group ?? null);
  const listed = useMemo(
    () => new Set([parentId, ...developments.map((d) => d.id)]),
    [parentId, developments]
  );
  const others = (reports ?? []).filter((r) => !listed.has(r.id));
  const hasSources = showsSources(group);
  if (!developments.length && !hasSources) return null;

  const sourcesLabel = !group
    ? ""
    : group.additionalSourceCount > 0
      ? l(
          `另外 ${group.additionalSourceCount} 家也报道了`,
          `Also covered by ${group.additionalSourceCount} other sources`
        )
      : l(`${group.reportCount} 篇报道`, `${group.reportCount} reports`);
  const devLabel = l(`${developments.length} 条进展`, `${developments.length} updates`);

  const loadState = (tall = false) =>
    loading && others.length === 0 ? (
      <ul aria-hidden="true" className={tall ? "divide-y divide-line-soft" : undefined}>
        {Array.from({ length: Math.max(1, Math.min(6, group?.additionalSourceCount ?? 3)) }).map((_, i) =>
          tall ? (
            <li key={i} className="py-3">
              <span className="skeleton block w-28 text-ui-caption-lg">&nbsp;</span>
              <span className="skeleton mt-1.5 block text-ui-body leading-[1.3]">&nbsp;</span>
            </li>
          ) : (
            <li key={i} className="flex items-baseline gap-2 py-1.5 text-ui-label">
              <span className="skeleton w-[108px] shrink-0">&nbsp;</span>
              <span className="skeleton min-w-0 flex-1">&nbsp;</span>
            </li>
          )
        )}
      </ul>
    ) : error && others.length === 0 ? (
      <button
        type="button"
        onClick={() => void load()}
        className="min-h-11 py-1 text-ui-caption-lg text-hot hs-lg:min-h-0 hs-touch:min-h-11"
      >
        {l("加载失败，重试", "Couldn't load. Retry")}
      </button>
    ) : null;

  const sheetRow = (report: GroupReport) => (
    <li key={report.id} className="anim-fade-in flex items-start gap-2 py-3">
      <Link to={to(`/items/${report.id}`)} className="min-w-0 flex-1 active:opacity-60">
        <span className="block text-ui-caption-lg text-ink-4">
          {report.source.name} · <span className="num">{formatDateTime(report.timelineAt)}</span>
        </span>
        <span className={`mt-0.5 line-clamp-2 text-ui-body leading-[1.5] ${readTone(readIds.has(report.id), "text-ink-2")}`}>
          {report.title}
        </span>
      </Link>
      {report.originalUrl && (
        <a
          href={report.originalUrl}
          target="_blank"
          rel="noopener noreferrer"
          aria-label={l("打开原文", "Open original")}
          className="-mr-2 grid size-11 shrink-0 place-items-center rounded-full text-ink-4 active:bg-bg-sunk"
        >
          <IconArrowUpRight size={16} />
        </a>
      )}
    </li>
  );

  return (
    <>
      {/* Desktop: inline expansions */}
      <div className="mt-2 hidden hs-lg:block">
        <div className="flex flex-wrap items-center gap-x-[18px]">
          {developments.length > 0 && (
            <GroupToggle open={devOpen} onToggle={() => setDevOpen(!devOpen)}>
              {devLabel}
            </GroupToggle>
          )}
          {hasSources && (
            <GroupToggle
              open={srcOpen}
              onToggle={() => {
                setSrcOpen(!srcOpen);
                if (!srcOpen && reports === null && !loading) void load();
              }}
            >
              {sourcesLabel}
            </GroupToggle>
          )}
          {developments.length > 0 && devOpen && (
            <div className="relative z-10 order-last mt-2 w-full rounded-control bg-well px-3 py-2">
              <ul>
                {developments.map((d) => (
                  <li key={d.id} className="flex items-baseline gap-3 py-[5px] text-ui-label">
                    <time dateTime={d.timelineAt ?? undefined} className="mono w-[38px] shrink-0 text-ui-caption-lg text-ink-4">
                      {beijingTime(d.timelineAt)}
                    </time>
                    <Link
                      to={to(`/items/${d.id}`)}
                      className={`min-w-0 flex-1 truncate transition-colors hover:text-accent ${readTone(readIds.has(d.id), "text-ink-2")}`}
                    >
                      {d.title}
                    </Link>
                    <span className="max-w-[40%] shrink-0 truncate text-ui-caption-lg text-ink-4">{d.source.name}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}
          {hasSources && srcOpen && (
            <div className="relative z-10 order-last mt-2 w-full rounded-control bg-well px-3 py-2">
              <ul className="divide-y divide-line-soft">
                {others.map((r) => (
                  <li key={r.id} className="anim-fade-in flex items-baseline gap-2 py-1.5 text-ui-label">
                    <span className="w-[108px] shrink-0 truncate text-ink-4">{r.source.name}</span>
                    <Link
                      to={to(`/items/${r.id}`)}
                      className={`min-w-0 flex-1 truncate transition-colors hover:text-accent ${readTone(readIds.has(r.id), "text-ink-2")}`}
                    >
                      {r.title}
                    </Link>
                    {r.originalUrl && (
                      <a
                        href={r.originalUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        aria-label={l("打开原文", "Open original")}
                        className="shrink-0 text-ink-4 transition-colors hover:text-accent"
                      >
                        <IconArrowUpRight size={13} />
                      </a>
                    )}
                  </li>
                ))}
              </ul>
              {loadState()}
            </div>
          )}
        </div>
      </div>

      {/* Phones: one sheet for both */}
      <button
        type="button"
        aria-expanded={sheetOpen}
        aria-haspopup="dialog"
        onClick={(e) => {
          e.preventDefault();
          e.stopPropagation();
          setSheetOpen(true);
          if (hasSources && reports === null && !loading) void load();
        }}
        className="relative z-10 mt-2 flex min-h-11 w-full items-center justify-between rounded-tile bg-well px-3 py-2 text-left text-ui-caption-lg text-ink-4 transition-colors active:bg-bg-muted hs-lg:hidden"
      >
        {[developments.length ? devLabel : null, hasSources ? sourcesLabel : null].filter(Boolean).join(" · ")}
        <IconChevronRight size={14} />
      </button>
      <Sheet
        open={sheetOpen}
        onClose={() => setSheetOpen(false)}
        title={
          !developments.length
            ? l("这件事的其他报道", "Other reports on this story")
            : hasSources
              ? l("这件事的进展和其他报道", "Updates and other reports on this story")
              : l("这件事的进展", "Updates on this story")
        }
      >
        <div className="px-5">
          {developments.length > 0 && <ul className="divide-y divide-line-soft">{developments.map(sheetRow)}</ul>}
          {hasSources && (
            <>
              {developments.length > 0 && (
                <h3 className="mt-2 border-t border-line pt-4 text-ui-caption-lg font-semibold text-ink-3">
                  {sourcesLabel}
                </h3>
              )}
              <ul className="divide-y divide-line-soft">{others.map(sheetRow)}</ul>
              <div className="py-2">{loadState(true)}</div>
            </>
          )}
        </div>
      </Sheet>
    </>
  );
}

/* ---------------- FeedCard (AIHOT FeedItem) ---------------- */

export const FeedCard = memo(function FeedCard({
  item,
  group,
  developments,
  read = false,
  favorite,
  onToggleFavorite,
  onOpen,
  showTags = false,
  tagTopics,
  currentTopicSlug,
  at,
}: {
  item: FeedItemSummary;
  compact?: boolean;
  group?: GroupInfo | null;
  developments?: GroupReport[];
  read?: boolean;
  favorite?: boolean;
  onToggleFavorite?: (item: FeedItemSummary) => void;
  onOpen?: (item: FeedItemSummary) => void;
  showTags?: boolean;
  tagTopics?: Record<string, string>;
  currentTopicSlug?: string;
  at?: string | null;
}) {
  const { l, to, english } = useHotspotShell();
  const x = xInfo(item);
  const isX = !!x;
  const folds = showsSources(group ?? item.group) || !!(developments ?? item.developments)?.length;
  const tags = showTags
    ? item.tags
        .filter((tag) => !(currentTopicSlug && tagTopics?.[tag] === currentTopicSlug))
        .slice(0, 3)
        .map((tag) => ({
          tag,
          to: tagTopics?.[tag] ? to(`/topics/${tagTopics[tag]}`) : `${to("/all")}?tag=${encodeURIComponent(tag)}`,
        }))
    : [];
  const itemPath = to(`/items/${item.id}`);
  return (
    <article
      className="relative min-w-0 hs-lg:hs-card hs-lg:hs-card-hover hs-lg:px-[18px] hs-lg:pb-[14px] hs-lg:pt-[15px]"
      data-item-id={item.id}
    >
      <header className="flex min-h-[22px] items-center gap-1.5 text-ui-caption-lg leading-[18px] text-ink-4 hs-lg:min-h-[18px] hs-lg:gap-2">
        <SourceLine item={item} className="text-ink-4" />
        {at && (
          <time dateTime={at} className="mono shrink-0 text-ui-caption hs-lg:hidden">
            · {beijingTime(at)}
          </time>
        )}
        {item.selected && (
          <span className="hidden hs-lg:inline-flex">{item.sameEvent ? <SameEventBadge /> : <SelectedBadge />}</span>
        )}
        <span className="ml-auto flex shrink-0 items-center gap-1 pl-2 hs-lg:gap-1.5">
          <span className="hidden hs-lg:inline-flex">
            <ScoreLabel score={item.score} />
          </span>
          <span className="hs-lg:hidden">
            <ScoreLabel score={item.score} compact />
          </span>
          <span className="-my-[11px] -mr-3 inline-flex hs-lg:-my-1 hs-lg:mr-0">
            <StarButton
              item={item}
              favorite={favorite}
              onToggleFavorite={onToggleFavorite}
              className="size-11 hs-lg:size-[26px]"
            />
          </span>
        </span>
      </header>

      {isX ? (
        item.summary ? (
          <p className={`mt-1.5 line-clamp-5 whitespace-pre-line text-ui-body leading-[1.75] hs-lg:mt-2 hs-lg:line-clamp-4 ${readTone(read, "text-ink")}`}>
            <Link to={itemPath} onClick={() => onOpen?.(item)} className="after:absolute after:inset-0 after:content-['']">
              {item.summary}
            </Link>
          </p>
        ) : (
          <Link
            to={itemPath}
            onClick={() => onOpen?.(item)}
            aria-label={l(`查看 ${x.authorName ?? item.source.name} 的帖子`, `View post by ${x.authorName ?? item.source.name}`)}
            className="absolute inset-0"
          />
        )
      ) : (
        <>
          <h3 className={`mt-1.5 line-clamp-2 text-ui-subheading-sm font-[650] leading-[1.5] hs-lg:mt-2 hs-lg:line-clamp-none hs-lg:leading-[1.55] ${readTone(read, "text-ink")}`}>
            <Link to={itemPath} onClick={() => onOpen?.(item)} className="after:absolute after:inset-0 after:content-['']">
              {item.title}
            </Link>
          </h3>
          {item.summary && (
            <p className="mt-1 line-clamp-2 text-ui-body-sm-plus leading-[1.7] text-ink-3 hs-lg:mt-2 hs-lg:line-clamp-3 hs-lg:text-ui-body hs-lg:leading-[1.75]">
              {item.summary}
            </p>
          )}
        </>
      )}

      {isX && x.media && x.media.length > 0 && <MediaThumbs media={x.media} />}
      {isX && x.quoted?.text && (
        <p className="mt-2 line-clamp-2 rounded-control border border-line-soft bg-well px-3 py-2 text-ui-label leading-[1.65] text-ink-3">
          {x.quoted.authorName ? `${x.quoted.authorName}：` : ""}
          {x.quoted.text}
        </p>
      )}

      {(tags.length > 0 || (showTags && item.category)) && (
        <div className="relative z-10 mt-2 hidden flex-wrap gap-x-2.5 gap-y-1 text-ui-caption text-ink-4 hs-lg:flex">
          {showTags && item.category && (
            <Link to={`${to("/all")}?category=${item.category}`} className="hover:text-accent">
              {categoryLabel(item.category, english)}
            </Link>
          )}
          {tags.map(({ tag, to: tagTo }) => (
            <Link key={tag} to={tagTo} className="hover:text-accent">
              #{tag}
            </Link>
          ))}
        </div>
      )}

      {item.sameEvent && (
        <p className="relative z-10 mt-2 line-clamp-1 text-ui-caption-lg text-ink-4">
          {l("同一件事，精选收录的是", "Same story in Top Picks: ")}
          <Link to={to(`/items/${item.sameEvent.id}`)} className="text-ink-3 transition-colors hover:text-accent">
            {l(`《${item.sameEvent.title}》`, `“${item.sameEvent.title}”`)}
          </Link>
        </p>
      )}

      {item.reason && (
        <div className="mt-1 hs-lg:mt-3 hs-lg:border-t hs-lg:border-line-soft hs-lg:pt-3">
          <p className="line-clamp-1 text-ui-label leading-[1.65] text-note hs-lg:line-clamp-none hs-lg:leading-[1.75]">
            {l("推荐理由：", "Why it matters: ")}
            {item.reason}
          </p>
        </div>
      )}

      {folds && (
        <ReadingGroup
          group={group ?? item.group}
          developments={developments ?? item.developments ?? []}
          parentId={item.id}
        />
      )}
    </article>
  );
});

/* ---------------- DayHeader / TimelineSlot / HotTopics ---------------- */

export function dayLabel(day: string, today: string, english: boolean): string {
  if (day === today) return english ? "Today" : "今天";
  const [y, m, d] = day.split("-").map(Number);
  if (!y || !m || !d) return day;
  const yesterday = beijingDay(new Date(Date.now() - 86400000).toISOString());
  if (day === yesterday) return english ? "Yesterday" : "昨天";
  return english ? `${m}/${d}` : `${m}月${d}日`;
}

export function weekdayLabel(day: string, english: boolean, short = false): string {
  const date = new Date(`${day}T12:00:00+08:00`);
  if (Number.isNaN(date.getTime())) return "";
  return new Intl.DateTimeFormat(english ? "en-US" : "zh-CN", {
    timeZone: "Asia/Shanghai",
    weekday: short ? "short" : "long",
  }).format(date);
}

export function DayHeader({
  day,
  today,
  count,
  collapsed,
  onToggle,
  aside,
  asideOnPhone = true,
}: {
  day: string;
  today: string;
  count: number | null;
  collapsed?: boolean;
  onToggle?: () => void;
  aside?: ReactNode;
  asideOnPhone?: boolean;
}) {
  const { l, english } = useHotspotShell();
  const date = dayLabel(day, today, english);
  const items = (n: number) =>
    english ? (
      <>
        <span className="num">{n}</span> {n === 1 ? "item" : "items"}
      </>
    ) : (
      <>
        <span className="num">{n}</span> 条
      </>
    );
  const headingLabel = (
    <>
      {day === today && <span className="hs-lg:hidden">{l("今天", "Today")} </span>}
      <time
        dateTime={day}
        className={
          day === today
            ? "text-ui-caption-lg font-normal text-ink-4 hs-lg:text-ui-heading-sm hs-lg:font-semibold hs-lg:text-ink"
            : undefined
        }
      >
        {date}
      </time>
    </>
  );
  return (
    <div className="hs-bleed sticky top-[var(--bar-h)] z-20 bg-daybar hs-lg:mx-0 hs-lg:bg-bg hs-lg:px-0">
      <div className={`relative flex items-center gap-2 hs-lg:h-11 hs-lg:gap-3 ${onToggle ? "h-11" : "h-9"}`}>
        {onToggle && (
          <button
            type="button"
            onClick={onToggle}
            aria-expanded={!collapsed}
            aria-label={collapsed ? l(`展开${date}`, `Expand ${date}`) : l(`收起${date}`, `Collapse ${date}`)}
            className="absolute inset-0 hs-lg:hidden"
          />
        )}
        <h2 className="flex items-center gap-2 whitespace-nowrap text-ui-body-sm font-bold text-ink hs-lg:text-ui-heading-sm hs-lg:font-semibold hs-lg:leading-6">
          {onToggle ? (
            <button type="button" onClick={onToggle} aria-expanded={!collapsed} className="inline-flex items-center gap-2 text-left">
              {headingLabel}
            </button>
          ) : (
            headingLabel
          )}
        </h2>
        <span className="text-ui-caption-lg text-ink-4 hs-lg:hidden">{weekdayLabel(day, english, true)}</span>
        {onToggle && (
          <button
            type="button"
            onClick={onToggle}
            aria-expanded={!collapsed}
            aria-label={collapsed ? l(`展开${date}`, `Expand ${date}`) : l(`收起${date}`, `Collapse ${date}`)}
            className="hidden size-6 place-items-center justify-self-center rounded-full text-ink-4 transition-colors hover:bg-bg-sunk hover:text-ink hs-lg:grid hs-touch:size-11"
          >
            <IconChevronDown size={14} className={`hs-turn ${collapsed ? "-rotate-90" : ""}`} />
          </button>
        )}
        <span className="hidden text-ui-label text-ink-4 hs-lg:inline">
          {weekdayLabel(day, english)}
          {count !== null && (
            <>
              {" · "}
              {items(count)}
            </>
          )}
        </span>
        <span className="ml-auto flex items-center gap-1 text-ui-caption-lg text-ink-4 hs-lg:hidden">
          {asideOnPhone && aside}
          {count !== null && <span>{items(count)}</span>}
          {onToggle && <IconChevronDown size={15} className={`hs-turn ${collapsed ? "-rotate-90" : ""}`} />}
        </span>
        {aside && <span className="ml-auto hidden text-ui-caption text-ink-4 hs-lg:inline">{aside}</span>}
      </div>
    </div>
  );
}

export function TimelineSlot({
  at,
  children,
  dataKey,
}: {
  at: string | null;
  children: ReactNode;
  dataKey?: string;
}) {
  return (
    <li data-card-key={dataKey} className="group/slot hs-bleed hs-lg:mx-0 hs-lg:px-0">
      <div className="grid grid-cols-[minmax(0,1fr)] border-b border-line-soft py-3.5 group-last/slot:border-b-0 hs-lg:grid-cols-[64px_22px_minmax(0,1fr)] hs-lg:border-b-0 hs-lg:py-0 hs-lg:pb-3 hs-lg:group-last/slot:pb-0">
        <time
          dateTime={at ?? undefined}
          className="mono hidden text-ink-3 hs-lg:block hs-lg:pt-[17px] hs-lg:text-ui-caption-lg hs-lg:font-semibold hs-lg:leading-6"
        >
          {beijingTime(at)}
        </time>
        <span aria-hidden="true" className="relative hidden hs-lg:block">
          <span className="absolute -bottom-[41px] left-[10.5px] top-[29px] w-px bg-line-strong group-last/slot:hidden" />
          <span className="absolute left-[7.5px] top-[25.5px] size-[7px] rounded-full bg-accent shadow-[0_0_0_4px_var(--bg)] transition-transform group-hover/slot:scale-[1.15]" />
        </span>
        {children}
      </div>
    </li>
  );
}

const RANK_COLOR = [
  "text-ui-body font-black text-rank-1",
  "text-ui-body font-black text-rank-2",
  "text-ui-body font-black text-rank-3",
];

export function TrendMark({ trend }: { trend: string }) {
  const { l } = useHotspotShell();
  if (trend === "up") return <IconTrendUp size={14} strokeWidth={2.2} className="text-hot" aria-label={l("热度上升", "Rising")} />;
  if (trend === "down") return <IconTrendDown size={14} strokeWidth={2.2} className="text-ink-4" aria-label={l("热度回落", "Cooling")} />;
  if (trend === "new")
    return (
      <span className="rounded-full bg-accent-soft px-1.5 text-ui-micro-8 font-semibold leading-4 text-accent">
        {l("新", "New")}
      </span>
    );
  if (trend === "unknown") return null;
  return <IconMinus size={14} strokeWidth={2.2} className="text-ink-4" aria-label={l("热度持平", "Steady")} />;
}

export function HotTopics({
  entries,
}: {
  entries: Array<{
    rank: number;
    title: string;
    heat: number;
    trend: string;
    storyPublicId: string | null;
    itemId: string | null;
    participants: Array<{ name: string; iconUrl?: string | null; sourceId?: string | null; kind?: string }>;
    participantCount: number;
  }>;
}) {
  const { l, to } = useHotspotShell();
  if (!entries.length) return null;
  return (
    <section
      aria-labelledby="hot-topics"
      className="hs-card relative mb-4 overflow-hidden bg-[radial-gradient(120%_90%_at_100%_0%,var(--hot-soft),transparent_55%)] px-3.5 pb-1 pt-2.5 hs-lg:mb-6 hs-lg:px-5 hs-lg:pb-2 hs-lg:pt-3.5"
    >
      <div className="flex items-center justify-between hs-lg:mb-1">
        <h2 id="hot-topics" className="flex items-center gap-2 text-ui-body-sm font-semibold text-ink">
          <span className="live-dot text-hot" aria-hidden="true" />
          {l("当前热点", "Trending now")}
        </h2>
        <Link
          to={to("/hot")}
          className="group -my-2.5 -mr-1.5 inline-flex h-11 items-center gap-1 px-1.5 text-ui-caption-lg text-ink-3 transition-colors hover:text-accent hs-lg:my-0 hs-lg:mr-0 hs-lg:h-auto hs-lg:px-0 hs-touch:h-11"
        >
          {l("完整榜单", "Full list")} <IconArrowRight size={13} className="transition-transform group-hover:translate-x-0.5" />
        </Link>
      </div>
      <ol>
        {entries.slice(0, 5).map((e, i) => (
          <li key={e.storyPublicId ?? e.itemId ?? e.rank} className={i >= 3 ? "hs-max-sm:hidden" : undefined}>
            <Link
              to={e.storyPublicId ? to(`/story/${e.storyPublicId}`) : e.itemId ? to(`/items/${e.itemId}`) : to("/hot")}
              className="group -mx-2 grid min-h-11 grid-cols-[20px_minmax(0,1fr)_auto] items-center gap-x-3 rounded-tile px-2 py-1.5 transition-colors hover:bg-bg-sunk/70 active:bg-bg-sunk hs-sm:min-h-0 hs-sm:grid-cols-[20px_minmax(0,1fr)_120px_64px_20px] hs-sm:gap-x-4 hs-sm:py-2 hs-touch:min-h-11 hs-dark:hover:bg-bg-muted/40"
            >
              <span className={`num text-center leading-none ${RANK_COLOR[i] ?? "text-ui-body-sm font-bold text-rank-rest"}`}>
                {e.rank}
              </span>
              <span className="line-clamp-1 min-w-0 text-ui-body-sm-plus font-semibold leading-[1.5] text-ink transition-colors group-hover:text-accent hs-lg:text-ui-body-sm">
                {e.title}
              </span>
              <span className="hidden justify-end hs-sm:flex">
                <span className="flex -space-x-1.5">
                  {e.participants
                    .filter((p) => p.kind !== "signal")
                    .slice(0, 4)
                    .map((p, j) => (
                      <span key={`${p.name}-${j}`} className="rounded-full ring-2 ring-surface">
                        <SourceAvatar id={p.sourceId} name={p.name} iconUrl={p.iconUrl} size={20} />
                      </span>
                    ))}
                  {e.participantCount > 4 && (
                    <span className="inline-flex h-5 items-center rounded-full bg-bg-sunk px-1.5 text-ui-micro-8 font-semibold text-ink-3 ring-2 ring-surface">
                      +{e.participantCount - 4}
                    </span>
                  )}
                </span>
              </span>
              <span className="flex items-center justify-end gap-2.5 hs-sm:contents">
                <span className="whitespace-nowrap text-right text-ui-caption-lg text-ink-4" title={l("热度指数", "Heat index")}>
                  <span className="num text-ui-label-lg font-semibold text-ink-2">{Math.round(e.heat)}</span> {l("热度", "heat")}
                </span>
                <span className="flex w-5 justify-center">
                  <TrendMark trend={e.trend} />
                </span>
              </span>
            </Link>
          </li>
        ))}
      </ol>
    </section>
  );
}
