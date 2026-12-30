// Adapted from AIHOT open-source frontend routes/item.tsx (MIT), 1:1 layout/interaction port to
// the cute hotspot shell. Brand stays AI热点; no AIHOT name/domain is rendered. Differences forced
// by the cute backend contract are noted inline (no poster endpoint, `x`/`mentions` narrowed).
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { Link, useParams } from "react-router-dom";
import { buildDeepResearchPath, ROUTES } from "@/router/routes";
import { preloadHome } from "@/router/preload";
import { hotspotPublicApi, PublicApiError } from "@/services/hotspot/publicApi";
import type { SiteItemDetail, StoryFollowupsResponse } from "@/services/hotspot/types";
import { applySeo } from "../seo";
import { useHotspotReadingStore } from "../readingStore";
import { HotspotShellProvider, useHotspotShell } from "../shell/context";
import { BackLink, BarButton, PhoneBar } from "../shell/shell";
import {
  IconCopy,
  IconDownload,
  IconExternal,
  IconList,
  IconMore,
  IconShare,
} from "../shell/icons";
import {
  ArticleLayout,
  Badge,
  PillTabs,
  RailSection,
  SameEventBadge,
  ScoreLabel,
  SelectedBadge,
  buttonClass,
  showHotspotToast,
} from "../shell/ui";
import { ArticleBody, MediaGallery, QuotedPost } from "./ArticleBody";
import {
  ActionsSheet,
  ArticleOutline,
  GroupButton,
  GroupSources,
  MentionText,
  MenuItem,
  MoreMenu,
  OutlineSheet,
  ReaderToolbar,
  ReadingProgress,
  StarButton,
  StoryFollowups,
  TopicLinks,
  bylineOf,
  copyText,
  dailyName,
  fullDateTime,
  hostOf,
  inWeChat,
  linkMentions,
  monthDayLabel,
  parseXPost,
  shareOrCopy,
  sharesBySheet,
  timeAgo,
  type ActionRow,
} from "./parts";

type LoadStatus = "ready" | "gone" | "not-found" | "busy" | "error";

export default function ItemDetail({ original = false }: { original?: boolean }) {
  const { id } = useParams<{ id: string }>();
  const [item, setItem] = useState<SiteItemDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [status, setStatus] = useState<LoadStatus>("ready");
  const [message, setMessage] = useState("");
  const [retryAfter, setRetryAfter] = useState<number | null>(null);
  const [loadedKey, setLoadedKey] = useState<string | null>(null);
  const requestKey = `${id ?? ""}:${original ? "original" : "zh"}`;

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
      setRetryAfter(null);
      try {
        const payload = await hotspotPublicApi.item(id, original, signal);
        setItem(payload);
        setLoadedKey(`${id}:${original ? "original" : "zh"}`);
      } catch (err) {
        if (signal?.aborted) {
          return;
        }
        if (err instanceof PublicApiError && err.code === "withdrawn") {
          setStatus("gone");
        } else if (err instanceof PublicApiError && err.status === 404) {
          setStatus("not-found");
        } else if (
          err instanceof PublicApiError &&
          (err.status === 429 || err.code === "rate_limited" || err.code === "busy")
        ) {
          setStatus("busy");
          setRetryAfter(err.retryAfter);
          setMessage(err.message);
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
      title: item && item.id === id ? item.title : "条目详情",
      description: item && item.id === id ? item.summary : undefined,
      path: id ? `/hotspot/items/${id}${original ? "/original" : ""}` : ROUTES.HOTSPOT,
      type: "article",
      noindex: item ? !item.indexable : undefined,
      jsonLd: item
        ? {
            "@context": "https://schema.org",
            "@type": "NewsArticle",
            headline: item.title,
            description: item.summary,
            datePublished: item.publishedDay ?? item.publishedAt ?? item.discoveredAt,
            dateModified: item.timelineAt,
            articleSection: item.category,
          }
        : null,
    });
  }, [id, item, original]);

  // URL 已切到新条目时同步落骨架：loading 要等 effect 才置位，
  // 只靠它首帧会把旧条目留在新 URL 下（页面滞后）。
  const pendingCurrent =
    status === "ready" && (loading || loadedKey !== requestKey);
  return (
    <HotspotShellProvider>
      {pendingCurrent ? (
        <ItemLoading />
      ) : status === "gone" ? (
        <ItemState
          titleZh="这条内容已撤回"
          titleEn="This article was withdrawn"
          bodyZh="因信源撤回或不再满足公开条件，该条目已从 AI热点 下架。"
          bodyEn="The source withdrew it, or it no longer meets the bar for publication, so it has been removed from AI Hot."
          actionTo="/"
          actionZh="返回首页"
          actionEn="Back to Top Picks"
        />
      ) : status === "not-found" ? (
        <ItemState
          titleZh="没有找到这个条目"
          titleEn="Article not found"
          bodyZh="它可能尚未公开，或链接有误。"
          bodyEn="It may not be public yet, or the link may be wrong."
          actionTo="/all"
          actionZh="去全部动态看看"
          actionEn="Browse All News"
        />
      ) : status === "busy" ? (
        <ItemState
          titleZh="暂时无法加载"
          titleEn="Can't load this page"
          bodyZh={`服务暂时繁忙，请稍后再试。${retryAfter ? `约 ${Math.ceil(retryAfter)} 秒后可重试。` : ""}`}
          bodyEn="The service is busy right now. Please try again later."
          onRetry={() => void load()}
        />
      ) : status === "error" || !item ? (
        <ItemState
          titleZh="暂时无法加载"
          titleEn="Can't load this page"
          bodyZh={message || "加载失败，请稍后再试"}
          bodyEn={message || "Something went wrong. Please try again later."}
          onRetry={() => void load()}
        />
      ) : (
        <ItemView item={item} original={original} />
      )}
    </HotspotShellProvider>
  );
}

