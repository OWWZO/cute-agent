// 精选 home, adapted from AIHOT routes/home.tsx + features/feed/Timeline.tsx (MIT).
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { TimelineResponse } from "@/services/hotspot/types";
import {
  DayHeader,
  FeedCard,
  HotTopics,
  PublicError,
  PublicLoading,
  TimelineSlot,
  beijingDay,
} from "../components";
import { applySeo } from "../seo";
import { useHotspotReadingStore } from "../readingStore";
import { useHotspotShell } from "../shell/context";
import { ActiveFilters, CategoryTabs, FeedBar, SearchField, TagClear } from "../shell/Filters";
import { EmptyState, ToggleChip } from "../shell/ui";
import { Collapsible, CollapsibleContent } from "@/components/ui/collapsible";
import { RequestGate } from "../interaction";

const AUTO_BATCHES = 3;

export default function Home() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { l, to } = useHotspotShell();
  const channel = searchParams.get("channel") ?? "all";
  const category = searchParams.get("category");
  const tag = searchParams.get("tag");
  const q = searchParams.get("q");
  const [data, setData] = useState<TimelineResponse | null>(null);
  const [dataKey, setDataKey] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const gateRef = useRef(new RequestGate());
  const queryKey = `${channel}|${category ?? ""}|${tag ?? ""}`;
  const [unreadOnly, setUnreadOnly] = useState(false);
  const read = useHotspotReadingStore((state) => state.read);
  const favorites = useHotspotReadingStore((state) => state.favorites);
  const toggleFavorite = useHotspotReadingStore((state) => state.toggleFavorite);
  const markRead = useHotspotReadingStore((state) => state.markRead);

  const load = useCallback(
    async (refresh = false) => {
      // 新查询使旧首屏/刷新失效：旧完成回调（含 finally）无权改当前状态。
      const ticket = gateRef.current.begin();
      setLoading(true);
      setError(null);
      try {
        const payload = await hotspotPublicApi.timeline(
          {
            channel: channel === "all" ? undefined : channel,
            category: category ?? undefined,
            tag: tag ?? undefined,
            limit: 20,
          },
          ticket.signal,
          { refresh }
        );
        if (!gateRef.current.isCurrent(ticket)) return;
        setData(payload);
        setDataKey(queryKey);
      } catch (err) {
        if (!gateRef.current.isCurrent(ticket)) return;
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (gateRef.current.finish(ticket)) setLoading(false);
      }
    },
    [channel, category, tag, queryKey]
  );

  useEffect(() => {
    if (q && q.trim()) {
      navigate(`${to("/all")}?${searchParams.toString()}`, { replace: true });
      return;
    }
    applySeo({
      title: "AI热点",
      description: "AI热点：中文 AI 资讯精选、热点事件、日报周报月报与主题追踪。",
      path: ROUTES.HOTSPOT,
    });
    void load();
    const onRefresh = () => void load(true);
    window.addEventListener("hotspot:refresh", onRefresh);
    return () => {
      gateRef.current.invalidate();
      window.removeEventListener("hotspot:refresh", onRefresh);
    };
  }, [load, navigate, q, searchParams, to]);

  const sameData = data !== null && dataKey === queryKey ? data : null;
  const dateLine = new Intl.DateTimeFormat("zh-CN", { month: "long", day: "numeric", weekday: "long" }).format(new Date());

  return (
    <div className="pb-6">
      <FeedBar base="/" category={category} channel={channel} />
      <ActiveFilters base="/" category={category} channel={channel} tag={tag} />

      <div className="hidden pb-2 pt-1 hs-lg:block">
        <div className="flex flex-wrap items-end justify-between gap-4">
          <div>
            <h1 className="text-display-md font-semibold leading-tight text-foreground">
              {tag ? `#${tag}` : l("精选", "Top Picks")}
            </h1>
            <p className="mt-2 text-ui-base text-foreground-subtle">
              {l("为你筛选的 AI 前沿动态 · ", "Curated AI intelligence · ")}
              {dateLine}
            </p>
          </div>
          <SearchField
            keep={{
              channel: channel === "all" ? null : channel,
              category,
              tag,
            }}
          />
        </div>
        <div className="mt-5 flex items-center gap-3">
          <CategoryTabs base="/" category={category} channel={channel} layoutId="home-cat-desk" className="min-w-0" />
          {tag && <TagClear base="/" tag={tag} />}
        </div>
      </div>

      {loading && !sameData ? <PublicLoading label={l("正在加载今日精选…", "Loading today's picks…")} /> : null}
      {error && !sameData ? <PublicError message={error} onRetry={() => void load()} /> : null}
      {sameData ? (
        <p role="status" aria-live="polite" className="mt-2 flex h-5 items-center gap-3 text-ui-sm text-foreground-subtle">
          {error ? (
            <>
              <span>{l("刷新失败，仍显示上次内容", "Refresh failed, showing previous content")}</span>
              <button type="button" onClick={() => void load(true)} className="hs-press font-normal text-action hover:underline">
                {l("重试", "Retry")}
              </button>
            </>
          ) : loading ? (
            l("正在更新…", "Updating…")
          ) : null}
        </p>
      ) : null}

      {sameData ? (
        <div aria-busy={loading || undefined} className="mt-1 hs-lg:mt-2 hs-side:grid hs-side:grid-cols-[minmax(0,1fr)_300px] hs-side:items-start hs-side:gap-8">
          <div className="min-w-0">
            <HomeContent
              data={sameData}
              queryKey={queryKey}
              filters={{ channel, category, tag }}
              readIds={new Set(read.map((entry) => entry.id))}
              favoriteIds={new Set(favorites.map((entry) => entry.id))}
              unreadOnly={unreadOnly}
              onToggleUnreadOnly={() => setUnreadOnly((value) => !value)}
              onToggleFavorite={(item) =>
                toggleFavorite({ id: item.id, title: item.title, sourceName: item.source.name })
              }
              onOpen={(item) => markRead(item.id)}
            />
          </div>
          {initialHot(sameData).length > 0 && (
            <aside className="sticky top-8 hidden space-y-4 hs-side:block">
              <HotTopics entries={initialHot(sameData)} compact />
            </aside>
          )}
        </div>
      ) : null}
    </div>
  );
}

