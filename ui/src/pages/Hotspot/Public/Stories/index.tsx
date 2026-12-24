import { useCallback, useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { ChevronLeft, ChevronRight, Layers } from "lucide-react";
import { Button } from "@/components/ui/button";
import { ROUTES, buildHotspotStoryPath, buildHotspotTopicPath } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { StoriesArchiveResponse } from "@/services/hotspot/types";
import {
  EmptyState,
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
  formatDateTime,
} from "../components";
import { applySeo } from "../seo";

const STATUS_LABEL: Record<string, string> = {
  active: "进行中",
  watching: "观察中",
  settled: "已沉淀",
};

export default function Stories() {
  const { page: pageParam } = useParams<{ page?: string }>();
  const page = Math.max(1, Number(pageParam ?? "1") || 1);
  const [data, setData] = useState<StoriesArchiveResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      setLoading(true);
      setError(null);
      try {
        setData(await hotspotPublicApi.stories(page, signal));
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
    [page]
  );

  useEffect(() => {
    applySeo({
      title: page > 1 ? `事件归档 · 第 ${page} 页` : "事件归档",
      description: "AI热点事件归档：把同一件事的多次报道聚在一起，持续追踪后续进展。",
      path: page > 1 ? `${ROUTES.HOTSPOT_STORIES}/page/${page}` : ROUTES.HOTSPOT_STORIES,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load, page]);

  return (
    <PageWidth className="space-y-5">
      <div>
        <h1 className="flex items-center gap-2 text-display-md font-semibold text-foreground">
          <Layers className="size-6 text-action" />
          事件归档
        </h1>
        <p className="mt-1 text-ui-caption text-foreground-subtle">
          同一件事的报道聚在一起，按最新进展排序。
        </p>
      </div>

      {loading ? <PublicLoading /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}

      {!loading && !error && data ? (
        <>
          {data.entries.length === 0 ? (
            <EmptyState text="还没有已公开的事件。" />
          ) : (
            <div className="space-y-3">
              {data.entries.map((entry) => (
                <article
                  key={entry.publicId}
                  className="rounded-xl border border-card-border bg-surface p-4 sm:p-5"
                >
                  <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
                    <Pill
                      tone={
                        entry.status === "active"
                          ? "success"
                          : entry.status === "watching"
                            ? "warning"
                            : "neutral"
                      }
                    >
                      {STATUS_LABEL[entry.status] ?? entry.status}
                    </Pill>
                    <span>{entry.sourceCount} 个来源</span>
                    <span>·</span>
                    <span>{entry.reportCount} 篇报道</span>
                    <span>·</span>
                    <span>最近 {formatDateTime(entry.latestAt)}</span>
                  </div>
                  <Link
                    to={buildHotspotStoryPath(entry.publicId)}
                    className="mt-2 block text-ui-lg font-semibold text-foreground hover:text-action"
                  >
                    {entry.title}
                  </Link>
                  {entry.summary ? (
                    <p className="mt-1.5 text-ui-base leading-relaxed text-foreground-subtle">
                      {entry.summary}
                    </p>
                  ) : null}
                  {entry.topics.length > 0 ? (
                    <div className="mt-3 flex flex-wrap gap-1.5">
                      {entry.topics.map((topic) => (
                        <Link
                          key={topic.slug}
                          to={buildHotspotTopicPath(topic.slug)}
                          className="rounded-full bg-muted px-2.5 py-1 text-ui-sm text-foreground-subtle hover:text-action"
                        >
                          {topic.name}
                        </Link>
                      ))}
                    </div>
                  ) : null}
                </article>
              ))}
            </div>
          )}

          {data.pageCount > 1 ? (
            <div className="flex items-center justify-center gap-2 pt-2">
              {data.page > 1 ? (
                <Button asChild variant="outline" size="sm">
                  <Link to={`${ROUTES.HOTSPOT_STORIES}/page/${data.page - 1}`}>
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
                  <Link to={`${ROUTES.HOTSPOT_STORIES}/page/${data.page + 1}`}>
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
        </>
      ) : null}
    </PageWidth>
  );
}
