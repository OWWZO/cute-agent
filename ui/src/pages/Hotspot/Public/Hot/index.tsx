// Adapted from AIHOT open-source frontend routes/hot.tsx (MIT).
// Brand text stays AI热点; data comes from the cute hotspot public API.
import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { HotResponse } from "@/services/hotspot/types";
import { applySeo } from "../seo";
import { useHotspotShell } from "../shell/context";
import { PhoneBar } from "../shell/shell";
import { Badge, EmptyState, buttonClass } from "../shell/ui";
import { IconChevronDown, IconInfo } from "../shell/icons";
import { Delta, Faces, Sparkline, formatCount, monthDayTime } from "./parts";

type HotEntry = HotResponse["entries"][number];

const BADGES: Record<string, { zh: string; en: string; tone: "hot" | "accent" | "amber"; hintZh: string; hintEn: string }> = {
  surge: { zh: "爆", en: "Surging", tone: "hot", hintZh: "讨论快速增加", hintEn: "Discussion is growing fast" },
  new: { zh: "新", en: "Just in", tone: "accent", hintZh: "首报 6 小时内", hintEn: "First reported in the last 6 hours" },
  rising: { zh: "发酵中", en: "Heating up", tone: "amber", hintZh: "讨论仍在增加", hintEn: "Discussion is still growing" },
};

const RANK_COLOR = ["text-action", "text-foreground", "text-foreground"];
const rankColor = (rank: number) => RANK_COLOR[rank - 1] ?? "text-foreground-subtle";
const pad = (rank: number) => String(rank).padStart(2, "0");

/** "某媒体、某账号 等 4 个来源 · 7 位参与者". */
function Voices({ e }: { e: HotEntry }) {
  const { l, english } = useHotspotShell();
  const names = e.sourceNames.slice(0, 2);
  const others = e.sourceCount - names.length;
  return (
    <span className="min-w-0 text-ui-sm leading-snug text-foreground-subtle">
      <span className="whitespace-nowrap">
        {english ? (
          names.length === 0 ? (
            <>
              {e.sourceCount} {e.sourceCount === 1 ? "source" : "sources"}
            </>
          ) : others > 0 ? (
            <>
              <span className="text-foreground-subtle">{names.join(", ")}</span> and {others} more
            </>
          ) : (
            <>
              Covered by <span className="text-foreground-subtle">{names.join(" and ")}</span>
            </>
          )
        ) : (
          <>
            {names.length > 0 && <span className="text-foreground-subtle">{names.join("、")}</span>}
            {e.sourceCount > names.length ? ` 等 ${e.sourceCount} 个来源` : names.length ? " 报道" : `${e.sourceCount} 个来源`}
          </>
        )}
      </span>
      <span className="mx-1.5 text-foreground-subtlest">·</span>
      <span className="whitespace-nowrap">
        <span className="num">{formatCount(e.participantCount, english)}</span>
        {l(" 位参与者", e.participantCount === 1 ? " participant" : " participants")}
      </span>
    </span>
  );
}

function Badges({ e }: { e: HotEntry }) {
  const { l } = useHotspotShell();
  return (
    <>
      {e.badges
        .filter((b) => BADGES[b])
        .map((b) => (
          <Badge key={b} tone={BADGES[b]!.tone} title={l(BADGES[b]!.hintZh, BADGES[b]!.hintEn)}>
            {l(BADGES[b]!.zh, BADGES[b]!.en)}
          </Badge>
        ))}
    </>
  );
}

/** The whole card opens the event; the title carries the link and stretches over the card. */
function StoryLink({ e, className }: { e: HotEntry; className: string }) {
  const { to } = useHotspotShell();
  return (
    <Link
      viewTransition
      to={to(`/story/${e.story.publicId}`)}
      className={`transition-colors after:absolute after:inset-0 after:content-[''] ${className}`}
    >
      {e.story.title}
    </Link>
  );
}

/**
 * The lead card's picture slot when the story has no picture of its own: its day of heat, drawn
 * large on a faint wash, with where it peaked.
 */
