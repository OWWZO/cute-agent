// Adapted from AIHOT open-source frontend routes/story.tsx (MIT).
// Brand text stays AI热点; data comes from the cute hotspot public API.
import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { Link, useParams } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { StoryDetail as StoryDetailModel, StoryReportView } from "@/services/hotspot/types";
import { beijingDay } from "../components";
import { applySeo } from "../seo";
import { HotspotShellProvider, useHotspotShell } from "../shell/context";
import { PhoneBar } from "../shell/shell";
import { Badge, EmptyState, PillTabs, ReadingLayout, Select, SelectedBadge, buttonClass } from "../shell/ui";
import { IconCalendar, IconChevronLeft, IconChevronRight, IconClock, IconDoc, IconUsers } from "../shell/icons";
import { beijingTime, formatCount, monthDay, monthDayTime, relativeTime } from "../Hot/parts";
import { HeatChart, useSwapped } from "./parts";

const STATUS = {
  active: { zh: "持续更新", en: "Developing", tone: "hot" },
  watching: { zh: "观察中", en: "Watching", tone: "amber" },
  settled: { zh: "历史事件", en: "Past story", tone: "neutral" },
} as const;

// Section anchors keep the old page's ids so shared links still land in the right place.
const SECTIONS = { overview: "event-overview", reports: "event-reports", heat: "event-heat" } as const;

/** A main-column card: 17px title, 24px padding. */
function Panel({
  id,
  title,
  sub,
  right,
  children,
  className = "",
}: {
  id?: string;
  title: ReactNode;
  sub?: ReactNode;
  right?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section id={id} className={`hs-card scroll-mt-[calc(var(--bar-h)+64px)] p-5 hs-lg:p-6 ${className}`}>
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0">
          <h2 className="text-ui-lg font-[650] leading-[1.5] text-foreground">{title}</h2>
          {sub && <p className="mt-0.5 text-ui-sm text-foreground-subtle">{sub}</p>}
        </div>
        {right && <div className="shrink-0 text-ui-xs text-foreground-subtle">{right}</div>}
      </div>
      <div className="mt-3.5">{children}</div>
    </section>
  );
}

/** A rail card: 14px title, 22px padding. */
function RailCard({
  title,
  right,
  children,
  className = "",
}: {
  title: ReactNode;
  right?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={`hs-card p-5 hs-lg:p-[22px] ${className}`}>
      <div className="flex items-baseline justify-between gap-3">
        <h2 className="text-ui-base font-[650] text-foreground">{title}</h2>
        {right && <span className="num text-ui-xs text-foreground-subtle">{right}</span>}
      </div>
      <div className="mt-2">{children}</div>
    </section>
  );
}

// Touch screens: a 44px hit area from a text button's top down into the space under it.
const HIT_BELOW =
  "relative hs-touch:before:absolute hs-touch:before:inset-x-0 hs-touch:before:top-0 hs-touch:before:h-11 hs-touch:before:content-['']";

