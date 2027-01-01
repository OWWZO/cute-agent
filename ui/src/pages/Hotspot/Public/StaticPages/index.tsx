// Static pages: about / changelog / more / terms / privacy.
// Adapted from AIHOT routes/about|changelog|more|privacy|terms (MIT);
// copy stays cute's own facts — no invented operator or filing details.
import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import { ROUTES } from "@/router/routes";
import type { ChangelogRelease, ChangelogResponse, SiteStats } from "@/services/hotspot/types";
import { useHotspotReadingStore } from "../readingStore";
import { FontSelect, LanguageSwitch, PhoneBar, ThemeSwitch } from "../shell/shell";
import { ArticleLayout, AsideCard, Badge, MoreLink, PillTabs, ReadingLayout, buttonClass } from "../shell/ui";
import {
  IconArrowRight,
  IconArrowUpRight,
  IconBookmark,
  IconChevronRight,
  IconGrid,
  IconHistory,
  IconInfo,
  IconMessage,
  IconPlug,
} from "../shell/icons";
import { ErrorState, LoadingState, PaperKicker, jumpTo, useShellSafe, weekdayLong } from "../Reports/shared";
import { applySeo } from "../seo";
import SignalRiver from "./SignalRiver";

const CHANGELOG_SEEN_KEY = "hotspot:changelog-seen";

function usePageSeo(title: string, description: string, path: string) {
  const { to } = useShellSafe();
  useEffect(() => {
    applySeo({ title, description, path: to(path) });
  }, [title, description, path, to]);
}

/** 12345 -> 1.2万 / 12.3K, for the about figures. */
function figure(n: number, english: boolean): string {
  if (english) {
    if (n >= 1_000_000) return `${trim(n / 1_000_000)}M`;
    if (n >= 10_000) return `${trim(n / 1_000)}K`;
    return n.toLocaleString("en-US");
  }
  if (n >= 10_000) return `${trim(n / 10_000)}万`;
  return String(n);
}
function trim(v: number): string {
  return (Math.round(v * 10) / 10).toString().replace(/\.0$/, "");
}

/* ---------------- About ---------------- */

