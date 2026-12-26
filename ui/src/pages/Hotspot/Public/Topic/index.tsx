// One topic: header, module blocks, day-grouped top picks, pagination.
// Adapted from AIHOT routes/topic.tsx (MIT). Feed cards come from
// ../components (FeedCard/ReadingGroup, parent-owned).
import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import { Link, useParams } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { FeedItemSummary, TopicPage as TopicPageModel } from "@/services/hotspot/types";
import { FeedCard, ReadingGroup } from "../components";
import { BackLink, PhoneBar } from "../shell/shell";
import { BrandMark, EmptyState } from "../shell/ui";
import { IconChevronRight } from "../shell/icons";
import { useHotspotReadingStore } from "../readingStore";
import {
  ErrorState,
  LoadingState,
  beijingDate,
  monthDay,
  monthDayTime,
  todayBeijing,
  useShellSafe,
  weekdayLong,
} from "../Reports/shared";
import { applySeo } from "../seo";

/**
 * Topic modules are site-pack data with no typed contract in cute; render the
 * shapes that can be recognised (titled blocks of titled entries, string
 * lists) and skip the rest rather than inventing fields.
 */
function ModuleBlocks({ modules }: { modules: Record<string, unknown> }) {
  const { to } = useShellSafe();
  const blocks: ReactNode[] = [];
  for (const [key, value] of Object.entries(modules ?? {})) {
    if (!value || typeof value !== "object") continue;
    const record = value as Record<string, unknown>;
    const title =
      typeof record.title === "string" ? record.title : typeof record.name === "string" ? record.name : null;
    const rawItems = Array.isArray(record.items)
      ? record.items
      : Array.isArray(record.entries)
        ? record.entries
        : Array.isArray(value)
          ? (value as unknown[])
          : null;
    if (!rawItems || rawItems.length === 0) continue;
    const entries = rawItems
      .map((item) => {
        if (typeof item === "string") return { title: item, href: null as string | null, note: null as string | null };
        if (!item || typeof item !== "object") return null;
        const entry = item as Record<string, unknown>;
        const entryTitle = typeof entry.title === "string" ? entry.title : typeof entry.name === "string" ? entry.name : null;
        if (!entryTitle) return null;
        const href =
          typeof entry.itemId === "string"
            ? to(`/items/${entry.itemId}`)
            : typeof entry.id === "string"
              ? to(`/items/${entry.id}`)
              : typeof entry.href === "string" && entry.href.startsWith("/")
                ? to(entry.href)
                : null;
        const note =
          typeof entry.summary === "string" ? entry.summary : typeof entry.note === "string" ? entry.note : null;
        return { title: entryTitle, href, note };
      })
      .filter((entry): entry is { title: string; href: string | null; note: string | null } => !!entry);
    if (entries.length === 0) continue;
    blocks.push(
      <section key={key} className="hs-card mb-8 p-5">
        {title && <h2 className="text-ui-lg font-bold text-foreground">{title}</h2>}
        <ul className={title ? "mt-3" : ""}>
          {entries.map((entry, i) => (
            <li key={i} className="border-b border-line/60 py-2.5 last:border-b-0">
              {entry.href ? (
                <Link to={entry.href} className="text-ui-base font-normal text-foreground transition-colors hover:text-action">
                  {entry.title}
                </Link>
              ) : (
                <span className="text-ui-base font-normal text-foreground">{entry.title}</span>
              )}
              {entry.note && <p className="mt-0.5 line-clamp-2 text-ui-caption leading-relaxed text-foreground-subtle">{entry.note}</p>}
            </li>
          ))}
        </ul>
      </section>
    );
  }
  return <>{blocks}</>;
}

function Pagination({
  page,
  pageCount,
  href,
}: {
  page: number;
  pageCount: number;
  href: (p: number) => string;
}) {
  const { l } = useShellSafe();
  if (pageCount <= 1) return null;
  const pages = [
    ...new Set(
      [1, pageCount, page - 2, page - 1, page, page + 1, page + 2].filter((p) => p >= 1 && p <= pageCount)
    ),
  ].sort((a, b) => a - b);
  const btn = "inline-flex h-9 min-w-9 items-center justify-center rounded-full px-2.5 transition-colors hs-touch:h-11 hs-touch:min-w-11";
  const edge =
    "h-11 border border-line-strong bg-card px-5 text-ui-base text-foreground active:bg-surface-sunken hs-lg:h-9 hs-touch:h-11 hs-lg:px-3 hs-lg:text-ui-caption hs-lg:text-foreground-subtle hs-lg:hover:border-line-strong hs-lg:hover:text-foreground";
  return (
    <nav aria-label={l("分页", "Pages")} className="mt-6 flex flex-wrap items-center justify-center gap-3 hs-lg:gap-1">
      {page > 1 && (
        <Link to={href(page - 1)} className={`${btn} ${edge}`}>
          {l("上一页", "Previous")}
        </Link>
      )}
      <span className="num px-1 text-ui-caption text-foreground-subtle hs-lg:hidden">
        {page} / {pageCount}
      </span>
      {pages.map((p, i) => (
        <span key={p} className="hidden items-center gap-1 hs-lg:flex">
          {i > 0 && p - pages[i - 1]! > 1 && <span className="px-0.5 text-foreground-subtle">…</span>}
          <Link
            to={href(p)}
            aria-current={p === page ? "page" : undefined}
            className={`num ${btn} text-ui-caption ${p === page ? "bg-foreground font-semibold text-background-alt" : "text-foreground-subtle hover:bg-surface-sunken hover:text-foreground"}`}
          >
            {p}
          </Link>
        </span>
      ))}
      {page < pageCount && (
        <Link to={href(page + 1)} className={`${btn} ${edge} gap-0.5`}>
          {l("下一页", "Next")} <IconChevronRight size={14} />
        </Link>
      )}
    </nav>
  );
}