/** While the article loads: skeleton lines where its text will land. */
function ItemLoading() {
  const { l } = useHotspotShell();
  return (
    <div className="mx-auto max-w-[var(--container-content)] pb-8">
      <PhoneBar back={{ to: "/", zh: "精选", en: "Top Picks" }} />
      <article className="mx-auto max-w-[760px] pb-6 pt-3" aria-busy="true">
        <span className="sr-only">{l("正在打开条目…", "Opening article…")}</span>
        <div className="skeleton h-4 w-40" aria-hidden="true" />
        <div className="skeleton mt-4 h-8 w-full" aria-hidden="true" />
        <div className="skeleton mt-2 h-8 w-2/3" aria-hidden="true" />
        <div className="mt-9 space-y-3 border-t border-line pt-6" aria-hidden="true">
          {[92, 100, 96, 88, 98, 64].map((w, i) => (
            <div key={i} className="skeleton h-4" style={{ width: `${w}%` }} />
          ))}
        </div>
      </article>
    </div>
  );
}

function ItemState({
  titleZh,
  titleEn,
  bodyZh,
  bodyEn,
  actionTo,
  actionZh,
  actionEn,
  onRetry,
}: {
  titleZh: string;
  titleEn: string;
  bodyZh: string;
  bodyEn: string;
  actionTo?: string;
  actionZh?: string;
  actionEn?: string;
  onRetry?: () => void;
}) {
  const { l, to } = useHotspotShell();
  return (
    <div className="mx-auto max-w-[var(--container-composer)] pb-8">
      <PhoneBar back={{ to: "/", zh: "精选", en: "Top Picks" }} />
      <div className="py-24 text-center">
        <h1 className="text-ui-xl font-bold text-foreground">{l(titleZh, titleEn)}</h1>
        <p className="mt-2 text-ui-caption leading-relaxed text-foreground-subtle">{l(bodyZh, bodyEn)}</p>
        {actionTo && actionZh && actionEn && (
          <Link to={to(actionTo)} className={`${buttonClass("primary", "lg")} mt-6`}>
            {l(actionZh, actionEn)}
          </Link>
        )}
        {onRetry && (
          <button
            type="button"
            onClick={onRetry}
            className="mt-6 h-11 rounded-full border border-line-strong bg-card px-5 text-ui-base font-normal text-foreground active:bg-surface-sunken"
          >
            {l("重试", "Try again")}
          </button>
        )}
      </div>
    </div>
  );
}

export function ItemDetailContent({
  item,
  original = false,
}: {
  item: SiteItemDetail;
  original?: boolean;
}) {
  // Self-contained shell context so the content also renders standalone (tests, embeds);
  // inside PublicLayout the nested provider derives the same language/base from the path.
  return (
    <HotspotShellProvider>
      <ItemView item={item} original={original} />
    </HotspotShellProvider>
  );
}

