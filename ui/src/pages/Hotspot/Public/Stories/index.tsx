// Adapted from AIHOT open-source frontend routes/stories.tsx (MIT),
// including its Pagination (features/feed/DayList.tsx).
// Brand text stays AI热点; data comes from the cute hotspot public API.
import { useCallback, useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { StoriesArchiveResponse } from "@/services/hotspot/types";
import { applySeo } from "../seo";
import { useHotspotShell } from "../shell/context";
import { BackLink, PhoneBar } from "../shell/shell";
import { Badge, EmptyState, buttonClass } from "../shell/ui";
import { IconChevronRight } from "../shell/icons";
import { formatCount, monthDayTime } from "../Hot/parts";

type ArchiveEntry = StoriesArchiveResponse["entries"][number];

function StoryArchiveCard({ entry }: { entry: ArchiveEntry }) {
  const { l, english, to } = useHotspotShell();
  return (
    <li className="group relative px-4 py-4 transition-colors hover:bg-surface-sunken/60 hs-sm:px-5 hs-lg:px-6 dark:hover:bg-fill-2">
      <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-ui-caption text-foreground-subtle">
        {entry.status === "active" && <Badge tone="hot">{l("进行中", "Active")}</Badge>}
        {entry.status === "watching" && <Badge tone="amber">{l("持续跟踪", "Developing")}</Badge>}
        <span className="whitespace-nowrap">
          <span className="num font-semibold text-foreground-subtle">{formatCount(entry.sourceCount, english)}</span>
          {l(" 个来源", entry.sourceCount === 1 ? " source" : " sources")}
        </span>
        <span aria-hidden="true" className="text-foreground-subtlest">
          ·
        </span>
        <span className="whitespace-nowrap">
          <span className="num font-semibold text-foreground-subtle">{formatCount(entry.reportCount, english)}</span>
          {l(" 篇报道", entry.reportCount === 1 ? " report" : " reports")}
        </span>
        {entry.latestAt && (
          <>
            <span aria-hidden="true" className="text-foreground-subtlest">
              ·
            </span>
            <time dateTime={entry.latestAt} className="num whitespace-nowrap">
              {english ? `Updated ${monthDayTime(entry.latestAt, true)} GMT+8` : `${monthDayTime(entry.latestAt, false)} 更新`}
            </time>
          </>
        )}
      </div>

      <h2 className="mt-1.5 text-ui-lg font-semibold leading-[1.48] text-foreground">
        <Link
          viewTransition
          to={to(`/story/${entry.publicId}`)}
          className="transition-colors after:absolute after:inset-0 after:content-[''] group-hover:text-action"
        >
          {entry.title}
        </Link>
      </h2>

      {entry.summary && <p className="mt-1.5 line-clamp-2 text-ui-caption leading-[1.7] text-foreground-subtle">{entry.summary}</p>}

      {entry.topics.length > 0 && (
        <div className="relative z-10 mt-2.5 flex flex-wrap gap-1.5">
          {entry.topics.map((topic) => (
            <Link
              key={topic.slug}
              viewTransition
              to={to(`/topics/${topic.slug}`)}
              className="inline-flex min-h-7 items-center rounded-full border border-line bg-hover px-2.5 py-0.5 text-ui-caption text-foreground-subtle transition-colors hover:border-action-bd/40 hover:text-action"
            >
              {topic.name}
            </Link>
          ))}
        </div>
      )}
    </li>
  );
}

function Pagination({ page, pageCount, href }: { page: number; pageCount: number; href: (p: number) => string }) {
  const { l } = useHotspotShell();
  if (pageCount <= 1) return null;
  const pages = [...new Set([1, pageCount, page - 2, page - 1, page, page + 1, page + 2].filter((p) => p >= 1 && p <= pageCount))].sort(
    (a, b) => a - b
  );
  const btn = "inline-flex h-9 min-w-9 items-center justify-center rounded-full px-2.5 transition-colors hs-touch:h-11 hs-touch:min-w-11";
  return (
    <nav aria-label={l("分页", "Pages")} className="mt-6 flex flex-wrap items-center justify-center gap-3 hs-lg:gap-1">
      {page > 1 && (
        <Link
          to={href(page - 1)}
          className={`${btn} h-11 border border-line-strong bg-card px-5 text-ui-base text-foreground active:bg-surface-sunken hs-lg:h-9 hs-touch:h-11 hs-lg:px-3 hs-lg:text-ui-caption hs-lg:text-foreground-subtle hs-lg:hover:border-line-strong hs-lg:hover:text-foreground`}
        >
          {l("上一页", "Previous")}
        </Link>
      )}
      <span className="num px-1 text-ui-caption text-foreground-subtle hs-lg:hidden">
        {page} / {pageCount}
      </span>
      {pages.map((p, i) => (
        <span key={p} className="hidden items-center gap-1 hs-lg:flex">
          {i > 0 && p - pages[i - 1]! > 1 && <span className="px-0.5 text-foreground-subtle">…</span>}
          <Link
            to={href(p)}
            aria-current={p === page ? "page" : undefined}
            className={`num ${btn} text-ui-caption ${p === page ? "bg-foreground font-semibold text-background-alt" : "text-foreground-subtle hover:bg-surface-sunken hover:text-foreground"}`}
          >
            {p}
          </Link>
        </span>
      ))}
      {page < pageCount && (
        <Link
          to={href(page + 1)}
          className={`${btn} h-11 gap-0.5 border border-line-strong bg-card px-5 text-ui-base text-foreground active:bg-surface-sunken hs-lg:h-9 hs-touch:h-11 hs-lg:px-3 hs-lg:text-ui-caption hs-lg:text-foreground-subtle hs-lg:hover:border-line-strong hs-lg:hover:text-foreground`}
        >
          {l("下一页", "Next")} <IconChevronRight size={14} />
        </Link>
      )}
    </nav>
  );
}

function StoriesSkeleton() {
  const { l } = useHotspotShell();
  return (
    <div className="hs-card divide-y divide-line/60 overflow-hidden" aria-busy="true" aria-label={l("正在加载事件档案…", "Loading stories…")}>
      {[0, 1, 2, 3, 4, 5].map((i) => (
        <div key={i} className="px-4 py-4 hs-sm:px-5 hs-lg:px-6">
          <div className="skeleton h-4 w-56" />
          <div className="skeleton mt-2.5 h-6 w-3/5" />
          <div className="skeleton mt-2 h-4 w-4/5" />
          <div className="skeleton mt-1.5 h-4 w-2/3" />
        </div>
      ))}
    </div>
  );
}

export default function Stories() {
  const { l, english, to } = useHotspotShell();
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
        if (signal?.aborted) return;
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [page]
  );

  useEffect(() => {
    applySeo({
      title: page > 1 ? l(`事件档案 · 第 ${page} 页`, `Stories archive · Page ${page}`) : l("事件档案", "Stories archive"),
      description: l(
        "AI热点事件归档：把同一件事的多次报道聚在一起，持续追踪后续进展。",
        "Multi-source AI stories with summaries and full coverage timelines, updated continuously."
      ),
      path: to(page > 1 ? `/stories/page/${page}` : "/stories"),
      noindex: page > 1,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [load, page, english]);

  const archive = data;
  const href = (p: number) => to(p <= 1 ? "/stories" : `/stories/page/${p}`);
  // While paging, the old list stays on screen, dimmed, instead of a spinner.
  const paging = loading && !!archive;
  const first = archive ? (archive.page - 1) * archive.pageSize + 1 : 0;
  const last = archive ? first + archive.entries.length - 1 : 0;

  return (
    <div className="pb-10">
      <PhoneBar back={{ to: "/hot", zh: "热点", en: "Trending" }} title={l("事件档案", "Stories")} />
      <BackLink to="/hot" zh="返回热点榜" en="Back to Trending" />
      <header className="flex flex-wrap items-end justify-between gap-x-6 gap-y-2 pb-5 pt-3 hs-lg:pt-1">
        <div className="min-w-0 max-w-[760px]">
          <p className="text-ui-caption font-semibold tracking-[0.08em] text-action">
            {l("多信源事件归档", "Multi-source event archive")}
          </p>
          <h1 data-page-title="" className="mt-1.5 text-display-sm font-bold leading-[1.3] tracking-[-0.01em] text-foreground hs-lg:text-display-sm">
            {l("事件档案", "AI Stories")}
          </h1>
          <p className="mt-1.5 text-pretty text-ui-caption leading-relaxed text-foreground-subtle">
            {archive ? (
              english ? (
                <>
                  <span className="num font-semibold text-foreground">{archive.total.toLocaleString("en-US")}</span> multi-source AI{" "}
                  {archive.total === 1 ? "story" : "stories"} tracked with summaries and full coverage timelines.
                </>
              ) : (
                <>
                  由多家独立来源共同报道的事件，按最新进展倒序归档，共{" "}
                  <span className="num font-semibold text-foreground">{archive.total.toLocaleString("zh-CN")}</span> 个事件。
                </>
              )
            ) : (
              l("由多家独立来源共同报道的事件，按最新进展倒序归档。", "Multi-source AI stories tracked with summaries and full coverage timelines.")
            )}
          </p>
        </div>
        {archive && (
          <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-ui-caption text-foreground-subtle">
            {archive.entries.length > 0 && (
              <span className="num whitespace-nowrap">
                {english
                  ? `Stories ${first.toLocaleString("en-US")}–${last.toLocaleString("en-US")} · Page ${archive.page}/${archive.pageCount}`
                  : `第 ${first.toLocaleString("zh-CN")}–${last.toLocaleString("zh-CN")} 个 · 第 ${archive.page}/${archive.pageCount} 页`}
              </span>
            )}
            {archive.latestAt && (
              <span>
                {english ? (
                  <>
                    Updated{" "}
                    <time dateTime={archive.latestAt} className="num">
                      {monthDayTime(archive.latestAt, true)}
                    </time>{" "}
                    GMT+8
                  </>
                ) : (
                  <>
                    <time dateTime={archive.latestAt} className="num">
                      {monthDayTime(archive.latestAt, false)}
                    </time>{" "}
                    更新
                  </>
                )}
              </span>
            )}
          </div>
        )}
      </header>

      {error && !archive ? (
        <div className="hs-card rounded-xl">
          <EmptyState
            title={l("事件档案加载失败", "Couldn't load stories")}
            action={
              <button type="button" className={buttonClass("secondary", "md")} onClick={() => void load()}>
                {l("重试", "Retry")}
              </button>
            }
          >
            {error}
          </EmptyState>
        </div>
      ) : !archive ? (
        <StoriesSkeleton />
      ) : (
        <>
          {error && (
            <div className="mb-3 flex items-center justify-between gap-3 rounded-xl border border-line bg-card px-4 py-3 text-ui-caption text-foreground-subtle">
              <span>{error}</span>
              <button type="button" className={buttonClass("secondary", "sm")} onClick={() => void load()}>
                {l("重试", "Retry")}
              </button>
            </div>
          )}
          <div className={`transition-opacity ${paging ? "opacity-55 delay-150" : ""}`} aria-busy={paging || undefined}>
            {archive.entries.length === 0 ? (
              <div className="hs-card rounded-xl">
                <EmptyState title={l("暂时还没有多信源事件", "No multi-source stories yet")}>
                  {l("有多个来源共同报道的事件会归档在这里。", "Stories covered by multiple independent sources will be archived here.")}
                </EmptyState>
              </div>
            ) : (
              <ol className="hs-card divide-y divide-line/60 overflow-hidden">
                {archive.entries.map((entry) => (
                  <StoryArchiveCard key={entry.publicId} entry={entry} />
                ))}
              </ol>
            )}
          </div>
          <Pagination page={archive.page} pageCount={archive.pageCount} href={href} />
        </>
      )}
    </div>
  );
}
