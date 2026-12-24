import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { AlertCircle, Loader2, RefreshCw, Star } from "lucide-react";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import type { FeedItemSummary, GroupReport } from "@/services/hotspot/types";
import { buildHotspotItemPath } from "@/router/routes";

export function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return "";
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return "";
  }
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  }).format(date);
}

export function formatDate(value: string | null | undefined): string {
  if (!value) {
    return "";
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return "";
  }
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(date);
}

export function beijingDay(value: string | null | undefined): string {
  if (!value) {
    return "";
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return "";
  }
  return new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(date);
}

export function PageWidth({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <div className={cn("mx-auto w-full max-w-[var(--container-content)] px-4 py-8 sm:px-6", className)}>
      {children}
    </div>
  );
}

export function PublicLoading({ label = "加载中…" }: { label?: string }) {
  return (
    <div className="flex items-center justify-center gap-2 py-16 text-ui-caption text-foreground-subtle">
      <Loader2 className="size-4 animate-spin" />
      <span>{label}</span>
    </div>
  );
}

export function PublicError({
  message,
  onRetry,
}: {
  message: string;
  onRetry?: () => void;
}) {
  return (
    <div className="flex flex-col items-center gap-3 rounded-xl border border-card-border bg-surface px-6 py-12 text-center">
      <AlertCircle className="size-6 text-danger" />
      <p className="text-ui-base text-foreground">{message}</p>
      {onRetry ? (
        <Button type="button" variant="outline" size="sm" onClick={onRetry}>
          <RefreshCw className="size-3.5" />
          重试
        </Button>
      ) : null}
    </div>
  );
}

export function EmptyState({ text }: { text: string }) {
  return (
    <div className="rounded-xl border border-dashed border-card-border px-6 py-14 text-center text-ui-caption text-foreground-subtlest">
      {text}
    </div>
  );
}

export function Pill({
  children,
  tone = "neutral",
  className,
}: {
  children: ReactNode;
  tone?: "neutral" | "accent" | "success" | "warning" | "danger";
  className?: string;
}) {
  const toneClass = {
    neutral: "bg-muted text-foreground-subtle",
    accent: "bg-action-soft text-action",
    success: "bg-status-success-bg text-status-success-text",
    warning: "bg-warning-soft text-warning",
    danger: "bg-danger-soft text-danger",
  }[tone];
  return (
    <span
      className={cn(
        "inline-flex items-center rounded-full px-2 py-0.5 text-ui-xs font-semibold",
        toneClass,
        className
      )}
    >
      {children}
    </span>
  );
}

export function FeedCard({
  item,
  compact = false,
  read = false,
  favorite = false,
  onToggleFavorite,
  onOpen,
}: {
  item: FeedItemSummary;
  compact?: boolean;
  read?: boolean;
  favorite?: boolean;
  onToggleFavorite?: (item: FeedItemSummary) => void;
  onOpen?: (item: FeedItemSummary) => void;
}) {
  return (
    <article
      className={cn(
        "group rounded-xl border border-card-border bg-surface p-4 transition-colors hover:border-border-hover",
        compact ? "sm:p-4" : "sm:p-5"
      )}
    >
      <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
        <span className="font-semibold text-foreground-subtle">{item.source.name}</span>
        <span>·</span>
        <time dateTime={item.timelineAt ?? item.publishedAt ?? undefined}>
          {formatDateTime(item.timelineAt ?? item.publishedAt)}
        </time>
        {item.selected ? <Pill tone="accent">精选</Pill> : null}
        {item.sameEvent ? <Pill tone="neutral">同事件</Pill> : null}
        {read ? <Pill tone="neutral">已读</Pill> : null}
        {onToggleFavorite ? (
          <button
            type="button"
            onClick={() => onToggleFavorite(item)}
            aria-label={favorite ? "取消收藏" : "收藏"}
            aria-pressed={favorite}
            className={cn(
              "ml-auto inline-flex size-7 items-center justify-center rounded-full transition-colors hover:bg-muted",
              favorite ? "text-warning" : "text-foreground-subtlest hover:text-foreground"
            )}
          >
            <Star className={cn("size-4", favorite ? "fill-current" : undefined)} />
          </button>
        ) : null}
      </div>
      <Link
        to={buildHotspotItemPath(item.id)}
        onClick={() => onOpen?.(item)}
        className="mt-2 block text-ui-lg font-semibold leading-snug text-foreground hover:text-action"
      >
        {item.title}
      </Link>
      {item.summary ? (
        <p className="mt-2 text-ui-base leading-relaxed text-foreground-subtle">
          {item.summary}
        </p>
      ) : null}
      {item.reason && !item.sameEvent ? (
        <p className="mt-2 text-ui-sm text-action">{item.reason}</p>
      ) : null}
      {item.sameEvent ? (
        <p className="mt-2 text-ui-sm text-foreground-subtle">
          同一件事，精选收录的是{" "}
          <Link
            to={buildHotspotItemPath(item.sameEvent.id)}
            className="text-action underline-offset-4 hover:underline"
          >
            《{item.sameEvent.title}》
          </Link>
        </p>
      ) : null}
      {item.tags.length > 0 ? (
        <div className="mt-3 flex flex-wrap gap-1.5">
          {item.tags.slice(0, 4).map((tag) => (
            <Pill key={tag}>{tag}</Pill>
          ))}
        </div>
      ) : null}
    </article>
  );
}

export function DevelopmentList({ items }: { items: GroupReport[] }) {
  if (items.length === 0) {
    return null;
  }
  return (
    <div className="mt-3 space-y-2 border-l-2 border-card-border pl-3">
      {items.map((item) => (
        <div key={item.id} className="text-ui-sm">
          <Link
            to={buildHotspotItemPath(item.id)}
            className="text-foreground-subtle hover:text-action"
          >
            {item.title}
          </Link>
          <span className="ml-2 text-foreground-subtlest">{item.source.name}</span>
        </div>
      ))}
    </div>
  );
}