interface ItemActionSpec {
  key: string;
  label: string;
  icon: (size: number) => ReactNode;
  onSelect?: () => void;
  href?: string;
  download?: boolean;
  /** Shown only in the desktop menu (phones already have Share on the bottom toolbar). */
  menuOnly?: boolean;
}

/**
 * The tag chips beside the topic chips: a tag that is a topic's own leads to the topic's page,
 * and beside that topic's chip it is not repeated.
 */
function tagChips(
  item: SiteItemDetail,
  to: (path: string) => string
): Array<{ tag: string; label: string; to: string }> {
  const shown = new Set(item.topics.map((topic) => topic.slug));
  return item.tags.flatMap((tag) => {
    const label = tag.trim();
    if (!label) return [];
    const topic = item.tagTopics[tag];
    if (topic && shown.has(topic)) return [];
    return [
      {
        tag,
        label,
        to: topic ? to(`/topics/${encodeURIComponent(topic)}`) : to(`/all?tag=${encodeURIComponent(tag)}`),
      },
    ];
  });
}

function ItemView({ item, original }: { item: SiteItemDetail; original: boolean }) {
  const { l, english, base, to } = useHotspotShell();
  const markRead = useHotspotReadingStore((s) => s.markRead);
  const [outlineOpen, setOutlineOpen] = useState(false);
  const [actionsOpen, setActionsOpen] = useState(false);
  const [hydrated, setHydrated] = useState(false);
  const [followups, setFollowups] = useState<StoryFollowupsResponse | null>(item.followups ?? null);

  useEffect(() => {
    markRead(item.id);
  }, [item.id, markRead]);
  useEffect(() => {
    setHydrated(true);
  }, []);
  // Followups embedded in the detail payload win; otherwise read them for the item's story.
  useEffect(() => {
    if (item.followups !== undefined || !item.story) return;
    const controller = new AbortController();
    hotspotPublicApi
      .followups(item.story.publicId, [item.id], controller.signal)
      .then((payload) => {
        if (!controller.signal.aborted) setFollowups(payload);
      })
      .catch(() => {
        // The所属事件 block still links to the event page without followups.
      });
    return () => controller.abort();
  }, [item.followups, item.id, item.story]);

  const hasTranslation = item.hasTranslation;
  const lang: "zh" | "original" = original ? "original" : item.bodyLanguage;
  // Switched between 中文 and 原文, the new text fades in where the old one was.
  const prevLang = useRef(lang);
  const switched = prevLang.current !== lang;
  useEffect(() => {
    prevLang.current = lang;
  }, [lang]);

  const itemPath = to(`/items/${encodeURIComponent(item.id)}`);
  const shareUrl = typeof window === "undefined" ? itemPath : `${window.location.origin}${itemPath}`;
  const share = () => void shareOrCopy(item.title, shareUrl, l);
  const copyLink = async () => {
    try {
      await copyText(shareUrl);
      showHotspotToast(l("链接已复制", "Link copied"));
    } catch {
      showHotspotToast(l("复制失败", "Couldn't copy"));
    }
  };
  const copyMarkdown = async () => {
    try {
      const res = await fetch(hotspotPublicApi.markdownUrl(item.id));
      if (!res.ok) throw new Error(String(res.status));
      await copyText(await res.text());
      showHotspotToast(l("Markdown 已复制", "Markdown copied"));
    } catch {
      showHotspotToast(l("复制失败，请在浏览器中打开后导出", "Couldn't copy. Open this page in a browser to export it."));
    }
  };

  const bodyHtml =
    lang === "zh" ? (item.body?.zh ?? item.body?.original ?? null) : (item.body?.original ?? item.body?.zh ?? null);
  const bodyLabel = !item.body
    ? null
    : lang === "zh" && item.body.zhKind === "translation"
      ? l("正文 · AI 翻译", "Full text · AI translation")
      : lang === "original"
        ? l("正文 · 原文", "Full text · Original")
        : l("正文", "Full text");
  const x = parseXPost(item);
  const isX = !!x;
  // A post reads under its author; one that publishes a long X Article reads like an article.
  const isPost = isX && !x.article;
  const byline = isX ? null : bylineOf(item.author, item.source.name);
  // Without a reliable date from the original, the time shown is when it was collected.
  const shownAt = item.publishedDay ?? item.publishedAt ?? item.discoveredAt;
  const shownDate = item.publishedDay
    ? /^\d{4}-\d{2}-\d{2}$/.test(item.publishedDay)
      ? monthDayLabel(item.publishedDay, english)
      : item.publishedDay
    : fullDateTime(shownAt);
  const relative = hydrated && !item.publishedDay && shownAt ? timeAgo(shownAt, l) : null;
  const timeLabel = item.publishedAt ? l("发布时间", "Published") : l("收录时间", "Added");
  const summaryOnly = item.readingMode === "summary-only";
  const showOutline = item.outline.length >= 3;
  const originalLabel = isX ? l("在 X 查看原推", "View on X") : l("打开原文", "Open original");

  const related = item.relatedStories.filter((s) => s.publicId !== item.story?.publicId);
  const summaryRuns = useMemo(
    () => linkMentions(item.summary, item.mentions ?? [], to),
    // `to` is derived from `base`; depending on base keeps the runs stable across renders.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [item.summary, item.mentions, base]
  );
  const daily = item.daily && {
    to: to(`/daily/${encodeURIComponent(item.daily.key)}`),
    name: dailyName(item.daily, l),
  };
  const tags = tagChips(item, to);
  const tagLinks = tags.slice(0, 8).map(({ tag, label, to: href }) => (
    <Link key={tag} to={href} rel={href.includes("/all?") ? "nofollow" : undefined} className="chip">
      #{label}
    </Link>
  ));
  const reasonLabel = l("推荐理由", "Why it matters");

  const backButton = (
    <span className="[&>a]:mb-0">
      <BackLink to={item.selected ? "/" : "/all"} zh="返回" en="Back" />
    </span>
  );
  // One source of truth for secondary article actions: desktop menu, phones a bottom sheet.
  // No poster action: the cute backend has no poster endpoint, so none is invented.
  const itemActions: ItemActionSpec[] = [
    ...(sharesBySheet()
      ? [
          {
            key: "share",
            label: l("分享链接", "Share link"),
            icon: (s: number) => <IconShare size={s} />,
            onSelect: share,
            menuOnly: true,
          },
        ]
      : []),
    { key: "copy", label: l("复制链接", "Copy link"), icon: (s) => <IconCopy size={s} />, onSelect: () => void copyLink() },
    ...(item.markdownAvailable
      ? [
          inWeChat()
            ? {
                key: "markdown",
                label: l("复制 Markdown", "Copy as Markdown"),
                icon: (s: number) => <IconDownload size={s} />,
                onSelect: () => void copyMarkdown(),
              }
            : {
                key: "markdown",
                label: l("导出 Markdown", "Export as Markdown"),
                icon: (s: number) => <IconDownload size={s} />,
                href: hotspotPublicApi.markdownUrl(item.id),
                download: true,
              },
        ]
      : []),
  ];
  const moreMenu = (
    <MoreMenu label={l("更多操作", "More actions")} trigger={<IconMore size={18} />}>
      {(close) => (
        <>
          {itemActions.map((a) => (
            <MenuItem
              key={a.key}
              icon={a.icon(15)}
              href={a.href}
              download={a.download}
              onSelect={() => {
                close();
                a.onSelect?.();
              }}
            >
              {a.label}
            </MenuItem>
          ))}
        </>
      )}
    </MoreMenu>
  );
  // Phones: the same actions as a sheet from the bar (分享 and 原文 are on the toolbar).
  const phoneActions: ActionRow[] = itemActions
    .filter((a) => !a.menuOnly)
    .map(({ key, label, icon, onSelect, href, download }) => ({ key, label, icon: icon(20), onSelect, href, download }));
  const originalLink = (className: string) =>
    item.links.original ? (
      <a
        href={item.links.original}
        target="_blank"
        rel="noopener noreferrer"
        className={`inline-flex h-8 items-center justify-center gap-1.5 rounded-full border border-line-strong bg-card px-3.5 text-ui-sm font-normal text-foreground transition-colors hover:border-line-strong hover:text-foreground ${className}`}
      >
        {originalLabel} <IconExternal size={13} />
      </a>
    ) : null;
  // Desktop actions head the right rail, one row as tall as 返回 at the head of the left one.
  const actions = (
    <div className="flex items-center gap-1">
      {originalLink("flex-1 hs-touch:h-11")}
      <StarButton item={item} className="size-8 hs-touch:size-11" />
      {moreMenu}
    </div>
  );
  const verdict = (item.selected || item.score !== null) && (
    <div className="flex items-center gap-2">
      {item.selected && (item.sameEvent ? <SameEventBadge /> : <SelectedBadge />)}
      <ScoreLabel score={item.score} />
    </div>
  );

  // Rails: the piece's facts on the left (wide screens), the editor's notes on the right, the
  // outline under the facts (or under the notes when only the right rail shows).
  const facts = (
    <RailSection title={l("来源", "Source")}>
      <div className="text-ui-base font-semibold leading-snug text-foreground">{isX ? x.authorName : item.source.name}</div>
      <div className="mt-1 text-ui-sm leading-relaxed text-foreground-subtle">
        {isX ? `${x.handle ? `@${x.handle} · ` : ""}X` : (byline ?? hostOf(item.links.original))}
      </div>
      <div className="mt-3 text-ui-caption text-foreground-subtle">{timeLabel}</div>
      <time dateTime={shownAt ?? undefined} className="mono mt-0.5 block text-ui-sm text-foreground">
        {shownDate}
      </time>
      <div className="mt-0.5 text-ui-caption text-foreground-subtle empty:hidden">{relative}</div>
    </RailSection>
  );
  const outline = showOutline && <ArticleOutline outline={item.outline} />;
  const notes = (
    <>
      {item.reason && !summaryOnly ? (
        <RailSection title={reasonLabel}>
          {verdict && <div className="mb-3">{verdict}</div>}
          <p className="text-ui-caption leading-[1.8] text-foreground">{item.reason}</p>
        </RailSection>
      ) : (
        verdict && (
          <RailSection title={item.score !== null ? l("AI 评分", "AI score") : undefined}>{verdict}</RailSection>
        )
      )}
      {daily && (
        <RailSection title={l("收录于", "Featured in")}>
          <div className="flex flex-wrap gap-1.5">
            <Link to={daily.to} className="chip">
              {daily.name}
            </Link>
          </div>
        </RailSection>
      )}
      {item.topics.length > 0 && (
        <RailSection title={l("主题", "Topics")}>
          <div className="flex flex-wrap gap-1.5 hs-touch:gap-y-4.5">
            <TopicLinks topics={item.topics} />
          </div>
        </RailSection>
      )}
      {tags.length > 0 && (
        <RailSection title={l("标签", "Tags")}>
          <div className="flex flex-wrap gap-1.5 hs-touch:gap-y-4.5">{tagLinks}</div>
        </RailSection>
      )}
    </>
  );

  return (
    <div className="mx-auto max-w-[var(--container-content)] pb-8">
      {item.body && <ReadingProgress />}

      {/* Phones: back to where the reader came from, the title once it has scrolled away, more actions. */}
      <PhoneBar
        back={
          item.selected
            ? { to: "/", zh: "精选", en: "Top Picks" }
            : { to: "/all", zh: "全部", en: "All" }
        }
        title={isPost ? x.authorName : item.title}
        actions={
          <BarButton label={l("更多操作", "More actions")} onClick={() => setActionsOpen(true)}>
            <IconMore size={22} />
          </BarButton>
        }
      />

      {/* The text in one column; back and the facts in the left rail, actions and notes in the right. */}
      <ArticleLayout
        left={
          <>
            {backButton}
            {facts}
            {outline}
          </>
        }
        right={
          <>
            {actions}
            {notes}
            <div className="flex min-h-0 flex-col space-y-8 hs-2xl:hidden">{outline}</div>
          </>
        }
      >
        {/* Between hs-lg and 2xl the left rail is hidden: 返回 stays at the top while reading.
            Below hs-side the right rail is hidden too, and its actions/outline join 返回. */}
        <div className="sticky top-0 z-20 -mx-2 hidden items-center justify-between gap-3 hotspot-material rounded-lg px-2 py-1.5 hs-lg:flex hs-2xl:hidden">
          {backButton}
          <div className="flex items-center gap-1 hs-side:hidden">
            {showOutline && (
              <button
                type="button"
                onClick={() => setOutlineOpen(true)}
                className="inline-flex h-8 items-center gap-1.5 rounded-full px-3 text-ui-sm font-normal text-foreground-subtle transition-colors hover:bg-surface-sunken hover:text-foreground hs-touch:h-11"
              >
                <IconList size={15} />
                {l(" 目录", " Contents")}
              </button>
            )}
            {originalLink("hs-touch:h-11")}
            <StarButton item={item} className="size-8 hs-touch:size-11" />
            {moreMenu}
          </div>
        </div>
        <article className="pb-6 pt-3 hs-lg:pt-2 hs-2xl:pt-1">
          <div className={`flex flex-wrap items-center gap-x-1.5 gap-y-1 text-ui-caption text-foreground-subtle hs-2xl:hidden ${isPost ? "" : "mb-3"}`}>
            <span className="font-semibold text-foreground">{isX ? x.authorName : item.source.name}</span>
            {isX && <span>· {x.handle ? `@${x.handle} · ` : ""}X</span>}
            {byline && <span>· {byline}</span>}
            <span>·</span>
            {!item.publishedAt && <span>{l("收录时间", "Added")}</span>}
            <time dateTime={shownAt ?? undefined} className="mono">
              {shownDate}
            </time>
            <span className="empty:hidden">{relative && `· ${relative}`}</span>
            {item.selected && (
              <span className="ml-1 hs-side:hidden">{item.sameEvent ? <SameEventBadge /> : <SelectedBadge />}</span>
            )}
            {item.score !== null && (
              <span className="ml-1 hs-side:hidden">
                <ScoreLabel score={item.score} />
              </span>
            )}
            {summaryOnly && (
              <span className="ml-1">
                <Badge tone="amber">{l("仅摘要", "Summary only")}</Badge>
              </span>
            )}
          </div>
          {isPost ? (
            <h1 className="sr-only">{item.title}</h1>
          ) : (
            <h1
              data-page-title=""
              className="text-display-sm font-bold leading-[1.38] tracking-[-0.01em] text-foreground hs-lg:text-display-md hs-lg:leading-[1.34] xl:text-display-lg xl:leading-[1.3]"
            >
              {item.title}
            </h1>
          )}
          {!isPost && item.originalTitle && (
            <p className="mt-2.5 text-ui-base leading-relaxed text-foreground-subtle">{item.originalTitle}</p>
          )}

          {item.summary && (!isPost || item.summary.replace(/\s+/g, " ").trim() !== item.title) && (
            <section className={isPost ? "mt-4" : "mt-7 xl:mt-8"}>
              <div className="mb-2 text-ui-caption font-semibold text-action">
                {summaryOnly ? l("摘要", "Summary") : l("AI 导读", "AI brief")}
              </div>
              <p className="text-ui-xl leading-[1.7] text-foreground xl:text-ui-xl xl:leading-[1.7]">
                <MentionText runs={summaryRuns} />
              </p>
            </section>
          )}

          <div className="mt-6">
            <Link
              to={buildDeepResearchPath({
                title: item.title,
                sourceUrl: item.links.original,
                english,
              })}
              onMouseEnter={preloadHome}
              onFocus={preloadHome}
              className={`${buttonClass("primary", "lg")} font-semibold`}
            >
              {l("深度调研这条热点", "Deep research this story")}
              <IconExternal size={15} />
            </Link>
            <p className="mt-2 text-ui-caption leading-relaxed text-foreground-subtle">
              {l(
                "回工作台新建深度调研会话，草稿已带上标题与原文，确认后发送。",
                "Opens a new deep-research session in the workspace with this story prefilled."
              )}
            </p>
          </div>

          {item.reason && !summaryOnly && (
            <section className="mt-6 border-t border-line pt-4 hs-side:hidden">
              <div className="mb-1 text-ui-caption font-semibold text-foreground-subtle">{reasonLabel}</div>
              <p className="text-ui-lg leading-[1.75] text-foreground">{item.reason}</p>
            </section>
          )}

          {item.sameEvent && (
            <p className="mt-5 text-ui-caption leading-relaxed text-foreground-subtle">
              {l("同一件事，精选收录的是", "Same story in Top Picks: ")}
              <Link
                to={to(`/items/${encodeURIComponent(item.sameEvent.id)}`)}
                className="text-foreground-subtle transition-colors hover:text-action"
              >
                {l(`《${item.sameEvent.title}》`, `“${item.sameEvent.title}”`)}
              </Link>
            </p>
          )}

          {((item.group && item.group.reportCount > 1) || !!item.developments?.length) && (
            <div className="mt-5">
              <div className="hidden hs-lg:block">
                <GroupSources group={item.group} developments={item.developments} parentId={item.id} />
              </div>
              <GroupButton group={item.group} developments={item.developments} parentId={item.id} />
            </div>
          )}

          {summaryOnly && (
            <p className="mt-7 rounded-sm bg-surface-sunken px-4 py-3 text-ui-caption leading-relaxed text-foreground-subtle">
              {l("本站只提供摘要与原文链接。", "Only a summary and a link to the original are available here.")}
            </p>
          )}

          {item.body && bodyHtml && (
            <section className="mt-9 border-t border-line pt-4 xl:mt-10">
              <div className="mb-6 flex items-center justify-between gap-3">
                <span className="text-ui-caption text-foreground-subtle">{bodyLabel}</span>
                {hasTranslation && (
                  <PillTabs
                    size="xs"
                    layoutId="item-body-lang"
                    label={l("正文语言", "Full text language")}
                    active={lang}
                    items={[
                      { key: "zh", label: l("中文", "Chinese"), replace: true, to: itemPath },
                      {
                        key: "original",
                        label: l("原文", "Original"),
                        replace: true,
                        to: `${itemPath}/original`,
                      },
                    ]}
                  />
                )}
              </div>
              {hasTranslation && lang === "zh" && !item.body.complete && (
                <p className="mb-5 rounded-sm bg-surface-sunken px-3 py-2 text-ui-caption text-foreground-subtle">
                  {l("译文尚不完整，完整内容请切换到原文。", "The translation isn't complete yet. Switch to the original for the full text.")}
                </p>
              )}
              <div key={lang} className={switched ? "anim-fade-in" : undefined}>
                <ArticleBody bodyKey={`${item.id}:${lang}`} html={bodyHtml} />
              </div>
            </section>
          )}

          {isX && x.media.length > 0 && <MediaGallery media={x.media} postUrl={item.links.original} />}
          {isX && x.quoted && <QuotedPost quoted={x.quoted} original={lang === "original"} />}

          <p className="mt-8 text-ui-caption text-foreground-subtle">
            {l("来源：", "Source: ")}
            {item.links.original ? (
              <a href={item.links.original} target="_blank" rel="noopener noreferrer" className="text-foreground-subtle hover:text-action">
                {isX ? x.authorName : item.source.name}
              </a>
            ) : (
              <span className="text-foreground-subtle">{isX ? x.authorName : item.source.name}</span>
            )}
            {hostOf(item.links.original) && <span> · {hostOf(item.links.original)}</span>}
          </p>

          {(daily || item.topics.length > 0 || tags.length > 0) && (
            <div className="mt-4 flex flex-wrap gap-1.5 hs-side:hidden hs-touch:gap-y-4.5">
              {daily && (
                <Link to={daily.to} className="chip">
                  {l(`收录于 ${daily.name}`, `Featured in ${daily.name}`)}
                </Link>
              )}
              <TopicLinks topics={item.topics} />
              {tagLinks.slice(0, 6)}
            </div>
          )}

          {item.story && <StoryFollowups followups={followups} story={item.story} currentId={item.id} />}

          {related.length > 0 && (
            <section className="mt-8">
              <h2 className="mb-2 text-ui-base font-semibold text-foreground">{l("相关事件", "Related stories")}</h2>
              <ul className="divide-y divide-line/60">
                {related.map((s) => (
                  <li key={s.publicId}>
                    <Link
                      to={to(`/story/${encodeURIComponent(s.publicId)}`)}
                      className="block py-2.5 text-ui-base text-foreground hover:text-action"
                    >
                      {s.title}
                    </Link>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </article>
      </ArticleLayout>

      <ReaderToolbar
        item={item}
        originalUrl={item.links.original}
        originalLabel={isX ? l("原推", "View on X") : l("原文", "Original")}
        onOutline={showOutline ? () => setOutlineOpen(true) : undefined}
        onShare={share}
      />
      {showOutline && <OutlineSheet open={outlineOpen} onClose={() => setOutlineOpen(false)} outline={item.outline} />}
      <ActionsSheet open={actionsOpen} onClose={() => setActionsOpen(false)} rows={phoneActions} />
    </div>
  );
}
