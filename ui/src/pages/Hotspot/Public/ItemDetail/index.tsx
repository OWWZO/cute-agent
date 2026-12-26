import { useCallback, useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { ArrowLeft, Download, ExternalLink, FileText, Layers } from "lucide-react";
import { Button } from "@/components/ui/button";
import {
  buildHotspotItemPath,
  buildHotspotStoryPath,
  buildHotspotTopicPath,
  ROUTES,
} from "@/router/routes";
import {
  hotspotPublicApi,
  PublicApiError,
} from "@/services/hotspot/publicApi";
import type { SiteItemDetail } from "@/services/hotspot/types";
import {
  ReadingGroup,
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
  formatDate,
  formatDateTime,
} from "../components";
import { applySeo } from "../seo";

export default function ItemDetail({ original = false }: { original?: boolean }) {
  const { id } = useParams<{ id: string }>();
  const [item, setItem] = useState<SiteItemDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [status, setStatus] = useState<"ready" | "gone" | "not-found" | "error">("ready");
  const [message, setMessage] = useState("");

  const load = useCallback(
    async (signal?: AbortSignal) => {
      if (!id) {
        setStatus("not-found");
        setLoading(false);
        return;
      }
      setLoading(true);
      setStatus("ready");
      setMessage("");
      try {
        const payload = await hotspotPublicApi.item(id, original, signal);
        setItem(payload);
      } catch (err) {
        if (signal?.aborted) {
          return;
        }
        if (err instanceof PublicApiError && err.code === "withdrawn") {
          setStatus("gone");
        } else if (err instanceof PublicApiError && err.status === 404) {
          setStatus("not-found");
        } else {
          setStatus("error");
          setMessage(err instanceof Error ? err.message : "加载失败，请稍后再试");
        }
      } finally {
        if (!signal?.aborted) {
          setLoading(false);
        }
      }
    },
    [id, original]
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    applySeo({
      title: item?.title ?? "条目详情",
      description: item?.summary,
      path: id ? `/hotspot/items/${id}${original ? "/original" : ""}` : ROUTES.HOTSPOT,
      type: "article",
      jsonLd: item
        ? {
            "@context": "https://schema.org",
            "@type": "NewsArticle",
            headline: item.title,
            description: item.summary,
            datePublished: item.publishedAt,
            dateModified: item.timelineAt,
            articleSection: item.category,
          }
        : null,
    });
  }, [id, item, original]);

  if (loading) {
    return (
      <PageWidth>
        <PublicLoading label="正在打开条目…" />
      </PageWidth>
    );
  }

  if (status === "gone") {
    return (
      <PageWidth>
        <div className="mx-auto max-w-[var(--container-reading)] rounded-3xl border border-card-border bg-surface px-6 py-12 text-center">
          <h1 className="text-display-sm font-semibold text-foreground">这条内容已撤回</h1>
          <p className="mt-2 text-ui-base text-foreground-subtle">
            因信源撤回或不再满足公开条件，该条目已从 AI热点 下架。
          </p>
          <Button asChild className="mt-6">
            <Link to={ROUTES.HOTSPOT}>返回首页</Link>
          </Button>
        </div>
      </PageWidth>
    );
  }

  if (status === "not-found") {
    return (
      <PageWidth>
        <div className="mx-auto max-w-[var(--container-reading)] rounded-3xl border border-card-border bg-surface px-6 py-12 text-center">
          <h1 className="text-display-sm font-semibold text-foreground">没有找到这个条目</h1>
          <p className="mt-2 text-ui-base text-foreground-subtle">它可能尚未公开，或链接有误。</p>
          <Button asChild className="mt-6">
            <Link to={ROUTES.HOTSPOT_ALL}>去全部动态看看</Link>
          </Button>
        </div>
      </PageWidth>
    );
  }

  if (status === "error" || !item) {
    return (
      <PageWidth>
        <PublicError message={message || "加载失败"} onRetry={() => void load()} />
      </PageWidth>
    );
  }

  return <ItemDetailContent item={item} original={original} />;
}

