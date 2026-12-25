import { useCallback, useEffect, useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router-dom";
import { ArrowRight, Flame, RefreshCw, Search } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ROUTES, buildHotspotStoryPath } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { TimelineResponse } from "@/services/hotspot/types";
import {
  DevelopmentList,
  EmptyState,
  FeedCard,
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
  beijingDay,
} from "../components";
import { applySeo } from "../seo";
import { useHotspotReadingStore } from "../readingStore";

export default function Home() {
  const navigate = useNavigate();
  const [query, setQuery] = useState("");
  const [data, setData] = useState<TimelineResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [unreadOnly, setUnreadOnly] = useState(false);
  const read = useHotspotReadingStore((state) => state.read);
  const favorites = useHotspotReadingStore((state) => state.favorites);
  const recentSearches = useHotspotReadingStore((state) => state.recentSearches);
  const addRecentSearch = useHotspotReadingStore((state) => state.addRecentSearch);
  const clearRecentSearches = useHotspotReadingStore((state) => state.clearRecentSearches);
  const toggleFavorite = useHotspotReadingStore((state) => state.toggleFavorite);
  const markRead = useHotspotReadingStore((state) => state.markRead);

  const load = useCallback(async (signal?: AbortSignal, refresh = false) => {
    setLoading(true);
    setError(null);
    try {
      const payload = await hotspotPublicApi.timeline({ limit: 20 }, signal, { refresh });
      setData(payload);
    } catch (err) {
      if (signal?.aborted) {
        return;
      }
      setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
    } finally {
      if (!signal?.aborted) {
        setLoading(false);
      }
    }
  }, []);

  useEffect(() => {
    applySeo({
      title: "AI热点",
      description: "AI热点：中文 AI 资讯精选、热点事件、日报周报月报与主题追踪。",
      path: ROUTES.HOTSPOT,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  function submitSearch(event: FormEvent) {
    event.preventDefault();
    const trimmed = query.trim();
    if (trimmed) {
      addRecentSearch(trimmed);
    }
    navigate(trimmed ? `${ROUTES.HOTSPOT_ALL}?q=${encodeURIComponent(trimmed)}` : ROUTES.HOTSPOT_ALL);
  }

  return (
    <PageWidth className="space-y-8">
      <section className="rounded-3xl border border-card-border bg-surface px-5 py-8 sm:px-8 sm:py-10">
        <div className="flex flex-wrap items-center gap-2">
          <Pill tone="accent">编辑精选</Pill>
          <span className="text-ui-sm text-foreground-subtle">每天提前把最值得看的事挑出来</span>
        </div>
        <h1 className="mt-4 text-display-md font-semibold text-foreground sm:text-display-lg">
          AI热点
        </h1>
        <p className="mt-3 max-w-[760px] text-ui-lg leading-relaxed text-foreground-subtle">
          聚合中文与海外 AI 动态，按事件整理来龙去脉，沉淀成可回看的日报、周报和月报。
        </p>
        <form onSubmit={submitSearch} className="mt-6 flex max-w-[var(--container-reading)] gap-2">
          <div className="relative flex-1">
            <Search className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-foreground-subtlest" />
            <Input
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder="搜一搜：OpenAI、Agent、开源模型…"
              aria-label="搜索 AI 热点"
              className="h-10 pl-9"
            />
          </div>
          <Button type="submit" size="default">
            搜索
          </Button>
        </form>
        {recentSearches.length > 0 ? (
          <div className="mt-3 flex flex-wrap items-center gap-1.5">
            <span className="text-ui-sm text-foreground-subtlest">最近搜索</span>
            {recentSearches.map((term) => (
              <button
                key={term}
                type="button"
                onClick={() => {
                  addRecentSearch(term);
                  navigate(`${ROUTES.HOTSPOT_ALL}?q=${encodeURIComponent(term)}`);
                }}
                className="rounded-full bg-muted px-2.5 py-1 text-ui-sm text-foreground-subtle hover:text-foreground"
              >
                {term}
              </button>
            ))}
            <button
              type="button"
              onClick={clearRecentSearches}
              className="text-ui-sm text-foreground-subtlest hover:text-foreground"
            >
              清除
            </button>
          </div>
        ) : null}
      </section>

      {loading ? <PublicLoading label="正在加载今日精选…" /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}

      {!loading && !error && data ? (
        <HomeContent
          data={data}
          readIds={new Set(read.map((entry) => entry.id))}
          favoriteIds={new Set(favorites.map((entry) => entry.id))}
          unreadOnly={unreadOnly}
          onToggleUnreadOnly={() => setUnreadOnly((value) => !value)}
          onRefresh={() => void load(undefined, true)}
          refreshing={loading}
          onToggleFavorite={(item) =>
            toggleFavorite({ id: item.id, title: item.title, sourceName: item.source.name })
          }
          onOpen={(item) => markRead(item.id)}
        />
      ) : null}
    </PageWidth>
  );
}

export function HomeContent({
  data,
  readIds,
  favoriteIds,
  unreadOnly = false,
  onToggleUnreadOnly,
  onRefresh,
  refreshing = false,
  onToggleFavorite,
  onOpen,
}: {
  data: TimelineResponse;
  readIds?: ReadonlySet<string>;
  favoriteIds?: ReadonlySet<string>;
  unreadOnly?: boolean;
  onToggleUnreadOnly?: () => void;
  onRefresh?: () => void;
  refreshing?: boolean;
  onToggleFavorite?: (item: TimelineResponse["cards"][number]["item"]) => void;
  onOpen?: (item: TimelineResponse["cards"][number]["item"]) => void;
}) {
  const visibleCards = unreadOnly && readIds
    ? data.cards.filter(
        (card) =>
          !readIds.has(card.item.id) ||
          (card.developments ?? []).some((item) => !readIds.has(item.id))
      )
    : data.cards;
  const grouped = new Map<string, TimelineResponse["cards"]>();
  for (const card of visibleCards) {
    const day = beijingDay(card.anchorAt) || "最新";
    const list = grouped.get(day) ?? [];
    list.push(card);
    grouped.set(day, list);
  }
  return (
    <>
          {data.hot && data.hot.length > 0 ? (
            <section>
              <div className="mb-3 flex items-center justify-between">
                <h2 className="flex items-center gap-2 text-display-sm font-semibold text-foreground">
                  <Flame className="size-5 text-warning" />
                  正在升温
                </h2>
                <Link
                  to={ROUTES.HOTSPOT_HOT}
                  className="text-ui-caption text-action hover:underline"
                >
                  查看热点榜
                </Link>
              </div>
              <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                {data.hot.slice(0, 6).map((entry) => (
                  <Link
                    key={`${entry.rank}-${entry.storyPublicId ?? entry.itemId}`}
                    to={
                      entry.storyPublicId
                        ? buildHotspotStoryPath(entry.storyPublicId)
                        : `/hotspot/items/${entry.itemId}`
                    }
                    className="rounded-xl border border-card-border bg-surface p-4 transition-colors hover:border-border-hover"
                  >
                    <div className="flex items-center justify-between text-ui-sm text-foreground-subtle">
                      <span className="font-semibold text-warning">#{entry.rank}</span>
                      <span>{entry.participantCount} 个参与来源</span>
                    </div>
                    <p className="mt-2 text-ui-base font-semibold leading-snug text-foreground">
                      {entry.title}
                    </p>
                  </Link>
                ))}
              </div>
            </section>
          ) : null}

          <section>
            <div className="mb-4 flex items-center justify-between">
              <h2 className="text-display-sm font-semibold text-foreground">最新精选</h2>
              <div className="flex items-center gap-3">
                {onToggleUnreadOnly ? (
                  <button
                    type="button"
                    aria-pressed={unreadOnly}
                    onClick={onToggleUnreadOnly}
                    className={
                      unreadOnly
                        ? "rounded-full bg-action px-3 py-1 text-ui-sm font-semibold text-text-on-accent"
                        : "rounded-full bg-muted px-3 py-1 text-ui-sm text-foreground-subtle hover:text-foreground"
                    }
                  >
                    只看未读
                  </button>
                ) : null}
                {onRefresh ? (
                  <button
                    type="button"
                    disabled={refreshing}
                    onClick={onRefresh}
                    className="flex items-center gap-1 rounded-full bg-muted px-3 py-1 text-ui-sm text-foreground-subtle hover:text-foreground disabled:cursor-not-allowed disabled:opacity-50"
                  >
                    <RefreshCw className={refreshing ? "size-3.5 animate-spin" : "size-3.5"} />
                    刷新
                  </button>
                ) : null}
                <Link
                  to={ROUTES.HOTSPOT_ALL}
                  className="inline-flex items-center gap-1 text-ui-caption text-action hover:underline"
                >
                  全部动态
                  <ArrowRight className="size-3.5" />
                </Link>
              </div>
            </div>
            {visibleCards.length === 0 ? (
              <EmptyState
                text={
                  unreadOnly && data.cards.length > 0
                    ? "精选内容都已读完，取消「只看未读」可以回看全部。"
                    : "还没有已发布的精选内容，先去信源页配置采集后再回来。"
                }
              />
            ) : (
              <div className="space-y-8">
                {Array.from(grouped.entries()).map(([day, cards]) => (
                  <div key={day}>
                    <div className="mb-3 flex items-center gap-2">
                      <h3 className="text-ui-caption font-semibold text-foreground-subtle">
                        {day}
                      </h3>
                      <span className="text-ui-sm text-foreground-subtlest">
                        {data.dayCounts?.[day] ?? cards.length} 条
                      </span>
                    </div>
                    <div className="space-y-3">
                      {cards.map((card) => (
                        <div key={card.key}>
                          <FeedCard
                            item={card.item}
                            read={readIds?.has(card.item.id) ?? false}
                            favorite={favoriteIds?.has(card.item.id) ?? false}
                            onToggleFavorite={onToggleFavorite}
                            onOpen={onOpen}
                          />
                          {card.group && card.group.additionalSourceCount > 0 ? (
                            <p className="mt-2 pl-1 text-ui-sm text-foreground-subtle">
                              同一事实共有 {card.group.reportCount} 篇公开报道，另外{" "}
                              {card.group.additionalSourceCount} 家也报道了
                            </p>
                          ) : null}
                          <DevelopmentList items={card.developments ?? []} />
                        </div>
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </section>
    </>
  );
}