function initialHot(data: TimelineResponse) {
  return data.hot ?? [];
}

export function HomeContent({
  data: initial,
  queryKey,
  filters,
  readIds,
  favoriteIds,
  unreadOnly = false,
  onToggleUnreadOnly,
  onToggleFavorite,
  onOpen,
}: {
  data: TimelineResponse;
  queryKey?: string;
  filters?: { channel: string; category: string | null; tag: string | null };
  readIds?: ReadonlySet<string>;
  favoriteIds?: ReadonlySet<string>;
  unreadOnly?: boolean;
  onToggleUnreadOnly?: () => void;
  onRefresh?: () => void;
  refreshing?: boolean;
  onToggleFavorite?: (item: TimelineResponse["cards"][number]["item"]) => void;
  onOpen?: (item: TimelineResponse["cards"][number]["item"]) => void;
}) {
  const { l } = useHotspotShell();
  const [cards, setCards] = useState(initial.cards);
  const [nextCursor, setNextCursor] = useState(initial.nextCursor);
  const [dayCounts, setDayCounts] = useState(initial.dayCounts ?? {});
  const [collapsed, setCollapsed] = useState<string[]>([]);
  const [batches, setBatches] = useState(1);
  const [loadingMore, setLoadingMore] = useState(false);
  const [loadError, setLoadError] = useState(false);
  const requestRef = useRef<AbortController | null>(null);
  const sentinel = useRef<HTMLDivElement>(null);
  const seenQueryKey = useRef(queryKey);
  const generationRef = useRef(0);

  useEffect(() => {
    // 新首屏到达使在途翻页失效，旧页不得写入新结果。
    generationRef.current += 1;
    requestRef.current?.abort();
    requestRef.current = null;
    setLoadingMore(false);
    setLoadError(false);
    setCards(initial.cards);
    setNextCursor(initial.nextCursor);
    setDayCounts(initial.dayCounts ?? {});
    setBatches(1);
    // 同条件刷新保留日期折叠状态；换条件才重置。
    if (seenQueryKey.current !== queryKey) {
      seenQueryKey.current = queryKey;
      setCollapsed([]);
    }
  }, [initial, queryKey]);

  const filterChannel = filters?.channel;
  const filterCategory = filters?.category;
  const filterTag = filters?.tag;
  const loadMore = useCallback(async () => {
    if (!nextCursor || requestRef.current) return;
    const generation = generationRef.current;
    const controller = new AbortController();
    requestRef.current = controller;
    setLoadingMore(true);
    setLoadError(false);
    try {
      const page = await hotspotPublicApi.timeline(
        {
          channel: filterChannel && filterChannel !== "all" ? filterChannel : undefined,
          category: filterCategory ?? undefined,
          tag: filterTag ?? undefined,
          cursor: nextCursor,
          limit: 20,
        },
        controller.signal
      );
      if (controller.signal.aborted || generation !== generationRef.current) return;
      setCards((prev) => {
        const seen = new Set(prev.map((c) => c.key));
        return [...prev, ...page.cards.filter((c) => !seen.has(c.key))];
      });
      setNextCursor(page.nextCursor);
      setDayCounts((prev) => ({ ...prev, ...(page.dayCounts ?? {}) }));
      setBatches((b) => b + 1);
    } catch {
      if (!controller.signal.aborted && generation === generationRef.current) setLoadError(true);
    } finally {
      if (requestRef.current === controller) {
        requestRef.current = null;
        setLoadingMore(false);
      }
    }
  }, [nextCursor, filterChannel, filterCategory, filterTag]);

  useEffect(() => () => requestRef.current?.abort(), []);

  useEffect(() => {
    const el = sentinel.current;
    if (!el || !nextCursor || batches >= AUTO_BATCHES) return;
    const io = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting)) void loadMore();
      },
      { rootMargin: "900px 0px" }
    );
    io.observe(el);
    return () => io.disconnect();
  }, [nextCursor, batches, loadMore]);

  const visibleCards = useMemo(
    () =>
      unreadOnly && readIds
        ? cards.filter(
            (card) =>
              !readIds.has(card.item.id) ||
              (card.developments ?? []).some((item) => !readIds.has(item.id))
          )
        : cards,
    [cards, unreadOnly, readIds]
  );
  const grouped = useMemo(() => {
    const map = new Map<string, TimelineResponse["cards"]>();
    for (const card of visibleCards) {
      const day = beijingDay(card.anchorAt) || beijingDay(new Date().toISOString());
      const list = map.get(day) ?? [];
      list.push(card);
      map.set(day, list);
    }
    return [...map.entries()];
  }, [visibleCards]);
  const today = beijingDay(new Date().toISOString());

  const unreadToggle = onToggleUnreadOnly ? (
    <ToggleChip on={unreadOnly} onToggle={onToggleUnreadOnly}>
      {l("只看未读", "Unread only")}
    </ToggleChip>
  ) : null;

  return (
    <>
      {initial.hot && initial.hot.length > 0 ? <div className="hs-side:hidden"><HotTopics entries={initial.hot} /></div> : null}
      <div className="relative">
        {grouped.length === 0 && <div className="mb-2 flex justify-end">{unreadToggle}</div>}
        {grouped.length === 0 && !loadingMore && (
          <div className="hs-lg:hs-card">
            {unreadOnly ? (
              nextCursor ? (
                <EmptyState title={l("这批精选都读过了", "You've read all of these")}>
                  {loadError
                    ? l("加载更早内容失败，点下方重试按钮继续查看。", "Couldn't load older picks. Try again below.")
                    : l("点下方“加载更多”，继续看更早的未读精选。", "Use “Load more” below for older unread picks.")}
                </EmptyState>
              ) : (
                <EmptyState title={l("没有未读的精选内容", "No unread top picks")}>
                  {l("关掉「只看未读」可以看到全部内容。", "Turn off “Unread only” to see everything.")}
                </EmptyState>
              )
            ) : (
              <EmptyState title={l("这个筛选下还没有精选内容", "No top picks match this filter yet")}>
                {l("换个类别看看，或者去全部动态里找找。", "Try another category, or browse All News.")}
              </EmptyState>
            )}
          </div>
        )}
        {grouped.map(([day, dayCards], dayIndex) => {
          const isCollapsed = collapsed.includes(day);
          const count = unreadOnly ? dayCards.length : dayCounts[day] ?? dayCards.length;
          return (
            <section key={day} aria-label={day} className="mb-6">
              <DayHeader
                day={day}
                today={today}
                count={count}
                collapsed={isCollapsed}
                onToggle={() =>
                  setCollapsed((prev) => (prev.includes(day) ? prev.filter((d) => d !== day) : [...prev, day]))
                }
                aside={dayIndex === 0 ? unreadToggle : undefined}
                asideOnPhone={false}
              />
              <Collapsible open={!isCollapsed}>
                <CollapsibleContent>
                <ol className="space-y-3">
                  {dayCards.map((card) => (
                    <TimelineSlot key={card.key} dataKey={card.key} at={card.anchorAt}>
                      <FeedCard
                        item={card.item}
                        group={card.group}
                        developments={card.developments ?? []}
                        read={readIds?.has(card.item.id) ?? false}
                        favorite={favoriteIds?.has(card.item.id) ?? false}
                        onToggleFavorite={onToggleFavorite}
                        onOpen={onOpen}
                        at={card.anchorAt}
                      />
                    </TimelineSlot>
                  ))}
                </ol>
                </CollapsibleContent>
              </Collapsible>
            </section>
          );
        })}
        <div ref={sentinel} aria-hidden="true" />
        <div className="flex min-h-[84px] items-center justify-center">
          {loadingMore ? (
            <span className="anim-fade-in inline-flex items-center gap-2 text-ui-sm text-foreground-subtle">
              <span className="live-dot text-action" aria-hidden="true" /> {l("加载中…", "Loading…")}
            </span>
          ) : loadError ? (
            <button
              type="button"
              onClick={() => void loadMore()}
              className="anim-fade-in hs-press h-11 rounded-full border border-danger/30/30 px-4 text-ui-caption text-danger hover:bg-danger-soft hs-lg:h-9 hs-touch:h-11"
            >
              {l("加载失败，重试", "Couldn't load. Retry")}
            </button>
          ) : nextCursor ? (
            batches >= AUTO_BATCHES && (
              <button
                type="button"
                onClick={() => void loadMore()}
                className="anim-fade-in hs-press h-11 rounded-full border border-line-strong bg-card px-5 text-ui-caption font-normal text-foreground hover:border-line-strong hover:text-foreground hs-lg:h-9 hs-touch:h-11"
              >
                {l("加载更多", "Load more")}
              </button>
            )
          ) : (
            visibleCards.length > 0 && (
              <span className="text-ui-caption text-foreground-subtle">{l("已经到底了", "That's everything")}</span>
            )
          )}
        </div>
      </div>
    </>
  );
}
