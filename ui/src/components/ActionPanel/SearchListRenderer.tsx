import React, { useMemo } from "react";
import { motion } from "motion/react";
import { ExternalLink, LoaderCircle, Search } from "lucide-react";

import { Badge } from "@/components/ui/badge";
import { SearchSiteIcon } from "@/components/SearchSiteIcon";
import { cn } from "@/lib/utils";
import { jumpUrl } from "@/utils";
import { isSafeBrowserUrl } from "@/utils/fileUrl";
import { useToolEntranceAnimation } from "@/components/Dialogue/tools/useToolEntranceAnimation";

import type { SearchListItem } from "./type";

function hostnameFromUrl(url: string): string {
  if (!url) return "";
  try {
    const u = new URL(url.startsWith("http") ? url : `https://${url}`);
    return u.hostname.replace(/^www\./, "");
  } catch {
    return url.replace(/^https?:\/\//, "").split("/")[0] || url;
  }
}

function normalizeSnippet(text: string, title: string): string {
  const t = text?.trim() || "";
  if (!t) return "";
  // Avoid showing a stray leading fragment that duplicates title numbering (e.g. blogs).
  if (title && t.length < 24 && title.includes(t)) return "";
  return t;
}

function shortPublishedLabel(raw?: string): string {
  const value = raw?.trim() ?? "";
  if (!value || value.toLowerCase() === "unknown") {
    return "";
  }
  const match =
    /^(\d{4}-\d{2}-\d{2})/.exec(value) ?? /^(\d{4})/.exec(value);
  return match ? match[1] : "";
}

interface SearchListRendererProps {
  list?: SearchListItem[];
  eyebrow?: string;
  title?: string;
  subtitle?: string;
  loading?: boolean;
  emptyTitle?: string;
  emptyDescription?: string;
  className?: string;
}

const SearchListItemComponent: CuteType.FC<SearchListItem & { index: number }> = React.memo(
  ({
    name,
    pageContent,
    url,
    index,
    kind,
    interactive,
    metaLabel,
    faviconUrl,
    publishedDate,
  }) => {
    const host = hostnameFromUrl(url);
    const snippet = normalizeSnippet(pageContent, name);
    const dateLabel = shortPublishedLabel(publishedDate);
    const clickable =
      interactive !== false && isSafeBrowserUrl(url, ["http:", "https:"]);
    const shouldAnimateEntrance = useToolEntranceAnimation(
      `search:${url || name}`,
      true
    );

    return (
      <motion.article
        initial={shouldAnimateEntrance ? { opacity: 0, y: 8 } : false}
        animate={{
          opacity: 1,
          y: 0,
        }}
        transition={{
          duration: 0.22,
          delay: Math.min(index * 0.04, 0.24),
          ease: [0.25, 0.46, 0.45, 0.94],
        }}
        className={cn(
          "group rounded-2xl border border-[var(--chat-border)]/50 bg-[var(--chat-surface)] px-4 py-4 transition-colors duration-200",
          clickable
            ? "cursor-pointer hover:bg-[var(--chat-surface-soft)]"
            : "cursor-default"
        )}
        onClick={() => {
          if (clickable) {
            jumpUrl(url);
          }
        }}
        onKeyDown={(e: React.KeyboardEvent<HTMLElement>) => {
          if (!clickable) {
            return;
          }
          if (e.key === "Enter" || e.key === " ") {
            e.preventDefault();
            jumpUrl(url);
          }
        }}
        role={clickable ? "link" : undefined}
        tabIndex={clickable ? 0 : undefined}
      >
        <div className="flex gap-3.5">
          <div
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--chat-border)]/40 bg-[var(--chat-surface-muted)] text-[var(--chat-text-muted)]"
            aria-hidden
          >
            {kind === "query" ? (
              <Search className="h-4 w-4" strokeWidth={1.75} />
            ) : (
              <SearchSiteIcon
                domain={host}
                faviconUrl={faviconUrl}
                className="h-5 w-5 rounded-md text-xs"
              />
            )}
          </div>
          <div className="min-w-0 flex-1">
            <h3 className="text-[length:var(--content-font-size)] font-medium leading-snug tracking-[-0.01em] text-[var(--chat-text)] transition-colors duration-200 group-hover:text-[var(--chat-text)]">
              {name || "未命名来源"}
            </h3>
            {snippet ? (
              <p className="mt-2 line-clamp-3 text-ui-caption leading-relaxed text-[var(--chat-text-soft)]">
                {snippet}
              </p>
            ) : null}
            {host ? (
              <div className="mt-3 flex items-center gap-1.5 font-mono text-ui-sm text-[var(--chat-text-muted)]">
                <ExternalLink className="h-3 w-3 shrink-0 opacity-70" strokeWidth={2} />
                <span className="truncate">{host}</span>
                {dateLabel ? (
                  <span
                    className="shrink-0 tabular-nums text-[var(--chat-text-muted)]"
                    data-testid="search-source-date"
                  >
                    {dateLabel}
                  </span>
                ) : null}
              </div>
            ) : metaLabel ? (
              <div className="mt-3 inline-flex items-center rounded-full bg-[var(--chat-surface)] px-2.5 py-1 text-ui-sm font-medium text-[var(--chat-text-muted)]">
                {metaLabel}
              </div>
            ) : null}
          </div>
        </div>
      </motion.article>
    );
  }
);