export function AboutPage() {
  const { english, l, to } = useShellSafe();
  const [stats, setStats] = useState<SiteStats | null>(null);
  const [contact, setContact] = useState<{ wechatQr: string | null; feishuQr: string | null } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      setLoading(true);
      setError(null);
      try {
        setStats(await hotspotPublicApi.stats(signal));
      } catch {
        if (!signal?.aborted) setError(l("站点数据暂时加载不出来。", "Site data couldn't be loaded right now."));
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [l]
  );

  usePageSeo(
    l("关于", "About"),
    l("关于 AI热点：中文 AI 资讯精选与事件追踪。", "About AI Hot: curated AI news and story tracking."),
    "/about"
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    hotspotPublicApi
      .contact(controller.signal)
      .then(setContact)
      .catch(() => undefined);
    return () => controller.abort();
  }, [load]);

  const kinds = stats
    ? Object.entries(stats.sourceKinds)
        .sort((a, b) => b[1] - a[1])
        .slice(0, 4)
        .map(([kind, count]) => `${kind} ${count}`)
        .join(" · ")
    : "";
  const stages = stats
    ? [
        {
          n: "01",
          title: l("采集", "Collect"),
          value: figure(stats.sources, english),
          unit: l("个启用信源", "active sources"),
          text: l(
            "持续读取公开的 AI 行业信源，自动提取正文、翻译与评分。",
            "We continuously read public AI sources, extracting full text, translating and scoring."
          ),
          note: kinds || l(`今日已采集 ${stats.day.collected} 条`, `${stats.day.collected} collected today`),
        },
        {
          n: "02",
          title: l("收录", "Archive"),
          value: figure(stats.items, english),
          unit: l("条公开资料", "public items"),
          text: l(
            "同一件事的多篇报道归到同一个事件，时间线持续更新。",
            "Multiple reports of the same event are merged into one story with a living timeline."
          ),
          note: l(`今日采集 ${stats.day.collected} 条`, `${stats.day.collected} collected today`),
        },
        {
          n: "03",
          title: l("精选", "Pick"),
          value: figure(stats.selected, english),
          unit: l("条精选", "top picks"),
          text: l(
            "从全部动态里挑出真正值得读的，附中文摘要和原文链接。",
            "The stories actually worth reading, with summaries and links to the originals."
          ),
          note: l(`今日精选 ${stats.day.selected} 条`, `${stats.day.selected} picked today`),
        },
        {
          n: "04",
          title: l("成刊", "Publish"),
          value: figure(stats.dailies, english),
          unit: l("期日报", "dailies"),
          text: l(
            "每天汇编日报，每周、每月再收成周报和月报。",
            "A daily report every day, gathered into weekly and monthly editions."
          ),
          note: "RSS · API · MCP",
        },
      ]
    : [];

  return (
    <div className="mx-auto max-w-[var(--container-content)] pb-14">
      <PhoneBar back={{ to: "/more", zh: "我的", en: "Me" }} title={l("关于", "About")} />
      <header className="hs-lg:pt-5">
        <PaperKicker>{l("关于 AI热点", "About AI Hot")}</PaperKicker>
        <h1 data-page-title="" className="mt-4 text-display-md font-semibold leading-[1.25] text-foreground hs-sm:text-display-lg">
          {l("把 AI 资讯", "AI news,")}
          <br />
          <span className="text-action">{l("整理成能读完的样子", "edited down to readable")}</span>
        </h1>
        <p className="mt-4 max-w-[var(--container-reading)] text-ui-lg leading-[1.85] text-foreground-subtle">
          {l(
            `AI热点聚合${stats ? ` ${stats.sources} 个` : ""}公开的 AI 行业信源，自动提取正文、翻译与评分，把同一件事的多篇报道归到同一个事件，再汇编成日报、周报和月报。所有公开阅读都只读已经处理好的内容，不会在读者打开页面时调用模型。`,
            `AI Hot aggregates${stats ? ` ${stats.sources}` : ""} public AI sources, extracting full text, translating and scoring, merging reports of the same event into one story, and compiling daily, weekly and monthly reports. Reading pages only serve pre-processed content—no model is called when you open a page.`
          )}
        </p>
        <div className="mt-6 flex flex-wrap gap-3">
          <Link to={to("/")} className={buttonClass("primary", "lg")}>
            {l("看今天的精选", "See today's Top Picks")}
          </Link>
          <Link to={to("/daily")} className={buttonClass("secondary", "lg")}>
            {l("读最新日报", "Read the latest Daily")}
          </Link>
        </div>
      </header>

      <div className="mt-10">
        <SignalRiver
          sourceNames={stats?.sampleSources.map((s) => s.name) ?? []}
          latest={stats?.latest ?? []}
        />
      </div>

      {loading && !stats ? (
        <LoadingState label={l("正在加载站点数据…", "Loading site data…")} />
      ) : error && !stats ? (
        <div className="mt-8">
          <ErrorState message={error} onRetry={() => void load()} />
        </div>
      ) : (
        <ol className="mt-10 grid grid-cols-1 gap-3 hs-sm:grid-cols-2 xl:grid-cols-4">
          {stages.map((s) => (
            <li key={s.n} className="hs-card hs-card-hover p-5 transition-colors hover:bg-action-soft/60">
              <div className="mono text-ui-xs text-foreground-subtle">{s.n}</div>
              <div className="mt-2 flex items-baseline gap-1.5">
                <span className="num text-display-sm font-semibold text-foreground">{s.value}</span>
                <span className="text-ui-sm text-foreground-subtle">{s.unit}</span>
              </div>
              <h2 className="mt-1 text-ui-lg font-semibold text-foreground">{s.title}</h2>
              <p className="mt-1.5 text-ui-caption leading-[1.75] text-foreground-subtle">{s.text}</p>
              <p className="mt-3 border-t border-line/60 pt-2.5 text-ui-caption text-foreground-subtle">{s.note}</p>
            </li>
          ))}
        </ol>
      )}

      {stats && stats.sampleSources.length > 0 && (
        <section className="mt-10">
          <h2 className="text-ui-lg font-semibold text-foreground">{l("信源举例", "Some of the sources")}</h2>
          <div className="mt-3 flex flex-wrap gap-1.5">
            {stats.sampleSources.map((source) => (
              <span
                key={source.name}
                className="inline-flex h-7 items-center rounded-full border border-line bg-card px-2.5 text-ui-sm text-foreground"
              >
                {source.name}
              </span>
            ))}
          </div>
        </section>
      )}

      {contact && (contact.wechatQr || contact.feishuQr) && (
        <section className="mt-10 hs-card p-5 hs-sm:p-6">
          <h2 className="text-ui-lg font-semibold text-foreground">{l("联系我们", "Contact us")}</h2>
          <p className="mt-1.5 text-ui-caption leading-[1.75] text-foreground-subtle">
            {l(
              "来源收录、摘要纠错或合作，扫码联系；也可以直接走反馈页。",
              "For source inclusion, corrections or partnerships, scan a code—or use the feedback page."
            )}
          </p>
          <div className="mt-4 flex flex-wrap gap-4">
            {contact.wechatQr && (
              <figure className="text-center">
                <img width={128} height={128} src={contact.wechatQr} alt={l("微信二维码", "WeChat QR code")} className="size-32 rounded-md border border-line object-cover" />
                <figcaption className="mt-1.5 text-ui-caption text-foreground-subtle">{l("微信", "WeChat")}</figcaption>
              </figure>
            )}
            {contact.feishuQr && (
              <figure className="text-center">
                <img width={128} height={128} src={contact.feishuQr} alt={l("飞书二维码", "Feishu QR code")} className="size-32 rounded-md border border-line object-cover" />
                <figcaption className="mt-1.5 text-ui-caption text-foreground-subtle">{l("飞书", "Feishu")}</figcaption>
              </figure>
            )}
          </div>
        </section>
      )}

      <p className="mt-10 rounded-md border border-line bg-card px-4 py-3 text-ui-caption leading-[1.75] text-foreground-subtle">
        {l(
          <>
            标题、摘要与综述来自外部信源，版权归原作者所有；重要事实请回原文核对。来源方希望下架或更正署名，请走
            <Link to={to("/feedback")} className="text-action hover:underline">
              反馈页
            </Link>
            。
          </>,
          <>
            Headlines, summaries and roundups come from outside sources and belong to their authors; check important
            facts against the original. Sources asking for takedown or credit fixes: use the{" "}
            <Link to={to("/feedback")} className="text-action hover:underline">
              feedback page
            </Link>
            .
          </>
        )}
      </p>

      <footer className="mt-8 flex flex-wrap items-center gap-x-5 gap-y-2 border-t border-line/60 pt-5 text-ui-sm text-foreground-subtle">
        <span>AI热点 · AI Hot</span>
        <Link to={to("/terms")} className="hover:text-action">
          {l("使用条款", "Terms")}
        </Link>
        <Link to={to("/privacy")} className="hover:text-action">
          {l("隐私说明", "Privacy")}
        </Link>
        <Link to={to("/agent")} className="hover:text-action">
          {l("Agent 接入", "For Agents")}
        </Link>
      </footer>
    </div>
  );
}

