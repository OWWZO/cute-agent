// Topic directory. Adapted from AIHOT routes/topics.tsx (MIT).
import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { TopicSummary, TopicsResponse } from "@/services/hotspot/types";
import { PhoneBar } from "../shell/shell";
import { BrandMark, EmptyState } from "../shell/ui";
import { IconChevronRight } from "../shell/icons";
import { ErrorState, LoadingState, formatCount, relativeTime, useShellSafe } from "../Reports/shared";
import { applySeo } from "../seo";

function TopicCard({ topic }: { topic: TopicSummary }) {
  const { english, l, to } = useShellSafe();
  return (
    <Link
      to={to(`/topics/${encodeURIComponent(topic.slug)}`)}
      className="group flex items-center gap-3 py-3 pl-4 pr-3 transition-colors active:bg-surface-sunken hs-lg:hs-card hs-lg:hs-card-hover hs-lg:h-full hs-lg:flex-col hs-lg:items-stretch hs-lg:gap-0 hs-lg:px-5 hs-lg:py-4 hs-lg:active:bg-card"
    >
      {topic.brand && (
        <span className="flex shrink-0 hs-lg:hidden">
          <BrandMark brand={topic.brand} size={30} />
        </span>
      )}
      <span className="min-w-0 flex-1 hs-lg:flex hs-lg:flex-col">
        <span className="flex items-center gap-2.5 text-ui-base font-semibold text-foreground transition-colors group-hover:text-action hs-lg:text-ui-lg hs-lg:font-bold">
          {topic.brand && (
            <span className="hidden hs-lg:flex">
              <BrandMark brand={topic.brand} size={22} />
            </span>
          )}
          {topic.name}
        </span>
        <span className="mt-0.5 line-clamp-1 text-ui-sm leading-[1.6] text-foreground-subtle hs-lg:mt-1.5 hs-lg:line-clamp-2 hs-lg:flex-1 hs-lg:text-ui-caption hs-lg:leading-[1.65] hs-lg:text-foreground">
          {topic.latest?.title ?? topic.definition}
        </span>
        <span className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-0.5 text-ui-xs text-foreground-subtle hs-lg:mt-3 hs-lg:justify-between">
          {topic.latest && (
            <time dateTime={topic.latest.at}>{relativeTime(topic.latest.at, english)}</time>
          )}
          <span>
            {topic.recent > 0 ? (
              english ? (
                <>
                  <span className="num font-semibold text-foreground-subtle">{formatCount(topic.recent, true)}</span> in the
                  last 30 days
                </>
              ) : (
                <>
                  近 30 天 <span className="num font-semibold text-foreground-subtle">{topic.recent}</span> 条
                </>
              )
            ) : (
              l("近 30 天暂无新精选", "No new top picks in the last 30 days")
            )}
          </span>
        </span>
      </span>
      <IconChevronRight size={16} className="shrink-0 text-foreground-subtle hs-lg:hidden" />
    </Link>
  );
}

export default function Topics() {
  const { english, l, to } = useShellSafe();
  const [data, setData] = useState<TopicsResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setData(await hotspotPublicApi.topics(signal));
    } catch (err) {
      if (signal?.aborted) return;
      setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
    } finally {
      if (!signal?.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    applySeo({
      title: l("主题", "Topics"),
      description: l(
        "AI热点主题目录：跟踪重点公司、技术方向与内容类型。",
        "AI Hot topics: companies, technologies and formats to follow."
      ),
      path: to("/topics"),
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [l, load, to]);

  const topics = data?.topics ?? [];
  const indexed = topics.filter((topic) => topic.indexable);
  // Show only topics meeting the quality gate; fall back to all on a fresh install.
  const visible = indexed.length > 0 ? indexed : topics;
  const visibleGroups = (data?.groups ?? [])
    .map((g) => ({ ...g, items: visible.filter((topic) => topic.group === g.key) }))
    .filter((g) => g.items.length > 0);

  return (
    <div className="pb-10">
      <PhoneBar back={{ to: "/more", zh: "我的", en: "Me" }} title={l("主题", "Topics")} />
      <header className="pb-2 pt-3 hs-lg:pt-1">
        <h1 data-page-title="" className="text-display-sm font-semibold leading-[1.3] text-foreground">
          {l("按主题看 AI", "Browse AI by Topic")}
        </h1>
        <p className="mt-1.5 text-ui-caption leading-relaxed text-foreground-subtle">
          {english ? (
            <>
              <span className="num">{visible.length}</span> topics across{" "}
              {visibleGroups.map((g) => g.name).join(", ")}. Pick the ones you care about to see the latest.
            </>
          ) : (
            <>
              {`按${visibleGroups.map((g) => g.name).join("、")}分了 `}
              <span className="num">{visible.length}</span> 个主题，挑关心的方向看最新动态。
            </>
          )}
        </p>
      </header>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : visible.length === 0 ? (
        <EmptyState title={l("还没有配置主题目录。", "No topics configured yet.")} />
      ) : (
        visibleGroups.map((g) => (
          <section key={g.key} aria-labelledby={`topics-${g.key}`} className="pt-8">
            <div className="flex flex-wrap items-baseline gap-x-3 gap-y-0.5">
              <h2 id={`topics-${g.key}`} className="text-ui-lg font-bold text-foreground">
                {g.name}
              </h2>
              <p className="text-ui-caption text-foreground-subtle">{g.blurb}</p>
            </div>
            <ul className="mt-3 divide-y divide-line/60 overflow-hidden rounded-lg border border-line bg-card hs-lg:mt-3.5 hs-lg:grid hs-lg:grid-cols-3 hs-lg:gap-3 hs-lg:divide-y-0 hs-lg:overflow-visible hs-lg:rounded-none hs-lg:border-0 hs-lg:bg-transparent xl:grid-cols-4">
              {g.items.map((topic) => (
                <li key={topic.slug}>
                  <TopicCard topic={topic} />
                </li>
              ))}
            </ul>
          </section>
        ))
      )}
    </div>
  );
}
