import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { Compass } from "lucide-react";
import { ROUTES, buildHotspotTopicPath } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { TopicsResponse } from "@/services/hotspot/types";
import {
  EmptyState,
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
  formatDateTime,
} from "../components";
import { applySeo } from "../seo";

export default function Topics() {
  const [data, setData] = useState<TopicsResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setData(await hotspotPublicApi.topics(signal));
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
      title: "主题",
      description: "AI热点主题目录：跟踪重点公司、技术方向与内容类型。",
      path: ROUTES.HOTSPOT_TOPICS,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  return (
    <PageWidth className="space-y-6">
      <div>
        <h1 className="flex items-center gap-2 text-display-md font-semibold text-foreground">
          <Compass className="size-6 text-action" />
          主题
        </h1>
        <p className="mt-1 text-ui-caption text-foreground-subtle">
          按公司、技术方向和内容形态追踪你关心的话题。
        </p>
      </div>

      {loading ? <PublicLoading /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}

      {!loading && !error && data ? (
        data.topics.length === 0 ? (
          <EmptyState text="还没有配置主题目录。" />
        ) : (
          data.groups.map((group) => {
            const topics = data.topics.filter((topic) => topic.group === group.key);
            if (topics.length === 0) {
              return null;
            }
            return (
              <section key={group.key}>
                <div className="mb-3">
                  <h2 className="text-display-sm font-semibold text-foreground">{group.name}</h2>
                  <p className="mt-0.5 text-ui-sm text-foreground-subtle">{group.blurb}</p>
                </div>
                <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                  {topics.map((topic) => (
                    <Link
                      key={topic.slug}
                      to={buildHotspotTopicPath(topic.slug)}
                      className="flex flex-col rounded-xl border border-card-border bg-surface p-4 transition-colors hover:border-border-hover"
                    >
                      <div className="flex items-center gap-2.5">
                        {topic.brand?.src ? (
                          <img
                            src={topic.brand.src}
                            alt=""
                            className="size-8 rounded-lg object-cover"
                          />
                        ) : (
                          <span className="grid size-8 place-items-center rounded-lg bg-muted text-ui-sm font-semibold text-foreground-subtle">
                            {topic.brand?.monogram ?? topic.name.slice(0, 1)}
                          </span>
                        )}
                        <span className="text-ui-base font-semibold text-foreground">
                          {topic.name}
                        </span>
                      </div>
                      <p className="mt-2 flex-1 text-ui-sm leading-relaxed text-foreground-subtle">
                        {topic.definition}
                      </p>
                      <div className="mt-3 flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtlest">
                        <Pill>{topic.total} 条精选</Pill>
                        {topic.recent > 0 ? <Pill tone="accent">近 30 天 {topic.recent}</Pill> : null}
                        {topic.latest ? (
                          <span className="truncate">
                            最新：{formatDateTime(topic.latest.at)}
                          </span>
                        ) : null}
                      </div>
                    </Link>
                  ))}
                </div>
              </section>
            );
          })
        )
      ) : null}
    </PageWidth>
  );
}