function HeatPanel({ e }: { e: HotEntry }) {
  const { l, english } = useHotspotShell();
  const seen = e.spark.filter((v): v is number => v !== null);
  const peak = Math.max(...seen);
  const peakAt = e.spark.findIndex((v) => v === peak);
  return (
    <div className="order-first flex aspect-[2/1] flex-col rounded-xl bg-action-soft/60 p-4 border border-line/60 xl:order-none xl:aspect-[16/10] dark:bg-action-soft">
      <div className="flex items-baseline justify-between text-ui-xs text-foreground-subtle">
        <span className="font-semibold text-foreground-subtle">{l("24 小时热度", "24-hour heat")}</span>
        <span>
          {l("峰值 ", "Peak ")}
          <span className="mono text-foreground">{formatCount(Math.round(peak), english)}</span>
          {peakAt >= 0 && (
            <span>
              {" · "}
              {peakAt === e.spark.length - 1
                ? l("当前", "now")
                : l(`${e.spark.length - 1 - peakAt} 小时前`, `${e.spark.length - 1 - peakAt}h ago`)}
            </span>
          )}
        </span>
      </div>
      <Sparkline values={e.spark} className="mt-3 min-h-0 w-full flex-1" />
      <div className="mt-2 flex justify-between text-ui-xs text-foreground-subtle">
        <span>{l("24 小时前", "24h ago")}</span>
        <span>{l("现在", "Now")}</span>
      </div>
    </div>
  );
}

/** No. 1: the event people are talking about most, with its picture, digest, latest turn and day of heat. */
function Lead({ e }: { e: HotEntry }) {
  const { l, english } = useHotspotShell();
  const panel = !e.cover && e.spark.filter((v) => v !== null).length >= 3;
  return (
    <article className="hs-card hs-card-hover group relative flex flex-col overflow-hidden p-5 hs-sm:p-6">
      <div className="flex items-center gap-2.5">
        <span className={`mono text-ui-caption font-bold tracking-normal ${rankColor(e.rank)}`}>NO.{pad(e.rank)}</span>
        <Badges e={e} />
        <Delta trend={e.trend} pct={e.trendPct} className="ml-auto" />
      </div>
      <div className={`mt-4 grid gap-5 ${e.cover || panel ? "xl:grid-cols-[minmax(0,1fr)_minmax(0,0.72fr)] xl:gap-7" : ""}`}>
        <div className="min-w-0">
          <h2 className="text-ui-xl font-bold leading-[1.4] tracking-[-0.01em] text-foreground hs-sm:text-display-sm hs-lg:text-display-sm hs-lg:leading-[1.38]">
            <StoryLink e={e} className="group-hover:text-action" />
          </h2>
          {e.summary && <p className="mt-3 line-clamp-3 text-ui-base leading-[1.75] text-foreground-subtle">{e.summary}</p>}
        </div>
        {e.cover ? (
          <div className="hs-well order-first overflow-hidden rounded-xl xl:order-none">
            <img
              src={e.cover.url}
              width={e.cover.width ?? undefined}
              height={e.cover.height ?? undefined}
              alt=""
              loading="eager"
              fetchPriority="high"
              decoding="async"
              className="aspect-[16/9] size-full object-cover transition-transform duration-(--dur-move) group-hover:scale-[1.02] xl:aspect-[16/10]"
            />
          </div>
        ) : (
          panel && <HeatPanel e={e} />
        )}
      </div>
      <div className="mt-auto flex flex-wrap items-end gap-x-6 gap-y-4 pt-5">
        <div className="min-w-0 flex-[1_1_18rem] space-y-2.5">
          {e.latest && (
            <p className="line-clamp-2 text-ui-caption leading-[1.7] text-foreground">
              <span className="mr-2 text-ui-caption font-semibold text-action">{l("最新进展", "Latest update")}</span>
              {e.latest}
            </p>
          )}
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1.5">
            <Faces participants={e.participants} total={e.participantCount} size={24} />
            <Voices e={e} />
          </div>
        </div>
        <div className="flex w-full shrink-0 items-end justify-between gap-5 hs-sm:ml-auto hs-sm:w-auto hs-sm:justify-end">
          {!panel && <Sparkline values={e.spark} className="h-10 w-[140px]" />}
          <div className="text-right">
            <div className="mono text-display-md font-semibold leading-none  text-foreground">
              {formatCount(Math.round(e.heat), english)}
            </div>
            <div className="mt-1 text-ui-xs text-foreground-subtle">{l("热度指数", "Heat index")}</div>
          </div>
        </div>
      </div>
    </article>
  );
}

