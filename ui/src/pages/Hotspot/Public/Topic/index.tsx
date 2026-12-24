import { useCallback, useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { ChevronLeft, ChevronRight } from "lucide-react";
import { Button } from "@/components/ui/button";
import { ROUTES, buildHotspotTopicPath } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { TopicPage as TopicPageModel } from "@/services/hotspot/types";
import {
  EmptyState,
  FeedCard,
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
} from "../components";
import { applySeo } from "../seo";

export default function Topic() {
  const { slug, page: pageParam } = useParams<{ slug: string; page?: string }>();
  const page = Math.max(1, Number(pageParam ?? "1") || 1);
  const [data, setData] = useState<TopicPageModel | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      if (!slug) {
        setError("主题不存在");
        setLoading(false);
        return;
      }
      setLoading(true);
      setError(null);
      try {
        setData(await hotspotPublicApi.topic(slug, page, signal));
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
    },
    [page, slug]
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    applySeo({
      title: data?.topic.name ?? "主题",
      description: data?.topic.definition,
      path: slug ? buildHotspotTopicPath(slug, page) : ROUTES.HOTSPOT_TOPICS,
    });
  }, [data, page, slug]);

  if (loading) {
    return (
      <PageWidth>
        <PublicLoading label="正在加载主题…" />
      </PageWidth>
    );
  }

  if (error || !data) {
    return (
      <PageWidth>
        <PublicError message={error || "主题不存在"} onRetry={() => void load()} />
      </PageWidth>
    );
  }

  return (
    <PageWidth className="space-y-5">
      <Link
        to={ROUTES.HOTSPOT_TOPICS}
        className="text-ui-caption text-foreground-subtle hover:text-foreground"
      >
        ← 全部主题
      </Link>
      <header className="rounded-3xl border border-card-border bg-surface px-5 py-7 sm:px-8">
        <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
          <Pill tone="accent">{data.topic.groupName ?? data.topic.group}</Pill>
          <span>{data.topic.total} 条精选</span>
          <span>·</span>
          <span>{data.topic.poolTotal ?? data.topic.total} 条公开报道</span>
        </div>
        <h1 className="mt-3 text-display-md font-semibold text-foreground">
          {data.topic.name}
        </h1>
        <p className="mt-2 max-w-[760px] text-ui-base leading-relaxed text-foreground-subtle">
          {data.topic.definition}
        </p>
      </header>

      {data.items.length === 0 ? (
        <EmptyState text="这个主题下暂时没有公开报道。" />
      ) : (
        <div className="space-y-3">
          {data.items.map((item) => (
            <FeedCard key={item.id} item={item} compact />
          ))}
        </div>
      )}

      {data.pageCount > 1 && slug ? (
        <div className="flex items-center justify-center gap-2">
          {data.page > 1 ? (
            <Button asChild variant="outline" size="sm">
              <Link to={buildHotspotTopicPath(slug, data.page - 1)}>
                <ChevronLeft className="size-3.5" />
                上一页
              </Link>
            </Button>
          ) : (
            <Button variant="outline" size="sm" disabled>
              <ChevronLeft className="size-3.5" />
              上一页
            </Button>
          )}
          <span className="text-ui-sm text-foreground-subtle">
            {data.page} / {data.pageCount}
          </span>
          {data.page < data.pageCount ? (
            <Button asChild variant="outline" size="sm">
              <Link to={buildHotspotTopicPath(slug, data.page + 1)}>
                下一页
                <ChevronRight className="size-3.5" />
              </Link>
            </Button>
          ) : (
            <Button variant="outline" size="sm" disabled>
              下一页
              <ChevronRight className="size-3.5" />
            </Button>
          )}
        </div>
      ) : null}
    </PageWidth>
  );
}