/** One report on the story timeline: time, source and marks, title, a summary that opens on demand. */
function TimelineRow({ r }: { r: StoryReportView }) {
  const { l, to } = useHotspotShell();
  const [open, setOpen] = useState(false);
  const [clamped, setClamped] = useState(false);
  const ref = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    const el = ref.current;
    if (el && !open) setClamped(el.scrollHeight > 2 * parseFloat(getComputedStyle(el).lineHeight) + 1);
  }, [r.summary, open]);
  return (
    <li className="grid gap-x-3 border-b border-line/60 py-4 last:border-b-0 hs-lg:grid-cols-[48px_minmax(0,1fr)]">
      <time dateTime={r.publishedAt ?? undefined} className="mono text-ui-caption leading-[20px] text-foreground-subtle">
        {beijingTime(r.publishedAt)}
      </time>
      <div className="min-w-0">
        <div className="mt-1 flex min-w-0 flex-wrap items-center gap-1.5 text-ui-caption leading-[20px] text-foreground-subtle hs-lg:mt-0">
          <span className="min-w-0 truncate">{r.source.name}</span>
          {r.selected && <SelectedBadge />}
        </div>
        <Link
          viewTransition
          to={to(`/items/${r.id}`)}
          className="mt-1 block text-ui-lg font-[650] leading-[1.6] text-foreground transition-colors hover:text-action hs-lg:text-ui-base"
        >
          {r.title}
        </Link>
        {r.summary && (
          <>
            <p ref={ref} className={`mt-1 text-ui-base leading-[1.75] text-foreground-subtle ${open ? "" : "line-clamp-2"}`}>
              {r.summary}
            </p>
            {(clamped || open) && (
              <button
                type="button"
                onClick={() => setOpen(!open)}
                aria-expanded={open}
                className={`mt-1 text-ui-sm text-foreground-subtle transition-colors hover:text-action ${HIT_BELOW}`}
              >
                {open ? l("收起摘要", "Hide summary") : l("展开摘要", "Show summary")}
              </button>
            )}
          </>
        )}
      </div>
    </li>
  );
}

type Filter = "all" | "official" | "selected";
type Order = "desc" | "asc";

/** Scrollspy over the section anchors, plus a jump that keeps the tab in step. */
function useCurrentSection(sections: string[]): [string, (id: string) => void] {
  const [reading, setReading] = useState(sections[0] ?? SECTIONS.overview);
  const key = sections.join(",");
  useEffect(() => {
    const ids = key.split(",").filter(Boolean);
    let frame = 0;
    const update = () => {
      frame = 0;
      const line = window.innerHeight * 0.35;
      let current = ids[0] ?? SECTIONS.overview;
      for (const id of ids) {
        const el = document.getElementById(id);
        if (el && el.getBoundingClientRect().top <= line) current = id;
      }
      setReading((prev) => (prev === current ? prev : current));
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener("scroll", onScroll, { passive: true });
    window.addEventListener("resize", onScroll);
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener("scroll", onScroll);
      window.removeEventListener("resize", onScroll);
    };
  }, [key]);
  const goSection = useCallback((id: string) => {
    setReading(id);
    const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    document.getElementById(id)?.scrollIntoView({ behavior: reduced ? "auto" : "smooth", block: "start" });
  }, []);
  return [reading, goSection];
}