/** No. 2 and 3: the same card, smaller, without the picture. */
function Runner({ e }: { e: HotEntry }) {
  const { l, english } = useHotspotShell();
  return (
    <article className="hs-card hs-card-hover group relative flex flex-col px-5 py-4">
      <div className="flex items-center gap-2.5">
        <span className={`mono text-ui-caption font-bold tracking-[0.16em] ${rankColor(e.rank)}`}>NO.{pad(e.rank)}</span>
        <Badges e={e} />
        <Delta trend={e.trend} pct={e.trendPct} className="ml-auto" />
      </div>
      <h2 className="mt-2.5 line-clamp-2 text-ui-lg font-[650] leading-[1.5] text-foreground">
        <StoryLink e={e} className="group-hover:text-action" />
      </h2>
      {e.summary && <p className="mt-1.5 line-clamp-2 text-ui-caption leading-[1.7] text-foreground-subtle hs-lg:line-clamp-1">{e.summary}</p>}
      <div className="mt-auto flex flex-wrap items-end justify-between gap-x-4 gap-y-2 pt-3">
        <div className="flex min-w-0 flex-col gap-1.5">
          <Faces participants={e.participants} total={e.participantCount} size={20} />
          <span className="text-ui-caption text-foreground-subtle">
            <span className="whitespace-nowrap">
              <span className="num">{e.sourceCount}</span>
              {l(" 个来源", e.sourceCount === 1 ? " source" : " sources")}
            </span>{" "}
            ·{" "}
            <span className="whitespace-nowrap">
              <span className="num">{formatCount(e.participantCount, english)}</span>
              {l(" 位参与者", e.participantCount === 1 ? " participant" : " participants")}
            </span>
          </span>
        </div>
        <div className="ml-auto flex items-end gap-3">
          <Sparkline values={e.spark} className="h-7 w-[92px]" />
          <span className="mono text-display-sm font-semibold leading-none  text-foreground">
            {formatCount(Math.round(e.heat), english)}
          </span>
        </div>
      </div>
    </article>
  );
}