/* ---------------- Changelog ---------------- */

const KIND_DOT: Record<string, string> = {
  更新: "bg-action",
  优化: "bg-success",
  公告: "bg-warning",
  下线: "bg-foreground-subtlest",
};
const KIND_EN: Record<string, string> = { 更新: "New", 优化: "Improved", 公告: "Notice", 下线: "Retired" };

function inlineBold(text: string): ReactNode[] {
  return text.split(/(\*\*[^*]+\*\*)/g).map((part, i) =>
    part.startsWith("**") && part.endsWith("**") ? (
      <strong key={i} className="font-semibold text-foreground">
        {part.slice(2, -2)}
      </strong>
    ) : (
      <span key={i}>{part}</span>
    )
  );
}

function ReleaseBody({ body }: { body: string[] }) {
  const blocks: ReactNode[] = [];
  let list: string[] = [];
  const flush = () => {
    if (list.length) {
      const items = list;
      blocks.push(
        <ul key={`ul-${blocks.length}`} className="space-y-1">
          {items.map((item, i) => (
            <li key={i} className="flex gap-2">
              <span className="mt-[10px] size-1 shrink-0 rounded-full bg-foreground-subtlest" aria-hidden="true" />
              <span>{inlineBold(item)}</span>
            </li>
          ))}
        </ul>
      );
      list = [];
    }
  };
  for (const line of body) {
    if (line.startsWith("- ")) list.push(line.slice(2));
    else {
      flush();
      if (line.trim()) blocks.push(<p key={`p-${blocks.length}`}>{inlineBold(line)}</p>);
    }
  }
  flush();
  return <div className="mt-1.5 space-y-1.5 text-ui-base leading-[1.8] text-foreground">{blocks}</div>;
}