export default function StoryDetail() {
  const { publicId } = useParams<{ publicId: string }>();
  const { l, english, base } = useHotspotShell();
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
        if (signal?.aborted) return;
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    // english: refetch so the API returns the other language's content.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [publicId, english]
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    applySeo({
      title: story?.title ?? l("事件详情", "Story details"),
      description: story?.digest ?? story?.summary,
      path: publicId ? `${base}/story/${publicId}` : `${base}/stories`,
      type: "article",
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [publicId, story, english]);

  if (loading && !story) {
    return (
      <div className="mx-auto max-w-[var(--container-content)] pb-10" aria-busy="true" aria-label={l("正在整理事件时间线…", "Loading story…")}>
        <PhoneBar back={{ to: "/hot", zh: "热点", en: "Trending" }} title={l("事件详情", "Story details")} />
        <div className="max-w-[var(--container-content)] pt-3 hs-lg:pt-4">
          <div className="skeleton h-5 w-32" />
          <div className="skeleton mt-3 h-10 w-4/5" />
          <div className="skeleton mt-2 h-10 w-3/5" />
          <div className="skeleton mt-4 h-4 w-72" />
        </div>
        <div className="hs-card mt-6 p-5 hs-lg:p-6">
          <div className="skeleton h-6 w-36" />
          <div className="skeleton mt-4 h-4 w-full" />
          <div className="skeleton mt-2 h-4 w-full" />
          <div className="skeleton mt-2 h-4 w-2/3" />
        </div>
        <div className="hs-card mt-4 p-5 hs-lg:mt-6 hs-lg:p-6">
          <div className="skeleton h-6 w-32" />
          {[0, 1, 2].map((i) => (
            <div key={i} className="mt-5">
              <div className="skeleton h-4 w-40" />
              <div className="skeleton mt-2 h-6 w-3/5" />
              <div className="skeleton mt-2 h-4 w-4/5" />
            </div>
          ))}
        </div>
      </div>
    );
  }

  if (error || !story) {
    return (
      <div className="mx-auto max-w-[var(--container-content)] pb-10">
        <PhoneBar back={{ to: "/hot", zh: "热点", en: "Trending" }} title={l("事件详情", "Story details")} />
        <div className="hs-card mt-4 rounded-xl">
          <EmptyState
            title={l("事件加载失败", "Couldn't load this story")}
            action={
              <button type="button" className={buttonClass("secondary", "md")} onClick={() => void load()}>
                {l("重试", "Retry")}
              </button>
            }
          >
            {error || l("事件不存在", "Story not found")}
          </EmptyState>
        </div>
      </div>
    );
  }

  return <StoryDetailContent story={story} />;
}

export function StoryDetailContent({ story }: { story: StoryDetailModel }) {
  // Self-contained so the content can render outside PublicLayout (tests, previews);
  // nested inside the layout provider it resolves to the same shell values.
  return (
    <HotspotShellProvider>
      <StoryDetailInner story={story} />
    </HotspotShellProvider>
  );
}

function StoryDetailInner({ story }: { story: StoryDetailModel }) {
  const { l, english, to } = useHotspotShell();
  const [filter, setFilter] = useState<Filter>("all");
  const [order, setOrder] = useState<Order>("desc");
  const status = STATUS[story.status];
  // A settled story nobody watched (history pages) has no heat to explain or chart.
  const observed =
    story.status !== "settled" || story.heat.length > 0 || story.whyHot.participants48h > 0 || story.whyHot.rank !== null;
  const sections = observed ? [SECTIONS.overview, SECTIONS.reports, SECTIONS.heat] : [SECTIONS.overview, SECTIONS.reports];
  const [reading, goSection] = useCurrentSection(sections);
  const counts = {
    all: story.timeline.length,
    official: story.timeline.filter((r) => r.source.firstParty).length,
    selected: story.timeline.filter((r) => r.selected).length,
  };
  const shown: Filter = counts[filter] > 0 ? filter : "all";
  const resorted = useSwapped(`${shown}:${order}`);
  const filters = [
    { key: "all", label: l("全部报道", "All reports"), count: counts.all },
    { key: "official", label: l("官方一手", "Official"), count: counts.official },
    { key: "selected", label: l("精选报道", "Top picks"), count: counts.selected },
  ].filter((f) => f.key === "all" || f.count > 0);
  const days = useMemo(() => {
    const list = story.timeline.filter((r) => (shown === "official" ? r.source.firstParty : shown === "selected" ? r.selected : true));
    const at = (r: StoryReportView) => (r.publishedAt ? Date.parse(r.publishedAt) : 0);
    const sorted = [...list].sort((a, b) => (order === "desc" ? at(b) - at(a) : at(a) - at(b)));
    const groups: Array<{ day: string; entries: StoryReportView[] }> = [];
    for (const r of sorted) {
      const day = beijingDay(r.publishedAt);
      const lastGroup = groups[groups.length - 1];
      if (lastGroup?.day === day) lastGroup.entries.push(r);
      else groups.push({ day, entries: [r] });
    }
    return groups;
  }, [story.timeline, shown, order]);
  const developments = useMemo(
    () =>
      [...story.developments].sort((a, b) => {
        const at = (v: string | null) => (v ? Date.parse(v) : 0);
        return order === "desc" ? at(b.firstReportAt) - at(a.firstReportAt) : at(a.firstReportAt) - at(b.firstReportAt);
      }),
    [story.developments, order]
  );
  const overview = story.digest
    ? {
        label: l("AI 综述", "AI summary"),
        text: story.digest,
        note: story.digestUpdatedAt
          ? l(
              `AI 根据报道生成 · ${relativeTime(story.digestUpdatedAt, false)}更新`,
              `Written by AI from the coverage · updated ${relativeTime(story.digestUpdatedAt, true)}`
            )
          : l("AI 根据报道生成", "Written by AI from the coverage"),
      }
    : story.summary
      ? { label: l("事件摘要", "Story summary"), text: story.summary, note: null }
      : story.excerpt
        ? { label: l("报道摘要", "Report excerpt"), text: story.excerpt.text, note: l(`摘自 ${story.excerpt.sourceName}`, `From ${story.excerpt.sourceName}`) }
        : null;
  const officialCount = counts.official || story.officialReports.length;
  const showOfficial = () => {
    setFilter("official");
    goSection(SECTIONS.reports);
  };
  const orderSelect = (label: string) => (
    <Select value={order} onChange={(e) => setOrder(e.target.value as Order)} aria-label={label}>
      <option value="desc">{l("最新在前", "Newest first")}</option>
      <option value="asc">{l("最早在前", "Oldest first")}</option>
    </Select>
  );

  const aside = (
    <>
      {observed && (
        <RailCard title={l("为什么热", "Why it's trending")}>
          <p className="text-ui-sm leading-[1.75] text-foreground-subtle">
            {english ? (
              <>
                In the last 48 hours,{" "}
                <b className="num font-semibold text-foreground">{formatCount(story.whyHot.participants48h, true)}</b>{" "}
                {story.whyHot.participants48h === 1 ? "account or organization" : "accounts or organizations"} covered or discussed
                this story, <b className="num font-semibold text-foreground">{formatCount(story.whyHot.newParticipants6h, true)}</b> of them
                new in the last 6 hours.
              </>
            ) : (
              <>
                过去 48 小时，有 <b className="num font-semibold text-foreground">{story.whyHot.participants48h}</b>{" "}
                个账号或机构报道、讨论了这件事，最近 6 小时新增{" "}
                <b className="num font-semibold text-foreground">{story.whyHot.newParticipants6h}</b> 个。
              </>
            )}
          </p>
          {!story.whyHot.observationComplete && (
            <p className="mt-2 text-ui-caption leading-relaxed text-foreground-subtle">
              {l("部分来源近期更新不完整，实际讨论范围可能更大。", "Some sources haven't updated fully recently, so the actual discussion may be larger.")}
            </p>
          )}
          <p className="mt-2 text-ui-caption text-foreground-subtle">
            <span className="num">{story.whyHot.recentReports24h}</span>
            {l(" 篇近期报道", story.whyHot.recentReports24h === 1 ? " recent report" : " recent reports")}
            {story.whyHot.rank && (
              <>
                <span className="mx-1">·</span>
                <Link to={to("/hot")} className="text-action hover:underline">
                  {l(`热点榜第 ${story.whyHot.rank} 名`, `No. ${story.whyHot.rank} on Trending`)}
                </Link>
              </>
            )}
          </p>
        </RailCard>
      )}
      {story.officialReports.length > 0 && (
        <RailCard title={l("官方一手", "Official")} right={l(`${officialCount} 篇`, `${officialCount} ${officialCount === 1 ? "report" : "reports"}`)}>
          <p className="text-ui-caption text-foreground-subtle">{l("直接了解当事方的说法", "Straight from those involved")}</p>
          <ul className="mt-1 divide-y divide-line/60">
            {story.officialReports.slice(0, 5).map((r) => (
              <li key={r.id} className="py-3">
                <div className="truncate text-ui-xs text-foreground-subtle">{r.source.name}</div>
                <Link
                  viewTransition
                  to={to(`/items/${r.id}`)}
                  className="group mt-1 block text-ui-caption font-semibold leading-[1.6] text-foreground transition-colors hover:text-action"
                >
                  {r.title}
                  <IconChevronRight size={13} className="ml-0.5 inline -translate-y-px text-foreground-subtle transition-transform group-hover:translate-x-0.5" />
                </Link>
              </li>
            ))}
          </ul>
          {counts.official > 0 && (
            <button type="button" onClick={showOfficial} className={`text-ui-caption text-foreground-subtle transition-colors hover:text-action ${HIT_BELOW}`}>
              {l("在时间线筛选全部官方报道", "Show all official reports in the timeline")}
            </button>
          )}
        </RailCard>
      )}
      {story.topics.length > 0 && (
        <RailCard title={l("主题", "Topics")}>
          <div className="flex flex-wrap gap-1.5 hs-touch:gap-y-4.5">
            {story.topics.map((topic) => (
              <Link key={topic.slug} viewTransition to={to(`/topics/${topic.slug}`)} className="chip">
                {topic.name}
              </Link>
            ))}
          </div>
        </RailCard>
      )}
      <RailCard title={l("事件记录", "About this story")} className="hidden hs-side:block">
        <dl className="space-y-2 text-ui-sm">
          {story.firstReportAt && (
            <div className="flex justify-between gap-3">
              <dt className="text-foreground-subtle">{l("最早报道", "First reported")}</dt>
              <dd className="num text-foreground">
                <time dateTime={story.firstReportAt}>{monthDayTime(story.firstReportAt, english)}</time>
              </dd>
            </div>
          )}
          {story.latestAt && (
            <div className="flex justify-between gap-3">
              <dt className="text-foreground-subtle">{l("最近更新", "Last updated")}</dt>
              <dd className="num text-foreground">
                <time dateTime={story.latestAt}>{monthDayTime(story.latestAt, english)}</time>
              </dd>
            </div>
          )}
        </dl>
        <p className="mt-3 border-t border-line/60 pt-3 text-ui-caption leading-relaxed text-foreground-subtle">
          {l("同一事件的报道集中在这里，新的进展会继续补充。", "All the reports on this story are gathered here, and new updates will be added as they come.")}
        </p>
      </RailCard>
    </>
  );

  return (
    <div className="mx-auto max-w-[var(--container-content)] pb-10">
      <PhoneBar back={{ to: "/hot", zh: "热点", en: "Trending" }} title={story.title} />
      <nav aria-label={l("位置", "Breadcrumb")} className="hidden items-center gap-2.5 pb-5 pt-4 text-ui-caption text-foreground-subtle hs-lg:flex">
        <Link
          to={to("/hot")}
          className="relative inline-flex items-center gap-1.5 transition-colors hover:text-foreground hs-touch:before:absolute hs-touch:before:inset-x-0 hs-touch:before:top-1/2 hs-touch:before:h-11 hs-touch:before:-translate-y-1/2 hs-touch:before:content-['']"
        >
          <IconChevronLeft size={15} />
          {l("热点榜", "Trending")}
        </Link>
        <span className="h-3 w-px bg-line-strong" aria-hidden="true" />
        <span>{l("事件详情", "Story details")}</span>
      </nav>

      <header className="max-w-[var(--container-content)] pt-3 hs-lg:pt-0">
        <div className="flex items-center gap-2 text-ui-caption text-foreground-subtle">
          {story.status !== "settled" && l("热点事件", "Trending story")}
          <Badge tone={status.tone}>{l(status.zh, status.en)}</Badge>
        </div>
        <h1 data-page-title="" className="mt-2.5 text-display-sm font-bold leading-[1.5] tracking-[-0.01em] text-foreground hs-lg:mt-3 hs-lg:text-display-lg hs-lg:font-bold">
          {story.title}
        </h1>
        <div className="mt-3 flex flex-wrap items-center gap-x-5 gap-y-1 text-ui-sm text-foreground-subtle">
          <span className="inline-flex items-center gap-1.5">
            <IconDoc size={15} className="text-foreground-subtle" />
            <b className="num font-semibold text-foreground">{story.reportCount}</b>
            {l(" 篇报道", story.reportCount === 1 ? " report" : " reports")}
          </span>
          <span className="inline-flex items-center gap-1.5">
            <IconUsers size={15} className="text-foreground-subtle" />
            <b className="num font-semibold text-foreground">{story.sourceCount}</b>
            {l(" 个报道来源", story.sourceCount === 1 ? " source" : " sources")}
          </span>
          {story.firstReportAt && (
            <span className="inline-flex items-center gap-1.5">
              <IconCalendar size={15} className="text-foreground-subtle" />
              {english ? (
                <>
                  First reported
                  <b className="num font-semibold text-foreground">
                    <time dateTime={story.firstReportAt}>{monthDay(story.firstReportAt, true)}</time>
                  </b>
                </>
              ) : (
                <>
                  <b className="num font-semibold text-foreground">
                    <time dateTime={story.firstReportAt}>{monthDay(story.firstReportAt, false)}</time>
                  </b>
                  首报
                </>
              )}
            </span>
          )}
          {story.latestAt && (
            <span className="inline-flex items-center gap-1.5">
              <IconClock size={15} className="text-foreground-subtle" />
              {english ? `Updated ${relativeTime(story.latestAt, true)}` : `${relativeTime(story.latestAt, false)}更新`}
            </span>
          )}
        </div>
      </header>

      <div className="hs-bleed sticky top-[var(--bar-h)] z-20 mt-5 bg-[var(--apple-material)] py-2  hs-lg:mx-0 hs-lg:px-0">
        <PillTabs
          size="sm"
          layoutId="story-sections"
          label={l("事件内容导航", "Story sections")}
          active={reading}
          onSelect={goSection}
          items={[
            { key: SECTIONS.overview, label: l("事件概览", "Overview") },
            { key: SECTIONS.reports, label: l("报道时间线", "Coverage timeline"), count: story.reportCount },
            ...(observed ? [{ key: SECTIONS.heat, label: l("热度走势", "Heat") }] : []),
          ]}
        />
      </div>

      <ReadingLayout aside={aside}>
        <div className="flex min-w-0 flex-col gap-4 hs-lg:gap-6">
          <Panel id={SECTIONS.overview} title={l("先了解这件事", "The story so far")} right={overview?.label}>
            {overview ? (
              <>
                <p className="whitespace-pre-line text-ui-lg leading-[1.85] text-foreground">{overview.text}</p>
                {overview.note && <p className="mt-2 text-ui-caption text-foreground-subtle">{overview.note}</p>}
              </>
            ) : (
              <p className="text-ui-caption text-foreground-subtle">
                {l("暂时还没有综述，先看下面的报道时间线。", "No summary yet. Start with the coverage timeline below.")}
              </p>
            )}
            {story.latest && (
              <div className="-mx-5 mt-5 border-t border-line/60 px-5 pt-4 hs-lg:-mx-6 hs-lg:px-6">
                <div className="flex items-center gap-2.5 text-ui-caption">
                  <span className="font-semibold text-foreground">{l("最新进展", "Latest update")}</span>
                  {story.latestAt && <span className="num text-foreground-subtle">{monthDayTime(story.latestAt, english)}</span>}
                </div>
                {story.latestReportId ? (
                  <Link
                    viewTransition
                    to={to(`/items/${story.latestReportId}`)}
                    className="group mt-1.5 inline text-ui-base leading-[1.7] text-foreground transition-colors hover:text-action"
                  >
                    {story.latest}
                    <IconChevronRight size={14} className="ml-0.5 inline -translate-y-px text-foreground-subtle transition-transform group-hover:translate-x-0.5" />
                  </Link>
                ) : (
                  <p className="mt-1.5 text-ui-base leading-[1.7] text-foreground">{story.latest}</p>
                )}
              </div>
            )}
          </Panel>

          {story.developments.length > 1 && (
            <Panel
              title={l("事件进展", "Updates")}
              sub={l(`${story.developments.length} 个进展`, `${story.developments.length} updates`)}
              right={orderSelect(l("事件进展排序", "Sort updates"))}
            >
              <ol className="relative space-y-4 pl-5 before:absolute before:bottom-2 before:left-[3px] before:top-2 before:w-px before:bg-line">
                {developments.map((d) => (
                  <li key={d.factId} className="relative">
                    <span
                      className={`absolute -left-5 top-[7px] size-[7px] rounded-full border-4 bg-card ${
                        d.factId === story.developments[0]?.factId ? "bg-action" : "bg-line-strong"
                      }`}
                      aria-hidden="true"
                    />
                    <div className="num text-ui-caption text-foreground-subtle">
                      {d.firstReportAt && <>{monthDayTime(d.firstReportAt, english)} · </>}
                      {d.reportCount}
                      {l(" 篇报道", d.reportCount === 1 ? " report" : " reports")}
                    </div>
                    <Link
                      viewTransition
                      to={to(`/items/${d.representative.id}`)}
                      className="mt-0.5 block text-ui-lg font-semibold leading-snug text-foreground transition-colors hover:text-action"
                    >
                      {d.title}
                    </Link>
                    <div className="mt-0.5 truncate text-ui-sm text-foreground-subtle">
                      {d.representative.source.name}
                      {l("：", ": ")}
                      {d.representative.title}
                    </div>
                  </li>
                ))}
              </ol>
            </Panel>
          )}

          <Panel
            id={SECTIONS.reports}
            title={l("报道时间线", "Coverage timeline")}
            sub={l("沿着报道，了解事件的不同侧面。", "Follow the coverage to see the story from different sides.")}
            right={orderSelect(l("报道时间线排序", "Sort coverage timeline"))}
          >
            {filters.length > 1 && (
              <PillTabs
                size="xs"
                layoutId="story-report-filter"
                label={l("报道筛选", "Filter reports")}
                active={shown}
                onSelect={(k) => setFilter(k as Filter)}
                items={filters}
              />
            )}
            <div key={`${shown}:${order}`} className={resorted ? "anim-fade-in" : undefined}>
              {days.length === 0 ? (
                <p className="py-10 text-center text-ui-caption text-foreground-subtle">{l("这个筛选下没有报道。", "No reports match this filter.")}</p>
              ) : (
                days.map(({ day, entries: rows }) => (
                  <div key={day || "unknown"}>
                    <div className="pb-0.5 pt-5 text-ui-base font-semibold text-foreground">
                      {day ? monthDay(day, english) : l("时间未知", "Unknown date")}
                    </div>
                    <ol>
                      {rows.map((r) => (
                        <TimelineRow key={r.id} r={r} />
                      ))}
                    </ol>
                  </div>
                ))
              )}
            </div>
            {story.reportCount > story.timeline.length && (
              <p className="pt-3 text-center text-ui-caption text-foreground-subtle">
                {l(
                  `显示最近 ${story.timeline.length} 篇，共 ${story.reportCount} 篇报道。`,
                  `Showing the latest ${story.timeline.length} of ${story.reportCount} reports.`
                )}
              </p>
            )}
          </Panel>

          {observed && (
            <Panel id={SECTIONS.heat} title={l("本事件热度走势", "Heat over time")}>
              <HeatChart points={story.heat} />
            </Panel>
          )}

          {story.related.length > 0 && (
            <Panel title={l("相关事件", "Related stories")}>
              <ul className="-my-1 divide-y divide-line/60">
                {story.related.map((r) => (
                  <li key={r.publicId}>
                    <Link viewTransition to={to(`/story/${r.publicId}`)} className="group flex items-baseline gap-3 py-3">
                      {r.relation === "storyline" && (
                        <span className="shrink-0 text-ui-caption text-foreground-subtle">{l("同一故事线", "Same storyline")}</span>
                      )}
                      <span className="min-w-0 flex-1 text-ui-base font-normal text-foreground transition-colors group-hover:text-action">
                        {r.title}
                      </span>
                      <IconChevronRight size={14} className="shrink-0 self-center text-foreground-subtle" />
                    </Link>
                  </li>
                ))}
              </ul>
            </Panel>
          )}
        </div>
      </ReadingLayout>
    </div>
  );
}
