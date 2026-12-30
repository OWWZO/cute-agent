// 全部动态, adapted from AIHOT routes/all.tsx + features/feed/DayList.tsx (MIT).
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { ROUTES } from "@/router/routes";
import { hotspotPublicApi, PublicApiError } from "@/services/hotspot/publicApi";
import type { PoolResponse } from "@/services/hotspot/types";
import {
  DayHeader,
  FeedCard,
  PublicError,
  PublicLoading,
  TimelineSlot,
  beijingDay,
  beijingTime,
} from "../components";
import { applySeo } from "../seo";
import { useHotspotReadingStore } from "../readingStore";
import { useHotspotShell } from "../shell/context";
import { IconSearch } from "../shell/icons";
import {
  ActiveFilters,
  CategoryTabs,
  FeedBar,
  FilterButton,
  Pagination,
  SearchField,
  TagClear,
} from "../shell/Filters";
import { openSearch } from "../shell/SearchOverlay";
import { PhoneBar } from "../shell/shell";
import { EmptyState, PillTabs } from "../shell/ui";
import { RequestGate } from "../interaction";

export default function All() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { l, to } = useHotspotShell();
  const [data, setData] = useState<PoolResponse | null>(null);
  const [dataKey, setDataKey] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const gateRef = useRef(new RequestGate());

  const channel = searchParams.get("channel") ?? "all";
  const category = searchParams.get("category");
  const tag = searchParams.get("tag");
  const q = searchParams.get("q") ?? "";
  const tab = searchParams.get("tab") === "relevance" ? "relevance" : "time";
  const page = Math.max(1, Number(searchParams.get("page") ?? "1") || 1);
  const read = useHotspotReadingStore((state) => state.read);
  const favorites = useHotspotReadingStore((state) => state.favorites);
  const addRecentSearch = useHotspotReadingStore((state) => state.addRecentSearch);
  const toggleFavorite = useHotspotReadingStore((state) => state.toggleFavorite);
  const markRead = useHotspotReadingStore((state) => state.markRead);

  const queryKey = `${channel}|${category ?? ""}|${tag ?? ""}|${q}|${tab}|${page}`;
  const load = useCallback(
    async (refresh = false) => {
      // 新查询使旧首屏/刷新失效：旧完成回调（含 finally）无权改当前状态。
      const ticket = gateRef.current.begin();
      setLoading(true);
      setError(null);
      try {
        const payload = await hotspotPublicApi.pool(
          {
            channel,
            category: category ?? undefined,
            tag: tag ?? undefined,
            q: q || undefined,
            tab,
            page,
          },
          ticket.signal,
          { refresh }
        );
        if (!gateRef.current.isCurrent(ticket)) return;
        setData(payload);
        setDataKey(queryKey);
      } catch (err) {
        if (!gateRef.current.isCurrent(ticket)) return;
        if (q && err instanceof PublicApiError && err.status === 503) {
          navigate(`${to("/all/search-busy")}?${searchParams.toString()}`, { replace: true });
          return;
        }
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (gateRef.current.finish(ticket)) setLoading(false);
      }
    },
    [category, channel, navigate, page, q, queryKey, searchParams, tab, tag, to]
  );

  useEffect(() => {
    applySeo({
      title: q ? `搜索：${q}` : "全部动态",
      description: q ? `AI热点中关于「${q}」的公开动态。` : "AI热点全部公开动态，支持按渠道与相关度筛选。",
      path: ROUTES.HOTSPOT_ALL,
    });
    if (q) addRecentSearch(q);
    void load();
    const onRefresh = () => void load(true);
    window.addEventListener("hotspot:refresh", onRefresh);
    return () => {
      gateRef.current.invalidate();
      window.removeEventListener("hotspot:refresh", onRefresh);
    };
  }, [addRecentSearch, load, q]);

  const pageHref = (p: number) => {
    const params = new URLSearchParams(searchParams);
    if (p > 1) params.set("page", String(p));
    else params.delete("page");
    const s = params.toString();
    return `${to("/all")}${s ? `?${s}` : ""}`;
  };
  const tabHref = (next: "time" | "relevance") => {
    const params = new URLSearchParams(searchParams);
    if (next === "relevance") params.set("tab", "relevance");
    else params.delete("tab");
    params.delete("page");
    return `${to("/all")}?${params.toString()}`;
  };
  const sameData = data !== null && dataKey === queryKey ? data : null;
  const filtered = channel !== "all" || !!category || !!tag;
  const clearFilters = (() => {
    const params = new URLSearchParams(searchParams);
    params.delete("category");
    params.delete("channel");
    params.delete("tag");
    params.delete("page");
    const s = params.toString();
    return `${to("/all")}${s ? `?${s}` : ""}`;
  })();
  const title = q
    ? l(`搜索“${q}”`, `Search: “${q}”`)
    : tag
      ? `#${tag}`
      : l("全部动态", "All News");

  return (
    <div className="pb-6">
      {q ? (
        <PhoneBar
          back={{ to: "/all", zh: "全部", en: "All" }}
          center={
            <button
              type="button"
              onClick={(e) => openSearch(q, e.currentTarget)}
              className="flex h-11 min-w-0 max-w-full items-center gap-2 rounded-full bg-fill-2 px-3.5 text-ui-lg text-foreground border border-line/60"
            >
              <IconSearch size={16} className="shrink-0 text-foreground-subtle" />
              <span className="truncate">{q}</span>
            </button>
          }
          actions={<FilterButton base="/all" category={category} channel={channel} />}
        />
      ) : (
        <FeedBar base="/all" category={category} channel={channel} />
      )}
      <ActiveFilters base="/all" category={category} channel={channel} tag={tag} />

      <div className="hs-lg:flex hs-lg:items-center hs-lg:gap-1.5">
        <h1 className="sr-only hs-lg:not-sr-only hs-lg:text-display-sm hs-lg:font-semibold hs-lg:leading-[1.3] hs-lg:text-foreground">
          {title}
        </h1>
        {tag && !q && <TagClear base="/all" tag={tag} />}
      </div>
      <div className="mb-5 mt-4 hidden items-center justify-between gap-4 hs-lg:flex">
        <CategoryTabs base="/all" category={category} channel={channel} layoutId="all-cat-desk" className="min-w-0" />
        <SearchField
          defaultValue={q}
          keep={{
            channel: channel === "all" ? null : channel,
            category,
            tab: q && tab === "relevance" ? "relevance" : null,
          }}
        />
      </div>

      {q && sameData && (
        <div className="mb-3 mt-1 flex flex-wrap items-center justify-between gap-2 hs-lg:mt-0">
          <PillTabs
            size="xs"
            layoutId="all-search-sort"
            label={l("搜索排序", "Sort results")}
            active={tab}
            items={(["time", "relevance"] as const).map((t) => ({
              key: t,
              label:
                t === "time"
                  ? l("按时间（搜标题和摘要）", "Newest (titles and summaries)")
                  : l("按相关度（含正文）", "Most relevant (with full text)"),
              to: tabHref(t),
            }))}
          />
          <span className="text-ui-caption text-foreground-subtle">
            {l(
              `找到 ${sameData.total >= 2000 ? "2000+" : sameData.total} 条 · 更新于 ${beijingTime(sameData.freshness)}`,
              `${sameData.total} results · updated ${beijingTime(sameData.freshness)} GMT+8`
            )}
          </span>
        </div>
      )}

      {loading && !sameData ? <PublicLoading /> : null}
      {error && !sameData ? <PublicError message={error} onRetry={() => void load()} /> : null}
      {sameData ? (
        <p role="status" aria-live="polite" className="mb-1 flex h-5 items-center gap-3 text-ui-sm text-foreground-subtle">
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
        <div aria-busy={loading || undefined}>
          {sameData.items.length === 0 ? (
            <div className="mt-2 hs-lg:hs-card">
              <EmptyState
                title={l("没有找到相关内容", "Nothing found")}
                action={
                  (q && tab === "time") || filtered ? (
                    <span className="flex flex-wrap justify-center gap-x-5 gap-y-1">
                      {q && tab === "time" && (
                        <Link
                          to={tabHref("relevance")}
                          className="inline-flex min-h-11 items-center text-ui-caption font-normal text-action hover:underline hs-lg:min-h-0 hs-touch:min-h-11"
                        >
                          {l("试试“按相关度”，连正文一起搜", "Try “Most relevant” to search the full text too")}
                        </Link>
                      )}
                      {filtered && (
                        <Link
                          to={clearFilters}
                          className="inline-flex min-h-11 items-center text-ui-caption font-normal text-action hover:underline hs-lg:min-h-0 hs-touch:min-h-11"
                        >
                          {l("去掉筛选", "Clear filters")}
                        </Link>
                      )}
                    </span>
                  ) : undefined
                }
              >
                {q
                  ? l("换个说法，或者去掉筛选再试。", "Try different keywords, or clear the filters.")
                  : l("这个筛选下暂时没有内容。", "Nothing here with these filters yet.")}
              </EmptyState>
            </div>
          ) : (
            <PoolResults
              data={sameData}
              readIds={new Set(read.map((entry) => entry.id))}
              favoriteIds={new Set(favorites.map((entry) => entry.id))}
              onToggleFavorite={(item) =>
                toggleFavorite({ id: item.id, title: item.title, sourceName: item.source.name })
              }
              onOpen={(item) => markRead(item.id)}
            />
          )}
          <Pagination page={sameData.page} pageCount={sameData.pageCount} href={pageHref} />
          {sameData.page >= 50 && (
            <p className="mt-4 text-center text-ui-caption text-foreground-subtle">
              {l("最多提供 50 页，更早的内容请使用搜索或主题页。", "Only the first 50 pages are shown. For older news, use Search or Topics.")}
            </p>
          )}
        </div>
      ) : null}
    </div>
  );
}