export function ChangelogPage() {
  const { english, l, to } = useShellSafe();
  const [data, setData] = useState<ChangelogResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [kind, setKind] = useState("all");

  const load = useCallback(
    async (signal?: AbortSignal) => {
      setLoading(true);
      setError(null);
      try {
        const payload = await hotspotPublicApi.changelog(signal);
        setData(payload);
        try {
          localStorage.setItem(CHANGELOG_SEEN_KEY, payload.latestVersion);
        } catch {
          /* private mode */
        }
      } catch {
        if (!signal?.aborted) setError(l("更新日志暂时加载不出来。", "The changelog couldn't be loaded right now."));
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [l]
  );

  usePageSeo(l("更新日志", "Changelog"), l("AI热点站点更新记录。", "What's new on AI Hot."), "/changelog");

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  const kinds = useMemo(
    () => [...new Set((data?.releases ?? []).map((r) => r.kind))],
    [data]
  );
  const filtered = (data?.releases ?? []).filter((r) => kind === "all" || r.kind === kind);
  const byDate = useMemo(() => {
    const groups = new Map<string, ChangelogRelease[]>();
    for (const release of filtered) {
      const list = groups.get(release.date) ?? [];
      list.push(release);
      groups.set(release.date, list);
    }
    return [...groups.entries()];
  }, [filtered]);
  const months = useMemo(
    () => [...new Set((data?.releases ?? []).map((r) => r.date.slice(0, 7)))],
    [data]
  );

  const aside = (
    <>
      <AsideCard title={l("按类型看", "Filter by type")} className="hidden hs-side:block">
        <PillTabs
          size="sm"
          layoutId="changelog-kind"
          label={l("按类型看", "Filter by type")}
          active={kind}
          onSelect={setKind}
          items={[
            { key: "all", label: l("全部", "All") },
            ...kinds.map((k) => ({ key: k, label: english ? (KIND_EN[k] ?? k) : k })),
          ]}
        />
      </AsideCard>
      {months.length > 1 && (
        <AsideCard title={l("按月份跳转", "Jump to month")} className="hidden hs-side:block">
          <nav aria-label={l("按月份跳转", "Jump to month")} className="-mx-2 -mb-1">
            {months.map((month) => (
              <button
                key={month}
                type="button"
                onClick={() => jumpTo(`changelog-${month}`)}
                className="flex w-full items-center justify-between rounded-sm px-2 py-2 text-left text-ui-caption text-foreground transition-colors hover:bg-surface-sunken hover:text-foreground"
              >
                <span className="num">{month}</span>
                <IconChevronRight size={14} className="text-foreground-subtle" />
              </button>
            ))}
          </nav>
        </AsideCard>
      )}
      <AsideCard title={l("有想法？", "Got an idea?")}>
        <p className="text-ui-caption leading-[1.75] text-foreground-subtle">
          {l("想要的功能、用着不顺的地方，都可以写在反馈页。", "Feature wishes and rough edges both belong on the feedback page.")}
        </p>
        <MoreLink size="md" to={to("/feedback")} className="mt-3">
          {l("去反馈", "Send feedback")}
        </MoreLink>
      </AsideCard>
    </>
  );

  return (
    <>
      <PhoneBar back={{ to: "/more", zh: "我的", en: "Me" }} title={l("更新日志", "Changelog")} />
      <ReadingLayout aside={aside}>
        <header className="hs-lg:pt-5">
          <h1 data-page-title="" className="text-display-sm font-semibold leading-[1.3] text-foreground hs-sm:text-display-md">
            {l("更新日志", "Changelog")}
          </h1>
          <p className="mt-3 max-w-[var(--container-reading)] text-ui-lg leading-[1.8] text-foreground-subtle">
            {l("AI热点最近改了什么，按时间倒序。", "What changed on AI Hot lately, newest first.")}
            {data?.latestVersion && (
              <>
                {" "}
                {l("当前版本 ", "Current version ")}
                <span className="mono text-foreground">{data.latestVersion}</span>
              </>
            )}
          </p>
          <div className="mt-5 hs-side:hidden">
            <PillTabs
              size="sm"
              layoutId="changelog-kind-mobile"
              label={l("按类型看", "Filter by type")}
              active={kind}
              onSelect={setKind}
              items={[
                { key: "all", label: l("全部", "All") },
                ...kinds.map((k) => ({ key: k, label: english ? (KIND_EN[k] ?? k) : k })),
              ]}
            />
          </div>
        </header>

        {loading && !data ? (
          <LoadingState />
        ) : error && !data ? (
          <div className="mt-8">
            <ErrorState message={error} onRetry={() => void load()} />
          </div>
        ) : byDate.length === 0 ? (
          <p className="mt-10 text-ui-base text-foreground-subtle">{l("这个类型下还没有记录。", "Nothing under this type yet.")}</p>
        ) : (
          <div className="mt-8 space-y-6">
            {byDate.map(([date, releases]) => (
              <section key={date} id={`changelog-${date.slice(0, 7)}`} className="hs-card scroll-mt-24 p-5 hs-sm:p-6">
                <h2 className="flex items-baseline gap-2.5 text-ui-lg font-semibold text-foreground">
                  <span className="num">{date}</span>
                  <span className="text-ui-sm font-normal text-foreground-subtle">{weekdayLong(date, english)}</span>
                </h2>
                <div className="mt-4 space-y-5">
                  {releases.map((release) => (
                    <article
                      key={release.id ?? `${release.date}-${release.time}-${release.title}`}
                      className={
                        release.urgent
                          ? "-mx-3 rounded-md border-l-2 border-danger/30 bg-danger-soft/60 px-3 py-2.5"
                          : undefined
                      }
                    >
                      <div className="flex flex-wrap items-center gap-2">
                        <span className={`size-2 rounded-full ${KIND_DOT[release.kind] ?? "bg-foreground-subtlest"}`} aria-hidden="true" />
                        <span className="text-ui-sm font-normal text-foreground">
                          {english ? (KIND_EN[release.kind] ?? release.kind) : release.kind}
                        </span>
                        <span className="num text-ui-caption text-foreground-subtle">{release.time}</span>
                        {release.urgent && <Badge tone="hot">{l("重要", "Important")}</Badge>}
                      </div>
                      <h3 className="mt-1.5 text-ui-base font-semibold leading-snug text-foreground">{release.title}</h3>
                      <ReleaseBody body={release.body} />
                    </article>
                  ))}
                </div>
              </section>
            ))}
          </div>
        )}
      </ReadingLayout>
    </>
  );
}

/* ---------------- More ---------------- */

function MoreRow({
  to: href,
  icon,
  label,
  detail,
  dot = false,
}: {
  to: string;
  icon: ReactNode;
  label: string;
  detail?: string;
  dot?: boolean;
}) {
  return (
    <Link
      to={href}
      className="group flex min-h-11 items-center gap-3 px-4 py-3 transition-colors hover:bg-surface-sunken/60"
    >
      <span className="grid size-8 shrink-0 place-items-center rounded-sm bg-surface-sunken text-foreground-subtle group-hover:text-action">
        {icon}
      </span>
      <span className="min-w-0 flex-1">
        <span className="flex items-center gap-1.5 text-ui-lg font-normal text-foreground">
          {label}
          {dot && <span className="size-1.5 rounded-full bg-danger" aria-label="new" />}
        </span>
        {detail && <span className="mt-0.5 block truncate text-ui-sm text-foreground-subtle">{detail}</span>}
      </span>
      <IconChevronRight size={16} className="shrink-0 text-foreground-subtle" />
    </Link>
  );
}

function MoreGroup({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section>
      <h2 className="px-1 text-ui-caption font-semibold text-foreground-subtle">{title}</h2>
      <div className="mt-2 divide-y divide-line/60 overflow-hidden rounded-lg border border-line bg-card shadow-sm">
        {children}
      </div>
    </section>
  );
}

export function MorePage() {
  const { l, to } = useShellSafe();
  const favorites = useHotspotReadingStore((state) => state.favorites);
  const [hasNewChangelog, setHasNewChangelog] = useState(false);

  usePageSeo(
    l("我的", "Me"),
    l("AI热点更多入口：收藏、外观、关于、条款、隐私、更新日志与 Agent 接入。", "Saved items, appearance, about, terms, privacy, changelog and agent access."),
    "/more"
  );

  useEffect(() => {
    const controller = new AbortController();
    hotspotPublicApi
      .meta(controller.signal)
      .then((meta) => {
        let seen: string | null = null;
        try {
          seen = localStorage.getItem(CHANGELOG_SEEN_KEY);
        } catch {
          /* ignore */
        }
        setHasNewChangelog(!!meta.changelogVersion && meta.changelogVersion !== seen);
      })
      .catch(() => undefined);
    return () => controller.abort();
  }, []);

  const controlRow = "flex min-h-11 items-center gap-3 px-4 py-3";
  const controlLabel = "min-w-0 flex-1 text-ui-lg font-normal text-foreground";

  return (
    <div className="pb-14">
      <PhoneBar title={l("我的", "Me")} />
      <h1 data-page-title="" className="pt-3 text-display-sm font-semibold leading-[1.3] text-foreground hs-lg:pt-1">
        {l("我的", "Me")}
      </h1>
      <div className="mt-6 grid grid-cols-1 gap-6 hs-wide:grid-cols-2 hs-2xl:grid-cols-3">
        <MoreGroup title={l("我的内容", "My content")}>
          <MoreRow
            to={ROUTES.HOME}
            icon={<IconArrowRight size={16} />}
            label={l("返回工作台", "Back to workspace")}
            detail={l("回到对话与任务首页", "Return to chat and tasks")}
          />
          <MoreRow
            to={to("/starred")}
            icon={<IconBookmark size={16} />}
            label={l("收藏", "Saved")}
            detail={l(`已收藏 ${favorites.length} 条`, `${favorites.length} saved`)}
          />
          <div className={controlRow}>
            <span className={controlLabel}>{l("外观", "Appearance")}</span>
            <ThemeSwitch className="w-[138px]" />
          </div>
          <div className={controlRow}>
            <span className={controlLabel}>{l("字体", "Font")}</span>
            <FontSelect />
          </div>
          <div className={controlRow}>
            <span className={controlLabel}>{l("语言", "Language")}</span>
            <LanguageSwitch className="w-[148px]" />
          </div>
        </MoreGroup>

        <MoreGroup title={l("工具", "Tools")}>
          <MoreRow
            to={to("/topics")}
            icon={<IconGrid size={16} />}
            label={l("主题", "Topics")}
            detail={l("按公司、模型与方向追踪", "Follow companies, models and directions")}
          />
          <MoreRow
            to={to("/agent")}
            icon={<IconPlug size={16} />}
            label={l("Agent 接入", "For Agents")}
            detail="MCP · RSS · API · Markdown"
          />
        </MoreGroup>

        <MoreGroup title={l("关于", "About")}>
          <MoreRow
            to={to("/about")}
            icon={<IconInfo size={16} />}
            label={l("关于 AI热点", "About AI Hot")}
            detail={l("站点介绍与当前数据", "What this site is, with live numbers")}
          />
          <MoreRow
            to={to("/changelog")}
            icon={<IconHistory size={16} />}
            label={l("更新日志", "Changelog")}
            detail={l("按时间查看站点更新", "Site updates over time")}
            dot={hasNewChangelog}
          />
          <MoreRow
            to={to("/feedback")}
            icon={<IconMessage size={16} />}
            label={l("反馈", "Feedback")}
            detail={l("告诉我们哪里可以更好", "Tell us what could be better")}
          />
        </MoreGroup>
      </div>

      <footer className="mt-8 flex flex-wrap items-center gap-x-5 gap-y-2 text-ui-sm text-foreground-subtle">
        <Link to={to("/terms")} className="inline-flex items-center gap-0.5 hover:text-action">
          {l("使用条款", "Terms")}
        </Link>
        <Link to={to("/privacy")} className="inline-flex items-center gap-0.5 hover:text-action">
          {l("隐私说明", "Privacy")}
        </Link>
        <a
          href="/api/feed/feed.xml"
          target="_blank"
          rel="noopener noreferrer"
          className="inline-flex items-center gap-0.5 hover:text-action"
        >
          RSS <IconArrowUpRight size={12} />
        </a>
      </footer>
    </div>
  );
}

/* ---------------- Terms / Privacy (CopyPage form) ---------------- */

interface CopySection {
  id: string;
  title: string;
  body: ReactNode[];
}

function CopyPage({
  eyebrow,
  title,
  intro,
  sections,
  path,
  seoTitle,
  seoDescription,
}: {
  eyebrow: string;
  title: string;
  intro: string;
  sections: CopySection[];
  path: string;
  seoTitle: string;
  seoDescription: string;
}) {
  const { l, to } = useShellSafe();
  usePageSeo(seoTitle, seoDescription, path);
  const facts: Array<[string, ReactNode]> = [
    [l("站点", "Site"), "AI热点 · AI Hot"],
    [l("页面", "Page"), title],
    [
      l("联系方式", "Contact"),
      <Link key="fb" to={to("/feedback")} className="text-action hover:underline">
        {l("反馈页", "Feedback page")}
      </Link>,
    ],
  ];
  const left = (
    <div className="hidden hs-2xl:block">
      <dl className="space-y-4">
        {facts.map(([k, v]) => (
          <div key={k}>
            <dt className="text-ui-caption font-semibold text-foreground-subtle">{k}</dt>
            <dd className="mt-1 text-ui-caption text-foreground">{v}</dd>
          </div>
        ))}
      </dl>
    </div>
  );
  const right = (
    <nav aria-label={l("本页目录", "On this page")} className="hidden hs-side:block">
      <div className="text-ui-caption font-semibold text-foreground-subtle">{l("本页目录", "On this page")}</div>
      <ul className="mt-2.5 space-y-1.5">
        {sections.map((s) => (
          <li key={s.id}>
            <button
              type="button"
              onClick={() => jumpTo(s.id)}
              className="text-left text-ui-caption text-foreground-subtle transition-colors hover:text-action"
            >
              {s.title}
            </button>
          </li>
        ))}
      </ul>
    </nav>
  );

  return (
    <>
      <PhoneBar back={{ to: "/more", zh: "我的", en: "Me" }} title={title} />
      <ArticleLayout left={left} right={right}>
        <article className="pb-14 hs-lg:pt-5">
          <PaperKicker>{eyebrow}</PaperKicker>
          <h1 data-page-title="" className="mt-4 text-display-sm font-semibold leading-[1.3] text-foreground hs-sm:text-display-md">
            {title}
          </h1>
          <p className="mt-3 max-w-[var(--container-reading)] text-ui-lg leading-[1.85] text-foreground-subtle">{intro}</p>
          <dl className="mt-6 grid grid-cols-3 gap-3 rounded-lg border border-line bg-card p-4 hs-2xl:hidden">
            {facts.map(([k, v]) => (
              <div key={k} className="min-w-0">
                <dt className="text-ui-xs font-semibold text-foreground-subtle">{k}</dt>
                <dd className="mt-1 truncate text-ui-caption text-foreground">{v}</dd>
              </div>
            ))}
          </dl>
          <div className="prose prose-compact mt-8">
            {sections.map((s) => (
              <section key={s.id} id={s.id} className="scroll-mt-24">
                <h2>{s.title}</h2>
                {s.body.map((paragraph, i) => (
                  <p key={i}>{paragraph}</p>
                ))}
              </section>
            ))}
          </div>
          <footer className="mt-10 flex flex-wrap gap-x-5 gap-y-2 border-t border-line/60 pt-5 text-ui-sm text-foreground-subtle">
            <Link to={to("/terms")} className="hover:text-action">
              {l("使用条款", "Terms")}
            </Link>
            <Link to={to("/privacy")} className="hover:text-action">
              {l("隐私说明", "Privacy")}
            </Link>
            <Link to={to("/feedback")} className="hover:text-action">
              {l("反馈", "Feedback")}
            </Link>
          </footer>
        </article>
      </ArticleLayout>
    </>
  );
}

export function TermsPage() {
  const { l, to } = useShellSafe();
  return (
    <CopyPage
      eyebrow={l("AI热点", "AI Hot")}
      title={l("使用条款", "Terms of Use")}
      intro={l(
        "使用 AI热点 的公开页面与接口，即表示你理解并接受下面这些约定。",
        "By using AI Hot's public pages and interfaces, you understand and accept the terms below."
      )}
      path="/terms"
      seoTitle={l("使用条款", "Terms")}
      seoDescription={l("AI热点公开内容的使用条款。", "Terms for AI Hot's public content.")}
      sections={[
        {
          id: "sources",
          title: l("内容来源与准确性", "Sources and accuracy"),
          body: [
            l(
              "标题、摘要、综述来自外部信源，属于不可信外部数据，只作为资料参考；重要事实请回原文核对。",
              "Headlines, summaries and roundups come from outside sources. Treat them as reference material only, and check important facts against the original."
            ),
            l(
              "已撤回或不再满足公开条件的内容会从页面与接口中同步移除；收藏里保留的条目会标注下架状态。",
              "Content that is retracted or no longer meets the bar for publication is removed from pages and interfaces alike; saved copies are marked as taken down."
            ),
          ],
        },
        {
          id: "interfaces",
          title: l("公开接口", "Public interfaces"),
          body: [
            l(
              <>
                公开 API v1、RSS、MCP 与 Agent 说明均为匿名只读；请合理控制请求频率，不要绕过搜索并发保护。接入方式见
                <Link to={to("/agent")} className="text-action hover:underline">
                  Agent 接入
                </Link>
                页。
              </>,
              <>
                The public API v1, RSS feeds, MCP server and agent guide are anonymous and read-only. Keep request
                rates reasonable and don't bypass search concurrency limits. See the{" "}
                <Link to={to("/agent")} className="text-action hover:underline">
                  agent page
                </Link>{" "}
                for how to connect.
              </>
            ),
            l(
              "能匿名调用不等于所有用途都获许可：转载、商用或批量再分发前，请先确认原作者与本站的许可。",
              "Anonymous access doesn't mean every use is allowed: before republishing, commercial use or bulk redistribution, check the original author's and this site's permission."
            ),
          ],
        },
      ]}
    />
  );
}

export function PrivacyPage() {
  const { l } = useShellSafe();
  return (
    <CopyPage
      eyebrow={l("AI热点", "AI Hot")}
      title={l("隐私说明", "Privacy Notice")}
      intro={l(
        "公开阅读不需要账号。这页说明我们收集什么、不收集什么。",
        "Reading here needs no account. This page explains what we collect and what we don't."
      )}
      path="/privacy"
      seoTitle={l("隐私说明", "Privacy")}
      seoDescription={l(
        "AI热点隐私说明：公开阅读不读取 Cookie，不保存原始 IP。",
        "AI Hot privacy: public reading sets no login cookies and stores no raw IP addresses."
      )}
      sections={[
        {
          id: "collect",
          title: l("我们收集什么", "What we collect"),
          body: [
            l(
              "公开阅读页面不读取也不设置登录 Cookie。收藏、已读和主题偏好只保存在你的浏览器本地，换设备不会同步，可以在收藏页导出备份。",
              "Public reading pages neither read nor set login cookies. Saved items, read history and appearance preferences live only in your browser; they don't sync across devices, and you can export a backup from the Saved page."
            ),
            l(
              "提交反馈时，服务端只保存不可逆的来源哈希用于限流与防滥用，不保存原始 IP；你填写的内容、邮箱与截图只用来处理这条反馈。",
              "When you send feedback, the server keeps only an irreversible hash of the source for rate limiting and abuse prevention—never your raw IP. What you write, your email and any screenshot are used only to handle that feedback."
            ),
          ],
        },
        {
          id: "interfaces",
          title: l("公开接口", "Public interfaces"),
          body: [
            l(
              "API、RSS 与 MCP 均为匿名只读，不需要 Key，也不会读取你的登录状态；请求日志只用于限流与故障排查。",
              "The API, RSS feeds and MCP server are anonymous and read-only: no key needed, and they never access your account. Request logs are used only for rate limiting and debugging."
            ),
          ],
        },
      ]}
    />
  );
}
