import { useCallback, useEffect, useState, type FormEvent } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { ChevronLeft, ChevronRight, Clock, RefreshCw, Search, Sparkles } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ROUTES } from "@/router/routes";
import { hotspotPublicApi, PublicApiError } from "@/services/hotspot/publicApi";
import type { PoolResponse } from "@/services/hotspot/types";
import {
  EmptyState,
  FeedCard,
  ReadingGroup,
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
  formatDateTime,
} from "../components";
import { applySeo } from "../seo";
import { useHotspotReadingStore } from "../readingStore";

const CHANNELS = [
  { value: "all", label: "全部" },
  { value: "news", label: "新闻" },
  { value: "x", label: "X 动态" },
  { value: "firstParty", label: "第一方" },
] as const;

export default function All() {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const [data, setData] = useState<PoolResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const channel = searchParams.get("channel") ?? "all";
  const q = searchParams.get("q") ?? "";
  const tab = searchParams.get("tab") === "relevance" ? "relevance" : "time";
  const page = Math.max(1, Number(searchParams.get("page") ?? "1") || 1);
  const [input, setInput] = useState(q);
  const [unreadOnly, setUnreadOnly] = useState(false);
  const read = useHotspotReadingStore((state) => state.read);
  const favorites = useHotspotReadingStore((state) => state.favorites);
  const recentSearches = useHotspotReadingStore((state) => state.recentSearches);
  const addRecentSearch = useHotspotReadingStore((state) => state.addRecentSearch);
  const clearRecentSearches = useHotspotReadingStore((state) => state.clearRecentSearches);
  const toggleFavorite = useHotspotReadingStore((state) => state.toggleFavorite);
  const markRead = useHotspotReadingStore((state) => state.markRead);

  useEffect(() => {
    setInput(q);
  }, [q]);

  const load = useCallback(
    async (signal?: AbortSignal, refresh = false) => {
      setLoading(true);
      setError(null);
      try {
        const payload = await hotspotPublicApi.pool(
          {
            channel,
            q: q || undefined,
            tab,
            page,
          },
          signal,
          { refresh }
        );
        setData(payload);
      } catch (err) {
        if (signal?.aborted) {
          return;
        }
        if (q && err instanceof PublicApiError && err.status === 503) {
          navigate(
            `${ROUTES.HOTSPOT_ALL_SEARCH_BUSY}?retryAfter=${err.retryAfter ?? 5}`,
            { replace: true }
          );
          return;
        }
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (!signal?.aborted) {
          setLoading(false);
        }
      }
    },
    [channel, navigate, page, q, tab]
  );

  useEffect(() => {
    applySeo({
      title: q ? `搜索：${q}` : "全部动态",
      description: q ? `AI热点中关于「${q}」的公开动态。` : "AI热点全部公开动态，支持按渠道与相关度筛选。",
      path: ROUTES.HOTSPOT_ALL,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load, q]);

  function updateParams(next: Record<string, string | undefined>) {
    const params = new URLSearchParams(searchParams);
    for (const [key, value] of Object.entries(next)) {
      if (value === undefined || value === "") {
        params.delete(key);
      } else {
        params.set(key, value);
      }
    }
    setSearchParams(params);
  }

  function submitSearch(event: FormEvent) {
    event.preventDefault();
    const trimmed = input.trim();
    if (trimmed) {
      addRecentSearch(trimmed);
    }
    updateParams({ q: trimmed || undefined, page: undefined });
  }

  return (
    <PageWidth className="space-y-5">
      <div>
        <h1 className="text-display-md font-semibold text-foreground">全部动态</h1>
        <p className="mt-1 text-ui-caption text-foreground-subtle">
          不只看精选：按时间或相关度浏览所有公开报道。
        </p>
      </div>

      <div className="rounded-xl border border-card-border bg-surface p-4">
        <form onSubmit={submitSearch} className="flex gap-2">
          <div className="relative flex-1">
            <Search className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-foreground-subtlest" />
            <Input
              value={input}
              onChange={(event) => setInput(event.target.value)}
              placeholder="输入关键词，回车搜索"
              aria-label="搜索全部动态"
              className="h-9 pl-9"
            />
          </div>
          <Button type="submit" size="sm" className="h-9 px-4">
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
                  setInput(term);
                  updateParams({ q: term, page: undefined });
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

        <div className="mt-3 flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap gap-1.5">
            {CHANNELS.map((item) => (
              <button
                key={item.value}
                type="button"
                aria-pressed={channel === item.value}
                onClick={() => updateParams({ channel: item.value === "all" ? undefined : item.value, page: undefined })}
                className={
                  channel === item.value
                    ? "rounded-full bg-action px-3 py-1 text-ui-sm font-semibold text-text-on-accent"
                    : "rounded-full bg-muted px-3 py-1 text-ui-sm text-foreground-subtle hover:text-foreground"
                }
              >
                {item.label}
              </button>
            ))}
          </div>
          {q ? (
            <div className="flex items-center gap-1 rounded-full bg-muted p-1">
              <button
                type="button"
                onClick={() => updateParams({ tab: "time", page: undefined })}
                className={
                  tab === "time"
                    ? "flex items-center gap-1 rounded-full bg-surface px-3 py-1 text-ui-sm font-semibold text-foreground shadow-sm"
                    : "flex items-center gap-1 rounded-full px-3 py-1 text-ui-sm text-foreground-subtle"
                }
              >
                <Clock className="size-3.5" />
                按时间
              </button>
              <button
                type="button"
                onClick={() => updateParams({ tab: "relevance", page: undefined })}
                className={
                  tab === "relevance"
                    ? "flex items-center gap-1 rounded-full bg-surface px-3 py-1 text-ui-sm font-semibold text-foreground shadow-sm"
                    : "flex items-center gap-1 rounded-full px-3 py-1 text-ui-sm text-foreground-subtle"
                }
              >
                <Sparkles className="size-3.5" />
                按相关度
              </button>
            </div>
          ) : null}
          <button
            type="button"
            aria-pressed={unreadOnly}
            onClick={() => setUnreadOnly((value) => !value)}
            className={
              unreadOnly
                ? "rounded-full bg-action px-3 py-1 text-ui-sm font-semibold text-text-on-accent"
                : "rounded-full bg-muted px-3 py-1 text-ui-sm text-foreground-subtle hover:text-foreground"
            }
          >
            只看未读
          </button>
          <button
            type="button"
            disabled={loading}
            onClick={() => void load(undefined, true)}
            className="flex items-center gap-1 rounded-full bg-muted px-3 py-1 text-ui-sm text-foreground-subtle hover:text-foreground disabled:cursor-not-allowed disabled:opacity-50"
          >
            <RefreshCw className={loading ? "size-3.5 animate-spin" : "size-3.5"} />
            刷新
          </button>
        </div>
      </div>

      {loading ? <PublicLoading /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}

      {!loading && !error && data ? (
        <PoolResults
          data={data}
          unreadOnly={unreadOnly}
          readIds={new Set(read.map((entry) => entry.id))}
          favoriteIds={new Set(favorites.map((entry) => entry.id))}
          onToggleFavorite={(item) =>
            toggleFavorite({ id: item.id, title: item.title, sourceName: item.source.name })
          }
          onOpen={(item) => markRead(item.id)}
          onPageChange={(next) => updateParams({ page: String(next) })}
        />
      ) : null}

      {q ? (
        <div className="text-ui-sm text-foreground-subtlest">
          也可以直接看{" "}
          <Link to={ROUTES.HOTSPOT} className="text-action hover:underline">
            今日精选
          </Link>
        </div>
      ) : null}
    </PageWidth>
  );
}

export function PoolResults({
  data,
  onPageChange = () => undefined,
  unreadOnly = false,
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
  const items = unreadOnly && readIds
    ? data.items.filter((item) => !readIds.has(item.id))
    : data.items;
  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-2 text-ui-sm text-foreground-subtle">
        <div className="flex flex-wrap items-center gap-2">
          <Pill tone="accent">
            {CHANNELS.find((item) => item.value === data.filters.channel)?.label ?? "全部"}
          </Pill>
          <span>共 {data.total} 条</span>
          <span>·</span>
          <span>今天 {data.todayCount} 条</span>
          {data.filters.q ? <Pill tone="accent">搜索：{data.filters.q}</Pill> : null}
        </div>
        <span>更新于 {formatDateTime(data.freshness)}</span>
      </div>

      {items.length === 0 ? (
        <EmptyState
          text={
            unreadOnly && data.items.length > 0
              ? "这一页没有未读内容，取消「只看未读」可以查看全部。"
              : data.filters.q
              ? `没有找到与「${data.filters.q}」相关的公开内容。`
              : "暂时没有公开动态。"
          }
        />
      ) : (
        <div className="space-y-3">
          {items.map((item) => (
            <div key={item.id}>
              <FeedCard
                item={item}
                compact
                read={readIds?.has(item.id) ?? false}
                favorite={favoriteIds?.has(item.id) ?? false}
                onToggleFavorite={onToggleFavorite}
                onOpen={onOpen}
              />
              <ReadingGroup
                group={item.group}
                developments={item.developments ?? []}
                parentId={item.id}
              />
            </div>
          ))}
        </div>
      )}

      {data.pageCount > 1 ? (
        <div className="flex items-center justify-center gap-2 pt-2">
          <Button
            type="button"
            variant="outline"
            size="sm"
            disabled={data.page <= 1}
            onClick={() => onPageChange(data.page - 1)}
          >
            <ChevronLeft className="size-3.5" />
            上一页
          </Button>
          <span className="text-ui-sm text-foreground-subtle">
            {data.page} / {data.pageCount}
          </span>
          <Button
            type="button"
            variant="outline"
            size="sm"
            disabled={data.page >= data.pageCount}
            onClick={() => onPageChange(data.page + 1)}
          >
            下一页
            <ChevronRight className="size-3.5" />
          </Button>
        </div>
      ) : null}
    </>
  );
}
