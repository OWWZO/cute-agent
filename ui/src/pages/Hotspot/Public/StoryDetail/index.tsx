import { useCallback, useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { ArrowLeft, Flame, Layers } from "lucide-react";
import { buildHotspotItemPath, buildHotspotStoryPath, buildHotspotTopicPath, ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { StoryDetail as StoryDetailModel } from "@/services/hotspot/types";
import {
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

export default function StoryDetail() {
  const { publicId } = useParams<{ publicId: string }>();
  const [story, setStory] = useState<StoryDetailModel | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      if (!publicId) {
        setError("事件不存在");
        setLoading(false);
        return;
      }
      setLoading(true);
      setError(null);
      try {
        setStory(await hotspotPublicApi.story(publicId, signal));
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
    [publicId]
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    applySeo({
      title: story?.title ?? "事件详情",
      description: story?.digest ?? story?.summary,
      path: publicId ? `/hotspot/story/${publicId}` : ROUTES.HOTSPOT_STORIES,
      type: "article",
    });
  }, [publicId, story]);

  if (loading) {
    return (
      <PageWidth>
        <PublicLoading label="正在整理事件时间线…" />
      </PageWidth>
    );
  }

  if (error || !story) {
    return (
      <PageWidth>
        <PublicError message={error || "事件不存在"} onRetry={() => void load()} />
      </PageWidth>
    );
  }

  return <StoryDetailContent story={story} />;
}

export function StoryDetailContent({ story }: { story: StoryDetailModel }) {
  const maxHeat = Math.max(1, ...story.heat.map((point) => point.heat));

  return (
    <PageWidth className="max-w-[var(--container-reading)] space-y-5">
      <Link
        to={ROUTES.HOTSPOT_STORIES}
        className="inline-flex items-center gap-1 text-ui-caption text-foreground-subtle hover:text-foreground"
      >
        <ArrowLeft className="size-3.5" />
        事件归档
      </Link>

      <article className="rounded-3xl border border-card-border bg-surface px-5 py-7 sm:px-8">
        <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
          <Pill
            tone={
              story.status === "active"
                ? "success"
                : story.status === "watching"
                  ? "warning"
                  : "neutral"
            }
          >
            {STATUS_LABEL[story.status] ?? story.status}
          </Pill>
          <span>{story.sourceCount} 个来源</span>
          <span>·</span>
          <span>{story.reportCount} 篇报道</span>
          <span>·</span>
          <span>起于 {formatDateTime(story.firstReportAt)}</span>
        </div>
        <h1 className="mt-3 text-display-md font-semibold leading-tight text-foreground">
          {story.title}
        </h1>
        {story.digest || story.summary ? (
          <p className="mt-4 whitespace-pre-line text-ui-base leading-relaxed text-foreground-subtle">
            {story.digest ?? story.summary}
          </p>
        ) : story.excerpt ? (
          <p className="mt-4 text-ui-base leading-relaxed text-foreground-subtle">
            {story.excerpt.text}
            <span className="ml-2 text-ui-sm text-foreground-subtlest">
              —— {story.excerpt.sourceName}
            </span>
          </p>
        ) : null}
        {story.topics.length > 0 ? (
          <div className="mt-4 flex flex-wrap gap-1.5">
            {story.topics.map((topic) => (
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

      <section className="rounded-xl border border-card-border bg-surface p-5">
        <h2 className="flex items-center gap-2 text-ui-base font-semibold text-foreground">
          <Flame className="size-4 text-warning" />
          为什么在热榜
        </h2>
        <div className="mt-3 grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[
            ["48h 参与来源", story.whyHot.participants48h],
            ["6h 新参与", story.whyHot.newParticipants6h],
            ["24h 报道", story.whyHot.recentReports24h],
            ["当前名次", story.whyHot.rank ?? "—"],
          ].map(([label, value]) => (
            <div key={String(label)} className="rounded-xl bg-surface-sunken px-3 py-2.5">
              <div className="text-ui-sm text-foreground-subtle">{label}</div>
              <div className="mt-1 text-ui-xl font-semibold text-foreground">{value}</div>
            </div>
          ))}
        </div>
        {story.heat.length > 0 ? (
          <div className="mt-4 flex h-16 items-end gap-1">
            {story.heat.map((point) => (
              <div
                key={point.hour}
                title={`${point.hour} · 热度 ${point.heat}`}
                className="flex-1 rounded-t-sm bg-action-soft"
                style={{ height: `${Math.max(6, (point.heat / maxHeat) * 100)}%` }}
              />
            ))}
          </div>
        ) : null}
      </section>

      <section className="rounded-xl border border-card-border bg-surface p-5">
        <h2 className="flex items-center gap-2 text-ui-base font-semibold text-foreground">
          <Layers className="size-4 text-action" />
          报道时间线
        </h2>
        <div className="mt-4 space-y-4">
          {story.timeline.map((report) => (
            <div key={report.id} className="border-l-2 border-card-border pl-4">
              <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
                <span className="font-semibold">{report.source.name}</span>
                <span>·</span>
                <time>{formatDateTime(report.publishedAt)}</time>
                {report.selected ? <Pill tone="accent">精选</Pill> : null}
              </div>
              <Link
                to={buildHotspotItemPath(report.id)}
                className="mt-1 block text-ui-base font-semibold text-foreground hover:text-action"
              >
                {report.title}
              </Link>
              {report.summary ? (
                <p className="mt-1 text-ui-sm leading-relaxed text-foreground-subtle">
                  {report.summary}
                </p>
              ) : null}
            </div>
          ))}
        </div>
      </section>

      {story.developments.length > 0 ? (
        <section className="rounded-xl border border-card-border bg-surface p-5">
          <h2 className="text-ui-base font-semibold text-foreground">事件分支与后续事实</h2>
          <div className="mt-3 space-y-3">
            {story.developments.map((fact) => (
              <div key={fact.factId} className="rounded-xl bg-surface-sunken p-3">
                <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
                  <span>{fact.reportCount} 篇报道</span>
                  <span>·</span>
                  <span>起于 {formatDateTime(fact.firstReportAt)}</span>
                </div>
                <Link
                  to={buildHotspotItemPath(fact.representative.id)}
                  className="mt-1 block text-ui-base font-semibold text-foreground hover:text-action"
                >
                  {fact.title}
                </Link>
              </div>
            ))}
          </div>
        </section>
      ) : null}

      {story.related.length > 0 ? (
        <section className="rounded-xl border border-card-border bg-surface p-5">
          <h2 className="text-ui-base font-semibold text-foreground">相关事件</h2>
          <div className="mt-3 space-y-2">
            {story.related.map((item) => (
              <Link
                key={item.publicId}
                to={buildHotspotStoryPath(item.publicId)}
                className="flex items-center justify-between gap-3 rounded-xl px-3 py-2 hover:bg-muted"
              >
                <span className="text-ui-base text-foreground">{item.title}</span>
                <span className="text-ui-sm text-foreground-subtlest">
                  {item.relation === "storyline" ? "同一条线" : "相关"}
                </span>
              </Link>
            ))}
          </div>
        </section>
      ) : null}
    </PageWidth>
  );
}