export function ItemDetailContent({
  item,
  original = false,
}: {
  item: SiteItemDetail;
  original?: boolean;
}) {
  const bodyHtml = original ? item.body?.original : item.body?.zh;
  const bodyText = bodyHtml ?? item.summary;

  return (
    <PageWidth className="max-w-[var(--container-reading)]">
      <div className="mb-5 flex flex-wrap items-center gap-2 text-ui-caption">
        <Link
          to={ROUTES.HOTSPOT_ALL}
          className="inline-flex items-center gap-1 text-foreground-subtle hover:text-foreground"
        >
          <ArrowLeft className="size-3.5" />
          全部动态
        </Link>
        <span className="text-foreground-subtlest">/</span>
        <span className="text-foreground-subtle">{item.source.name}</span>
      </div>

      <article className="rounded-3xl border border-card-border bg-surface px-5 py-7 sm:px-8 sm:py-9">
        <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
          <span className="font-semibold">{item.source.name}</span>
          <span>·</span>
          <time dateTime={item.publishedAt ?? undefined}>
            {formatDateTime(item.publishedAt ?? item.timelineAt)}
          </time>
          {item.selected ? <Pill tone="accent">精选</Pill> : null}
          {item.readingMode === "summary-only" ? <Pill tone="warning">仅摘要</Pill> : null}
          {original ? <Pill tone="neutral">原文视图</Pill> : null}
        </div>

        <h1 className="mt-3 text-display-md font-semibold leading-tight text-foreground">
          {item.title}
        </h1>
        {item.originalTitle && item.originalTitle !== item.title ? (
          <p className="mt-2 text-ui-base text-foreground-subtle">{item.originalTitle}</p>
        ) : null}
        {item.summary ? (
          <p className="mt-4 rounded-xl bg-surface-sunken px-4 py-3 text-ui-base leading-relaxed text-foreground-subtle">
            {item.summary}
          </p>
        ) : null}
        {item.reason ? (
          <p className="mt-3 text-ui-caption text-action">推荐理由：{item.reason}</p>
        ) : null}

        <div className="mt-6 border-t border-card-border pt-6">
          {bodyHtml ? (
            <div
              className="max-w-none space-y-3 text-ui-base leading-relaxed text-foreground [&_a]:text-action [&_a]:underline [&_h2]:mt-5 [&_h2]:text-ui-lg [&_h2]:font-semibold [&_h3]:mt-4 [&_h3]:text-ui-base [&_h3]:font-semibold [&_img]:max-w-full [&_img]:rounded-xl [&_li]:ml-5 [&_li]:list-disc [&_p]:my-3"
              dangerouslySetInnerHTML={{ __html: bodyHtml }}
            />
          ) : (
            <p className="text-ui-base leading-relaxed text-foreground-subtle">
              {bodyText || "这条内容只提供标题与摘要，请前往原文查看完整内容。"}
            </p>
          )}
        </div>

        <div className="mt-7 flex flex-wrap items-center gap-2 border-t border-card-border pt-5">
          <Button asChild size="sm" variant="outline">
            <Link to={original ? buildHotspotItemPath(item.id) : `${buildHotspotItemPath(item.id)}/original`}>
              <FileText className="size-3.5" />
              {original ? "查看中文版" : "查看原文视图"}
            </Link>
          </Button>
          {item.links.original ? (
            <Button asChild size="sm" variant="outline">
              <a href={item.links.original} target="_blank" rel="noreferrer noopener">
                <ExternalLink className="size-3.5" />
                打开来源原文
              </a>
            </Button>
          ) : null}
          {item.markdownAvailable ? (
            <Button asChild size="sm" variant="outline">
              <a href={hotspotPublicApi.markdownUrl(item.id)} download>
                <Download className="size-3.5" />
                导出 Markdown
              </a>
            </Button>
          ) : null}
        </div>
      </article>

      {item.group && item.group.reportCount > 1 ? (
        <section className="mt-4 rounded-xl border border-card-border bg-surface p-5">
          <div className="flex items-center gap-2 text-ui-base font-semibold text-foreground">
            <Layers className="size-4 text-action" />
            同一事实的报道
          </div>
          <p className="mt-1 text-ui-sm text-foreground-subtle">
            共有 {item.group.reportCount} 篇公开报道
            {item.group.additionalSourceCount > 0
              ? `，另外 ${item.group.additionalSourceCount} 家也报道了`
              : ""}
          </p>
          <ReadingGroup
            group={item.group}
            developments={item.developments ?? []}
            parentId={item.id}
          />
        </section>
      ) : null}

      <div className="mt-4 grid gap-4 sm:grid-cols-2">
        {item.story ? (
          <section className="rounded-xl border border-card-border bg-surface p-5">
            <h2 className="text-ui-caption font-semibold text-foreground-subtle">所属事件</h2>
            <Link
              to={buildHotspotStoryPath(item.story.publicId)}
              className="mt-2 block text-ui-base font-semibold text-foreground hover:text-action"
            >
              {item.story.title}
            </Link>
            {item.relatedStories.length > 0 ? (
              <div className="mt-3 space-y-1.5 border-l-2 border-card-border pl-3">
                {item.relatedStories.map((story) => (
                  <Link
                    key={story.publicId}
                    to={buildHotspotStoryPath(story.publicId)}
                    className="block text-ui-sm text-foreground-subtle hover:text-action"
                  >
                    {story.title}
                  </Link>
                ))}
              </div>
            ) : null}
          </section>
        ) : null}

        <section className="rounded-xl border border-card-border bg-surface p-5">
          <h2 className="text-ui-caption font-semibold text-foreground-subtle">条目信息</h2>
          <dl className="mt-2 space-y-2 text-ui-sm">
            <div className="flex justify-between gap-3">
              <dt className="text-foreground-subtle">发布时间</dt>
              <dd className="text-foreground">{formatDate(item.publishedAt)}</dd>
            </div>
            <div className="flex justify-between gap-3">
              <dt className="text-foreground-subtle">综合评分</dt>
              <dd className="text-foreground">{item.score ?? "—"}</dd>
            </div>
            <div className="flex justify-between gap-3">
              <dt className="text-foreground-subtle">正文语言</dt>
              <dd className="text-foreground">
                {item.bodyLanguage === "original" ? "原文" : "中文"}
              </dd>
            </div>
            {item.daily ? (
              <div className="flex justify-between gap-3">
                <dt className="text-foreground-subtle">收录日报</dt>
                <dd>
                  <Link
                    to={`${ROUTES.HOTSPOT_DAILY}/${item.daily.key}`}
                    className="text-action hover:underline"
                  >
                    {item.daily.key}
                    {item.daily.lead ? "（头条）" : ""}
                  </Link>
                </dd>
              </div>
            ) : null}
          </dl>
          {item.topics.length > 0 ? (
            <div className="mt-4 flex flex-wrap gap-1.5">
              {item.topics.map((topic) => (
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
          {item.tags.length > 0 ? (
            <div className="mt-3 flex flex-wrap gap-1.5">
              {item.tags.map((tag) => (
                <Pill key={tag}>{tag}</Pill>
              ))}
            </div>
          ) : null}
        </section>
      </div>
    </PageWidth>
  );
}
