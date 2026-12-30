import {
  Pagination,
  PaginationContent,
  PaginationItem,
  PaginationLink,
  PaginationNext,
  PaginationPrevious,
} from "@/components/ui/pagination";
import { Spinner } from "@/components/ui/spinner";
import { EmptyState } from "@/components/ui/empty-state";
import { ArrowLeft, Sparkles } from "lucide-react";
import { useEffect, useRef } from "react";
import { Link } from "react-router-dom";

import FeaturedConversationCard from "@/components/FeaturedConversationCard";
import { ROUTES } from "@/router/routes";
import type {
  FeaturedConversationCard as FeaturedConversationCardModel,
  FeaturedConversationPage,
} from "@/services/featuredConversation";

type FeaturedConversationsViewProps = {
  embedded?: boolean;
  page: FeaturedConversationPage;
  loading: boolean;
  loadError?: string | null;
  onRetry?: () => void;
  pageNo: number;
  pageSize: number;
  onPageChange: (pageNo: number) => void;
  onSelectCard?: (featuredId: string) => void;
};

const PUBLIC_CASES_LABEL = "公开案例库";
const FEATURED_CONVERSATIONS_TITLE = "精品对话";
const FEATURED_CONVERSATIONS_DESCRIPTION =
  "浏览管理员公开发布的高质量会话回放，直接查看完整过程与结论。";
const BACK_TO_HOME_LABEL = "返回首页";

/**
 * 多卡同名时展示层区分：优先加发布日期，同日再加序号。
 * 只改展示标题，不动数据；摘要若与原标题相同一并清掉，避免卡内重复。
 */
export function disambiguateFeaturedTitles(
  list: FeaturedConversationCardModel[]
): FeaturedConversationCardModel[] {
  const normalize = (value: string) => (value || "").trim().replace(/\s+/g, " ");
  const counts = new Map<string, number>();
  for (const card of list) {
    const key = normalize(card.title);
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }
  const used = new Set<string>();
  return list.map((card) => {
    const title = normalize(card.title) || "未命名案例";
    if ((counts.get(title) ?? 0) <= 1 && !used.has(title)) {
      used.add(title);
      return card.title === title ? card : { ...card, title };
    }
    const date = (card.publishedAt || card.contentLastActiveAt || "").slice(0, 10);
    const base = date ? `${title} · ${date}` : title;
    let displayTitle = base;
    let suffix = 2;
    while (used.has(displayTitle)) {
      displayTitle = `${base}（${suffix}）`;
      suffix += 1;
    }
    used.add(displayTitle);
    const summary =
      normalize(card.summary).replace(/[。.!！?？…]+$/, "") ===
      title.replace(/[。.!！?？…]+$/, "")
        ? ""
        : card.summary;
    return { ...card, title: displayTitle, summary };
  });
}