export function PoolResults({
  data,
  readIds,
  favoriteIds,
  onToggleFavorite,
  onOpen,
}: {
  data: PoolResponse;
  onPageChange?: (page: number) => void;
  unreadOnly?: boolean;
  readIds?: ReadonlySet<string>;
  favoriteIds?: ReadonlySet<string>;
  onToggleFavorite?: (item: PoolResponse["items"][number]) => void;
  onOpen?: (item: PoolResponse["items"][number]) => void;
}) {
  const today = beijingDay(new Date().toISOString());
  const grouped = useMemo(() => {
    const map = new Map<string, PoolResponse["items"]>();
    for (const item of data.items) {
      const day = beijingDay(item.timelineAt ?? item.publishedAt) || today;
      const list = map.get(day) ?? [];
      list.push(item);
      map.set(day, list);
    }
    return [...map.entries()];
  }, [data.items, today]);
  return (
    <div>
      {grouped.map(([day, items]) => (
        <section key={day} aria-label={day}>
          <DayHeader
            day={day}
            today={today}
            count={day === today && !data.filters.q ? data.todayCount : null}
          />
          <ol className="hs-lg:pt-1">
            {items.map((item) => (
              <TimelineSlot key={item.id} at={item.timelineAt ?? item.publishedAt}>
                <FeedCard
                  item={item}
                  group={item.group}
                  developments={item.developments ?? []}
                  read={readIds?.has(item.id) ?? false}
                  favorite={favoriteIds?.has(item.id) ?? false}
                  onToggleFavorite={onToggleFavorite}
                  onOpen={onOpen}
                  showTags
                  tagTopics={data.tagTopics}
                  at={item.timelineAt ?? item.publishedAt}
                />
              </TimelineSlot>
            ))}
          </ol>
        </section>
      ))}
    </div>
  );
}