/** No. 4–10: a row each, with a line of the digest, faces, the day of heat and the index. */
function Row({ e }: { e: HotEntry }) {
  const { l, english } = useHotspotShell();
  return (
    <li className="group relative grid grid-cols-[30px_minmax(0,1fr)] items-start gap-x-3 px-4 py-3 transition-colors hover:bg-surface-sunken/70 hs-sm:px-5 hs-wide:grid-cols-[44px_minmax(0,1fr)_auto_104px_76px] hs-wide:items-center hs-wide:gap-x-6 hs-wide:px-6 hs-wide:py-3.5 dark:hover:bg-fill-2">
      <span
        className={`mono text-ui-lg font-semibold leading-[24px] hs-wide:text-ui-lg ${rankColor(e.rank)}`}
        aria-label={l(`热度排名第 ${e.rank} 位`, `No. ${e.rank} by heat`)}
      >
        {pad(e.rank)}
      </span>
      <div className="min-w-0">
        <h3 className="text-ui-lg font-[650] leading-[1.55] text-foreground">
          <StoryLink e={e} className="group-hover:text-action" />
          {e.badges.some((b) => BADGES[b]) && (
            <span className="ml-2 inline-flex translate-y-[-2px] gap-1 align-middle">
              <Badges e={e} />
            </span>
          )}
        </h3>
        {e.summary && <p className="mt-0.5 line-clamp-2 text-ui-caption leading-[1.65] text-foreground-subtle hs-wide:line-clamp-1">{e.summary}</p>}
        <div className="mt-2 flex items-center gap-2.5 hs-wide:hidden">
          <Faces participants={e.participants} total={e.participantCount} size={20} />
          <span className="text-ui-caption text-foreground-subtle">
            <span className="num">{e.sourceCount}</span>
            {l(" 个来源", e.sourceCount === 1 ? " source" : " sources")}
          </span>
          <span className="ml-auto flex items-center gap-2">
            <span className="mono text-ui-lg font-semibold leading-none text-foreground">
              {formatCount(Math.round(e.heat), english)}
            </span>
            <Delta trend={e.trend} pct={e.trendPct} />
          </span>
        </div>
      </div>
      <div className="hidden items-center gap-2.5 hs-wide:flex">
        <Faces participants={e.participants} total={e.participantCount} size={20} />
      </div>
      <Sparkline values={e.spark} className="hidden h-7 w-[104px] hs-wide:block" />
      <div className="hidden flex-col items-end gap-1 hs-wide:flex">
        <span className="mono text-ui-xl font-semibold leading-none  text-foreground">
          {formatCount(Math.round(e.heat), english)}
        </span>
        <Delta trend={e.trend} pct={e.trendPct} />
      </div>
    </li>
  );
}

/** Opens "热度是怎么算的" at the foot of the page and brings it into view. */
function showMethod() {
  const method = document.getElementById("hot-method") as HTMLDetailsElement | null;
  if (!method) return;
  method.open = true;
  const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  method.scrollIntoView({ behavior: reduced ? "auto" : "smooth", block: "start" });
}

function HotSkeleton() {
  const { l } = useHotspotShell();
  return (
    <div aria-busy="true" aria-label={l("正在加载热点榜…", "Loading trending stories…")}>
      <section className="grid grid-cols-1 gap-3 hs-lg:grid-cols-12 hs-lg:gap-4">
        <div className="hs-card grid grid-cols-1 p-5 hs-lg:col-span-7 hs-lg:row-span-2 xl:col-span-8">
          <div className="skeleton h-4 w-24" />
          <div className="skeleton mt-4 h-8 w-4/5" />
          <div className="skeleton mt-2 h-8 w-3/5" />
          <div className="skeleton mt-4 h-4 w-full" />
          <div className="skeleton mt-2 h-4 w-2/3" />
          <div className="mt-8 flex items-end justify-between">
            <div className="skeleton h-6 w-40 rounded-full" />
            <div className="skeleton h-10 w-24" />
          </div>
        </div>
        {[0, 1].map((i) => (
          <div key={i} className="hs-card px-5 py-4 hs-lg:col-span-5 xl:col-span-4">
            <div className="skeleton h-4 w-20" />
            <div className="skeleton mt-3 h-6 w-5/6" />
            <div className="skeleton mt-2 h-4 w-full" />
            <div className="mt-6 flex items-end justify-between">
              <div className="skeleton h-5 w-28 rounded-full" />
              <div className="skeleton h-7 w-16" />
            </div>
          </div>
        ))}
      </section>
      <div className="hs-card mt-6 divide-y divide-line/60 overflow-hidden hs-lg:mt-7">
        {[0, 1, 2, 3].map((i) => (
          <div key={i} className="flex items-center gap-4 px-5 py-4">
            <div className="skeleton h-6 w-8" />
            <div className="min-w-0 flex-1">
              <div className="skeleton h-5 w-3/5" />
              <div className="skeleton mt-2 h-4 w-4/5" />
            </div>
            <div className="skeleton hidden h-7 w-[104px] hs-wide:block" />
          </div>
        ))}
      </div>
    </div>
  );
}