export default function Topic() {
  const { slug, page: pageParam } = useParams<{ slug: string; page?: string }>();
  const page = Math.max(1, Number(pageParam ?? "1") || 1);
  const { english, l, to } = useShellSafe();
  const [data, setData] = useState<TopicPageModel | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const favorites = useHotspotReadingStore((s) => s.favorites);
  const read = useHotspotReadingStore((s) => s.read);
  const toggleFavorite = useHotspotReadingStore((s) => s.toggleFavorite);
  const markRead = useHotspotReadingStore((s) => s.markRead);
  const favoriteIds = useMemo(() => new Set(favorites.map((f) => f.id)), [favorites]);
  const readIds = useMemo(() => new Set(read.map((r) => r.id)), [read]);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      if (!slug) {
        setError(l("主题不存在", "Topic not found"));
        setLoading(false);
        return;
      }
      setLoading(true);
      setError(null);
      try {
        setData(await hotspotPublicApi.topic(slug, page, signal));
      } catch (err) {
        if (signal?.aborted) return;
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [l, page, slug]
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    applySeo({
      title: data?.topic.name ?? l("主题", "Topic"),
      description: data?.topic.definition,
      path: slug ? to(page > 1 ? `/topics/${slug}/page/${page}` : `/topics/${slug}`) : to("/topics"),
      noindex: data ? !data.topic.indexable || page > 1 : undefined,
    });
  }, [data, l, page, slug, to]);

  if (loading) {
    return (
      <div className="pb-6">
        <PhoneBar back={{ to: "/topics", zh: "主题", en: "Topics" }} title={l("主题", "Topic")} />
        <LoadingState label={l("正在加载主题…", "Loading topic…")} />
      </div>
    );
  }
  if (error || !data || !slug) {
    return (
      <div className="pb-6">
        <PhoneBar back={{ to: "/topics", zh: "主题", en: "Topics" }} title={l("主题", "Topic")} />
        <ErrorState message={error || l("主题不存在", "Topic not found")} onRetry={() => void load()} />
      </div>
    );
  }

  const { topic, items, pageCount, pageSize } = data;
  const href = (p: number) => to(p <= 1 ? `/topics/${slug}` : `/topics/${slug}/page/${p}`);
  const first = (data.page - 1) * pageSize + 1;
  const last = first + items.length - 1;
  const today = todayBeijing();

  // Day-grouped runs, in the list's own order (AIHOT DayList).
  const days: Array<{ day: string; entries: Array<{ item: FeedItemSummary; rowIndex: number }> }> = [];
  items.forEach((item, i) => {
    const at = data.rows?.[i]?.anchorAt ?? item.timelineAt ?? item.publishedAt;
    const day = at ? beijingDate(at) : today;
    const run = days.at(-1);
    if (run?.day === day) run.entries.push({ item, rowIndex: i });
    else days.push({ day, entries: [{ item, rowIndex: i }] });
  });

  return (
    <div className="pb-6">
      <PhoneBar back={{ to: "/topics", zh: "主题", en: "Topics" }} title={topic.name} />
      <BackLink to="/topics" zh="返回主题" en="Back to Topics" />
      <header className="flex flex-wrap items-end justify-between gap-x-6 gap-y-2 pb-5 pt-3 hs-lg:pt-1">
        <div className="min-w-0 max-w-[760px]">
          <p className="text-ui-caption font-semibold tracking-[0.08em] text-action">
            {topic.groupName ?? topic.group}
          </p>
          <h1
            data-page-title=""
            className="mt-1.5 flex items-center gap-3 text-display-sm font-bold leading-[1.3] tracking-[-0.01em] text-foreground hs-lg:text-display-sm"
          >
            {topic.brand && <BrandMark brand={topic.brand} size={34} />}
            <span>
              {english ? (
                topic.name
              ) : (
                <>
                  {topic.name} <span className="whitespace-nowrap font-semibold text-foreground-subtle">最新动态</span>
                </>
              )}
            </span>
          </h1>
          <p className="mt-1.5 text-pretty text-ui-caption leading-relaxed text-foreground-subtle">{topic.definition}</p>
          <p className="mt-2.5 flex flex-wrap gap-x-4 gap-y-1 text-ui-sm text-foreground-subtle">
            <span>
              <span className="num font-semibold text-foreground">
                {topic.total.toLocaleString(english ? "en-US" : "zh-CN")}
              </span>{" "}
              {english ? (topic.total === 1 ? "top pick" : "top picks") : "条精选"}
            </span>
            <span>
              {english ? (
                <>
                  <span className="num font-semibold text-foreground">{topic.recent.toLocaleString("en-US")}</span> in
                  the last 30 days
                </>
              ) : (
                <>
                  近 30 天 <span className="num font-semibold text-foreground">{topic.recent.toLocaleString("zh-CN")}</span> 条
                </>
              )}
            </span>
            <span>
              {english ? (
                <>
                  <span className="num font-semibold text-foreground">
                    {(topic.poolTotal ?? topic.total).toLocaleString("en-US")}
                  </span>{" "}
                  {(topic.poolTotal ?? topic.total) === 1 ? "item" : "items"} total
                </>
              ) : (
                <>
                  共收录{" "}
                  <span className="num font-semibold text-foreground">
                    {(topic.poolTotal ?? topic.total).toLocaleString("zh-CN")}
                  </span>{" "}
                  条
                </>
              )}
            </span>
          </p>
        </div>
        <div className="flex items-center gap-4 text-ui-caption text-foreground-subtle">
          {topic.latest && (
            <span>
              {english ? (
                <>
                  Updated{" "}
                  <time dateTime={topic.latest.at} className="num">
                    {monthDayTime(topic.latest.at, true)}
                  </time>{" "}
                  GMT+8
                </>
              ) : (
                <>
                  <time dateTime={topic.latest.at} className="num">
                    {monthDayTime(topic.latest.at, false)}
                  </time>{" "}
                  更新
                </>
              )}
            </span>
          )}
        </div>
      </header>

      <ModuleBlocks modules={data.modules} />

      <h2 className="sr-only">
        {data.page === 1
          ? l(`${topic.name}的精选`, `Top picks on ${topic.name}`)
          : l(`精选归档 · 第 ${data.page} 页`, `Top picks archive · Page ${data.page}`)}
      </h2>
      {items.length === 0 ? (
        <div className="hs-lg:hs-card">
          <EmptyState title={l("这个主题暂时还没有精选内容", "No top picks on this topic yet")} />
        </div>
      ) : (
        <div>
          {days.map(({ day, entries }, dayIndex) => (
            <section key={`${day}:${dayIndex}`} aria-label={day}>
              <div className="hs-bleed sticky top-[var(--bar-h)] z-20 bg-surface-sunken hs-lg:mx-0 hs-lg:bg-background-alt hs-lg:px-0">
                <div className="flex h-9 items-center gap-2 hs-lg:h-11 hs-lg:gap-3">
                  <h3 className="flex items-center gap-2 whitespace-nowrap text-ui-base font-bold text-foreground hs-lg:text-ui-xl hs-lg:font-semibold hs-lg:leading-6">
                    {day === today && <span className="hs-lg:hidden">{l("今天", "Today")} </span>}
                    <time
                      dateTime={day}
                      className={
                        day === today
                          ? "text-ui-sm font-normal text-foreground-subtle hs-lg:text-ui-xl hs-lg:font-semibold hs-lg:text-foreground"
                          : undefined
                      }
                    >
                      {monthDay(day, english)}
                    </time>
                    <span className="text-ui-caption font-normal text-foreground-subtle">{weekdayLong(day, english)}</span>
                  </h3>
                  {dayIndex === 0 && (
                    <span className="num ml-auto whitespace-nowrap text-ui-caption text-foreground-subtle">
                      {english ? (
                        <>
                          Items {first.toLocaleString("en-US")}–{last.toLocaleString("en-US")}
                          <span className="hidden hs-sm:inline"> of {topic.total.toLocaleString("en-US")}</span>
                        </>
                      ) : (
                        <>
                          第 {first}–{last} 条
                          <span className="hidden hs-sm:inline"> · 共 {topic.total.toLocaleString("zh-CN")} 条</span>
                        </>
                      )}
                    </span>
                  )}
                </div>
              </div>
              <div className="space-y-3 hs-lg:pt-1">
                {entries.map(({ item, rowIndex }) => {
                  const row = data.rows?.[rowIndex];
                  return (
                    <div key={item.id}>
                      <FeedCard
                        item={item}
                        compact
                        read={readIds.has(item.id)}
                        favorite={favoriteIds.has(item.id)}
                        onToggleFavorite={(entry) =>
                          toggleFavorite({ id: entry.id, title: entry.title, sourceName: entry.source.name })
                        }
                        onOpen={(entry) => markRead(entry.id)}
                      />
                      <ReadingGroup
                        group={row?.group ?? item.group}
                        developments={row?.developments ?? item.developments ?? []}
                        parentId={item.id}
                      />
                    </div>
                  );
                })}
              </div>
            </section>
          ))}
        </div>
      )}
      <Pagination page={data.page} pageCount={pageCount} href={href} />
    </div>
  );
}