SearchListItemComponent.displayName = "SearchListItemComponent";

/**
 * 工作区检索结果列表：与全局 chat 变量、Instrument 系排版一致，无描边，靠层级与阴影区分。
 */
const SearchListRenderer: CuteType.FC<SearchListRendererProps> = React.memo(({
  list,
  eyebrow = "检索来源",
  title = "网页与文档",
  subtitle,
  loading = false,
  emptyTitle = "暂无检索结果",
  emptyDescription = "任务返回后，匹配的网页来源会显示在这里。",
  className,
}) => {
  const count = list?.length ?? 0;

  const resolvedSubtitle = useMemo(() => {
    if (subtitle) {
      return subtitle;
    }
    if (count <= 0) return "";
    return count === 1 ? "1 条来源" : `${count} 条来源`;
  }, [count, subtitle]);

  if (!list?.length) {
    return (
      <div className="mx-auto flex w-full max-w-xl flex-col items-center justify-center px-4 py-16 text-center">
        <div className="mb-4 flex h-14 w-14 items-center justify-center rounded-2xl border border-[var(--chat-border)]/50 bg-[var(--chat-surface)] text-[var(--chat-text-muted)]">
          {loading ? (
            <LoaderCircle className="h-6 w-6 animate-spin" strokeWidth={1.5} />
          ) : (
            <Search className="h-6 w-6" strokeWidth={1.5} />
          )}
        </div>
        <p className="text-[length:var(--content-font-size)] font-medium text-[var(--chat-text)]">{emptyTitle}</p>
        <p className="mt-1 max-w-[280px] text-ui-caption leading-relaxed text-[var(--chat-text-soft)]">
          {emptyDescription}
        </p>
      </div>
    );
  }

  return (
    <div className={cn("mx-auto w-full max-w-2xl px-1 pb-8 pt-2", className)}>
      <div className="mb-6 flex flex-wrap items-center gap-3">
        <div className="flex h-10 w-10 items-center justify-center rounded-xl border border-[var(--chat-border)]/50 bg-[var(--chat-surface-muted)] text-[var(--chat-text-muted)]">
          {loading ? (
            <LoaderCircle className="h-5 w-5 animate-spin" strokeWidth={1.75} />
          ) : (
            <Search className="h-5 w-5" strokeWidth={1.75} />
          )}
        </div>
        <div className="min-w-0 flex-1">
          <p className="font-sans text-ui-xs font-semibold uppercase tracking-[0.12em] text-[var(--chat-text-muted)]">
            {eyebrow}
          </p>
          <p className="mt-0.5 text-[length:var(--content-font-size)] font-medium tracking-[-0.02em] text-[var(--chat-text)]">
            {title}
          </p>
        </div>
        {resolvedSubtitle ? (
          <Badge variant="secondary" className="h-6 shrink-0 px-2.5 text-ui-sm font-medium">
            {resolvedSubtitle}
          </Badge>
        ) : null}
      </div>

      <div className="flex flex-col gap-3">
        {list.map((item, index) => (
          <SearchListItemComponent
            key={`${item.url || item.name}#${index}`}
            index={index}
            name={item.name}
            pageContent={item.pageContent}
            url={item.url}
            kind={item.kind}
            interactive={item.interactive}
            metaLabel={item.metaLabel}
            faviconUrl={item.faviconUrl}
            publishedDate={item.publishedDate}
          />
        ))}
      </div>
    </div>
  );
});

SearchListRenderer.displayName = "SearchListRenderer";

export default SearchListRenderer;