export default function Hot() {
  const { l, english, to } = useHotspotShell();
  const [data, setData] = useState<HotResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setData(await hotspotPublicApi.hot(signal));
    } catch (err) {
      if (signal?.aborted) return;
      setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
    } finally {
      if (!signal?.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    applySeo({
      title: l("热点榜", "Trending"),
      description: l(
        "AI热点正在升温的事件榜，按 48 小时热度与参与来源综合计算。",
        "The AI stories heating up right now, ranked by 48-hour heat and participating sources."
      ),
      path: to("/hot"),
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [load, english]);

  const hot = data;
  const [lead, ...rest] = hot?.entries ?? [];
  const runners = rest.slice(0, 2);
  const others = rest.slice(2);
  const count = hot?.entries.length || 10;

  return (
    <div className="pb-10">
      <PhoneBar
        title={l("热点", "Trending")}
        actions={
          <button
            type="button"
            onClick={showMethod}
            className="flex h-11 items-center gap-1 px-3 text-ui-base text-action active:opacity-50"
          >
            <IconInfo size={17} />
            {l(" 怎么算", " How it works")}
          </button>
        }
      />
      <header className="pb-3 pt-0.5 hs-lg:flex hs-lg:flex-wrap hs-lg:items-end hs-lg:justify-between hs-lg:gap-x-6 hs-lg:gap-y-2 hs-lg:pb-5 hs-lg:pt-1">
        <div>
          <div className="hidden items-center gap-2 text-ui-caption font-semibold tracking-[0.08em] text-danger hs-lg:flex">
            <span className="live-dot" aria-hidden="true" />
            {l("实时热度", "Live")}
          </div>
          <h1
            data-page-title=""
            className="text-display-md font-bold leading-[1.25] tracking-[-0.01em] text-foreground hs-lg:mt-1.5 hs-lg:text-display-sm hs-lg:leading-[1.3]"
          >
            {l("热点榜", "Trending in AI")}
          </h1>
          <p className="mt-1 text-ui-sm leading-relaxed text-foreground-subtle hs-lg:mt-1.5 hs-lg:text-ui-caption hs-lg:text-foreground-subtle">
            {english
              ? `The ${count} most-discussed AI ${count === 1 ? "story" : "stories"} of the last ${hot?.windowHours ?? 48} hours`
              : `过去 ${hot?.windowHours ?? 48} 小时，AI 圈讨论最多的 ${count} 件事`}
            {hot?.computedAt && (
              <span className="hs-lg:hidden">
                {" · "}
                {english ? (
                  <>
                    Updated <span className="num">{monthDayTime(hot.computedAt, true)}</span> GMT+8
                  </>
                ) : (
                  <>
                    <span className="num">{monthDayTime(hot.computedAt, false)}</span> 更新
                  </>
                )}
              </span>
            )}
          </p>
        </div>
        {hot?.computedAt && (
          <p className="hidden text-ui-caption text-foreground-subtle hs-lg:block">
            {english ? (
              <>
                Updated <span className="num">{monthDayTime(hot.computedAt, true)}</span> GMT+8 · Ranked by heat
              </>
            ) : (
              <>
                <span className="num">{monthDayTime(hot.computedAt, false)}</span> 更新 · 按讨论热度排序
              </>
            )}
          </p>
        )}
      </header>

      {loading && !hot ? (
        <HotSkeleton />
      ) : error && !hot ? (
        <div className="hs-card rounded-xl">
          <EmptyState
            title={l("热点榜加载失败", "Couldn't load trending stories")}
            action={
              <button type="button" className={buttonClass("secondary", "md")} onClick={() => void load()}>
                {l("重试", "Retry")}
              </button>
            }
          >
            {error}
          </EmptyState>
        </div>
      ) : !lead ? (
        <div className="hs-card rounded-xl">
          <EmptyState title={l("暂时没有热点", "Nothing trending right now")}>
            {l("还没有足够多来源共同讨论的事件。", "No story is being discussed by enough sources yet.")}
          </EmptyState>
        </div>
      ) : (
        <>
          <section aria-label={l("热度前三", "Top 3 by heat")} className="grid grid-cols-1 gap-3 hs-lg:grid-cols-12 hs-lg:gap-4">
            <div className="grid grid-cols-1 hs-lg:col-span-7 hs-lg:row-span-2 xl:col-span-8">
              <Lead e={lead} />
            </div>
            {runners.map((e) => (
              <div key={e.story.publicId} className="grid grid-cols-1 hs-lg:col-span-5 xl:col-span-4">
                <Runner e={e} />
              </div>
            ))}
          </section>

          {others.length > 0 && (
            <section aria-label={l("其余热点", "More trending stories")} className="mt-6 hs-lg:mt-7">
              <div className="mb-3 flex items-baseline justify-between px-1">
                <h2 className="text-ui-lg font-semibold text-foreground">
                  {l("继续看 ", "Also trending ")}
                  <span className="num font-normal text-foreground-subtle">
                    No.{pad(others[0]!.rank)}–{pad(others[others.length - 1]!.rank)}
                  </span>
                </h2>
                <span className="hidden text-ui-caption text-foreground-subtle hs-wide:block">
                  {l("参与者 · 24 小时走势 · 热度指数", "Participants · 24-hour trend · Heat index")}
                </span>
              </div>
              <ol className="hs-card divide-y divide-line/60 overflow-hidden">
                {others.map((e) => (
                  <Row key={e.story.publicId} e={e} />
                ))}
              </ol>
            </section>
          )}
        </>
      )}

      <details id="hot-method" className="disclosure group/method mt-8 scroll-mt-[calc(var(--bar-h)+16px)] text-ui-caption text-foreground-subtle">
        <summary className="flex items-center gap-1.5 py-1 transition-colors hover:text-foreground">
          <IconInfo size={15} />
          {l("热度是怎么算的？", "How is heat calculated?")}
          <span className="ml-auto inline-flex items-center gap-0.5">
            <span className="while-closed group-open/method:hidden">{l("了解榜单", "Learn more")}</span>
            <span className="while-open hidden group-open/method:inline">{l("收起", "Hide")}</span>
            <IconChevronDown size={13} className="hs-turn group-open/method:rotate-180" />
          </span>
        </summary>
        <div className="max-w-[760px] space-y-2 pb-2 pl-[21px] pt-2 leading-[1.75] text-foreground-subtle">
          <p>
            {l(
              "热度看的是有多少账号和机构在讨论同一件事：同一家重复发只算一次，越近的讨论分量越重，每过 24 小时减半。它反映讨论有多热闹，不代表报道质量。",
              "Heat measures how many accounts and organizations are discussing the same story. Repeat posts by the same account or organization count once, and newer posts carry more weight, halving every 24 hours. Heat shows how lively the discussion is, not how good the coverage is."
            )}
          </p>
          <p>
            {l(
              "榜单只看过去 48 小时。走势只拿同一批一直在看的来源比较，反映的是我们看得到的范围，不代表全网人数；没有可比的历史时，不画走势线。",
              "The list covers the last 48 hours. Trend lines only compare sources we've tracked continuously, so they reflect our coverage rather than everyone online. When there isn't enough comparable history, no trend line is shown."
            )}
          </p>
          <p>
            {l(
              "来源名单只列能公开阅读的报道；参与讨论的还有一些不在名单里展示的账号和机构。同一家机构在不同平台发帖合并算一家，所以参与者可能比来源还少。点进事件，可以看各方的报道和观点。",
              "The source list includes only public reports; some accounts and organizations in the discussion are not shown in it. An organization posting on several platforms counts as one, so there can be fewer participants than sources. Open a story to see the reports and views from different sides."
            )}
          </p>
          <dl className="flex flex-wrap gap-x-5 gap-y-1.5 pt-1">
            {Object.values(BADGES).map((b) => (
              <div key={b.zh} className="flex items-center gap-1.5">
                <dt>
                  <Badge tone={b.tone}>{l(b.zh, b.en)}</Badge>
                </dt>
                <dd>{l(b.hintZh, b.hintEn)}</dd>
              </div>
            ))}
          </dl>
        </div>
      </details>
    </div>
  );
}