export function FeaturedConversationsView(
  props: FeaturedConversationsViewProps
) {
  const hasCards = props.page.list.length > 0;
  // 动效批次 D：详情返回后列表滚动位置保留。独立页与嵌入页分开记，
  // 按页码分键；滚动时写入 sessionStorage，卡片到位后只恢复一次。
  const scrollRef = useRef<HTMLDivElement>(null);
  const restoredKeyRef = useRef<string | null>(null);
  const scrollStorageKey = `cute:featured-scroll:${props.embedded ? "embedded" : "standalone"}:${props.pageNo}`;
  useEffect(() => {
    if (!hasCards || restoredKeyRef.current === scrollStorageKey) {
      return;
    }
    restoredKeyRef.current = scrollStorageKey;
    try {
      const saved = Number(
        window.sessionStorage.getItem(scrollStorageKey) ?? 0
      );
      if (saved > 0 && scrollRef.current) {
        scrollRef.current.scrollTop = saved;
      }
    } catch {
      // sessionStorage 不可用只丢滚动恢复，不挡列表本身。
    }
  }, [hasCards, scrollStorageKey]);
  const handleScroll = () => {
    try {
      window.sessionStorage.setItem(
        scrollStorageKey,
        String(scrollRef.current?.scrollTop ?? 0)
      );
    } catch {
      // 同上：写不进不影响浏览。
    }
  };
  const totalFeaturedCount = props.page.total || props.page.list.length;
  const totalPages = Math.ceil(props.page.total / props.pageSize);

  return (
    <div
      ref={scrollRef}
      onScroll={handleScroll}
      className="h-full w-full overflow-y-auto bg-chat-surface-soft text-chat-text"
    >
      <div className="mx-auto w-full max-w-[var(--container-content)] px-5 pb-20 pt-10 sm:px-8 sm:pt-16">
        <div className="mb-10 flex items-start justify-between gap-4">
          <div className="min-w-0">
            <div className="mb-3 inline-flex items-center gap-1.5 rounded-full bg-chat-surface-soft px-2.5 py-1 text-ui-sm text-chat-text-soft">
              <Sparkles className="h-3.5 w-3.5" />
              {PUBLIC_CASES_LABEL}
            </div>
            <h1 className="text-display-lg font-semibold text-chat-text sm:text-display-2xl">
              {FEATURED_CONVERSATIONS_TITLE}
            </h1>
            <p className="mt-2 max-w-[48ch] text-ui-base leading-7 text-chat-text-muted">
              {FEATURED_CONVERSATIONS_DESCRIPTION}
            </p>
          </div>

          {!props.embedded ? (
            <Link
              to={ROUTES.HOME}
              className="inline-flex h-9 shrink-0 items-center gap-2 rounded-full bg-chat-surface-soft px-3.5 text-ui-caption font-normal text-chat-text-soft transition-colors hover:text-chat-text"
            >
              <ArrowLeft className="h-4 w-4" />
              <span>{BACK_TO_HOME_LABEL}</span>
            </Link>
          ) : null}
        </div>

        {props.loadError && hasCards && !props.loading ? (
          <div
            role="alert"
            className="mb-5 flex flex-wrap items-center justify-between gap-3 rounded-lg bg-fill-2 px-3 py-2 text-ui-sm text-chat-text-soft"
          >
            <span>刷新失败：{props.loadError}（已保留上次数据）</span>
            <button
              type="button"
              onClick={() => props.onRetry?.()}
              className="font-normal text-chat-accent"
            >
              重试
            </button>
          </div>
        ) : null}
        {hasCards ? (
          <div className="mb-5 flex items-center justify-between gap-3 text-ui-sm text-chat-text-soft">
            <span className="tabular-nums">共 {totalFeaturedCount} 个案例</span>
            <span role={props.loading ? "status" : undefined}>
              {props.loading ? "加载中…" : "点击卡片查看完整回放"}
            </span>
          </div>
        ) : null}

        {props.loadError && !props.loading && !hasCards ? (
          <div className="rounded-xl bg-chat-surface/70 py-20">
            <EmptyState
              title="精品对话加载失败"
              description={props.loadError}
              action={
                <button
                  type="button"
                  onClick={() => props.onRetry?.()}
                  className="rounded-full bg-primary px-4 py-2 text-ui-caption font-medium text-primary-foreground transition-colors hover:bg-primary/80"
                >
                  重试
                </button>
              }
            />
          </div>
        ) : props.loading && !hasCards ? (
          <div
            aria-busy="true"
            className="flex min-h-[360px] items-center justify-center rounded-xl bg-chat-surface"
          >
            <Spinner className="size-8" aria-label="加载中" />
          </div>
        ) : hasCards ? (
          <>
            {/* 翻页保留旧卡片只降透明，不整块换 spinner 丢上下文。 */}
            <div
              aria-busy={props.loading || undefined}
              className={`grid gap-5 transition-opacity sm:grid-cols-2 xl:grid-cols-3 ${props.loading ? "opacity-60" : "opacity-100"}`}
            >
              {disambiguateFeaturedTitles(props.page.list).map((card) => (
                <FeaturedConversationCard
                  key={card.featuredId}
                  card={card}
                  variant="grid"
                  onSelect={props.onSelectCard}
                />
              ))}
            </div>

            {props.page.total > props.pageSize ? (
              <div className="mt-10 flex justify-center">
                <Pagination>
                  <PaginationContent>
                    {props.pageNo > 1 ? (
                      <PaginationItem>
                        <PaginationPrevious
                          href="#"
                          onClick={(event) => {
                            event.preventDefault();
                            props.onPageChange(props.pageNo - 1);
                          }}
                        />
                      </PaginationItem>
                    ) : null}
                    {Array.from(
                      { length: totalPages },
                      (_, index) => index + 1
                    ).map((pageNo) => (
                      <PaginationItem key={pageNo}>
                        <PaginationLink
                          href="#"
                          isActive={pageNo === props.pageNo}
                          onClick={(event) => {
                            event.preventDefault();
                            props.onPageChange(pageNo);
                          }}
                        >
                          {pageNo}
                        </PaginationLink>
                      </PaginationItem>
                    ))}
                    {props.pageNo < totalPages ? (
                      <PaginationItem>
                        <PaginationNext
                          href="#"
                          onClick={(event) => {
                            event.preventDefault();
                            props.onPageChange(props.pageNo + 1);
                          }}
                        />
                      </PaginationItem>
                    ) : null}
                  </PaginationContent>
                </Pagination>
              </div>
            ) : null}
          </>
        ) : (
          <div className="rounded-xl bg-chat-surface/70 py-20">
            <EmptyState
              title="暂无已发布的精品对话"
              description="管理员发布精品对话后会出现在这里。"
              action={
                <Link
                  to={ROUTES.HOME}
                  className="inline-flex h-9 items-center gap-2 rounded-full bg-primary px-4 text-ui-caption font-normal text-primary-foreground transition-colors hover:bg-primary/80"
                >
                  <ArrowLeft className="h-4 w-4" />
                  返回首页
                </Link>
              }
            />
          </div>
        )}
      </div>
    </div>
  );
}
