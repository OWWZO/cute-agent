import type { ReactNode } from "react";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router-dom";
import { AlertCircle, ChevronDown, ExternalLink, Loader2, RefreshCw, Star } from "lucide-react";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import type { FeedItemSummary, GroupInfo, GroupReport } from "@/services/hotspot/types";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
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

function ReadingGroupToggle({
  open,
  onToggle,
  children,
}: {
  open: boolean;
  onToggle: () => void;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      aria-expanded={open}
      onClick={onToggle}
      className={cn(
        "inline-flex min-h-11 items-center gap-1 text-ui-sm transition-colors hover:text-action sm:min-h-0",
        open ? "text-action" : "text-foreground-subtle"
      )}
    >
      {children}
      <ChevronDown className={cn("size-3.5 transition-transform", open ? "rotate-180" : "")} />
    </button>
  );
}

export function ReadingGroup({
  group,
  developments = [],
  parentId,
}: {
  group?: GroupInfo | null;
  developments?: GroupReport[];
  parentId: string;
}) {
  const [developmentsOpen, setDevelopmentsOpen] = useState(false);
  const [sourcesOpen, setSourcesOpen] = useState(false);
  const [reports, setReports] = useState<GroupReport[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(false);
  const controllerRef = useRef<AbortController | null>(null);

  const factId = group?.factId ?? null;
  const alsoKey = (group?.alsoFactIds ?? []).join(",");
  const listed = useMemo(
    () => new Set([parentId, ...developments.map((item) => item.id)]),
    [parentId, developments]
  );
  const showsSources =
    Boolean(factId) &&
    (group!.additionalSourceCount > 0 || group!.reportCount > 1 || listed.size > 1);
  const others = (reports ?? []).filter((report) => !listed.has(report.id));

  const load = useCallback(async () => {
    if (!factId) {
      return;
    }
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setLoading(true);
    setError(false);
    try {
      const response = await hotspotPublicApi.groupReports(
        factId,
        { also: alsoKey ? alsoKey.split(",") : undefined },
        controller.signal
      );
      if (!controller.signal.aborted) {
        setReports(response.reports ?? []);
      }
    } catch {
      if (!controller.signal.aborted) {
        setError(true);
      }
    } finally {
      if (!controller.signal.aborted) {
        setLoading(false);
      }
    }
  }, [factId, alsoKey]);

  useEffect(() => () => controllerRef.current?.abort(), []);

  const toggleSources = () => {
    const next = !sourcesOpen;
    setSourcesOpen(next);
    if (next && reports === null && !loading) {
      void load();
    }
  };

  if (developments.length === 0 && !showsSources) {
    return null;
  }

  const sourcesLabel = !group
    ? ""
    : group.additionalSourceCount > 0
    ? `另外 ${group.additionalSourceCount} 家也报道了`
    : `${group.reportCount} 篇报道`;

  return (
    <div className="mt-2 space-y-2">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
        {developments.length > 0 ? (
          <ReadingGroupToggle
            open={developmentsOpen}
            onToggle={() => setDevelopmentsOpen((value) => !value)}
          >
            {developments.length} 条进展
          </ReadingGroupToggle>
        ) : null}
        {showsSources ? (
          <ReadingGroupToggle open={sourcesOpen} onToggle={toggleSources}>
            {sourcesLabel}
          </ReadingGroupToggle>
        ) : null}
      </div>

      {developments.length > 0 && developmentsOpen ? (
        <div className="rounded-lg bg-muted/50 px-3 py-2">
          <ul className="divide-y divide-card-border">
            {developments.map((item) => (
              <li key={item.id} className="flex items-baseline gap-3 py-1.5 text-ui-sm">
                <time className="w-16 shrink-0 text-ui-xs text-foreground-subtlest">
                  {formatDateTime(item.timelineAt)}
                </time>
                <Link
                  to={buildHotspotItemPath(item.id)}
                  className="min-w-0 flex-1 truncate text-foreground-subtle hover:text-action"
                >
                  {item.title}
                </Link>
                <span className="max-w-[35%] shrink-0 truncate text-ui-xs text-foreground-subtlest">
                  {item.source.name}
                </span>
              </li>
            ))}
          </ul>
        </div>
      ) : null}

      {showsSources && sourcesOpen ? (
        <div className="rounded-lg bg-muted/50 px-3 py-2">
          {loading && others.length === 0 ? (
            <div className="flex items-center gap-2 py-2 text-ui-sm text-foreground-subtle">
              <Loader2 className="size-3.5 animate-spin" />
              加载中…
            </div>
          ) : error && others.length === 0 ? (
            <button
              type="button"
              onClick={() => void load()}
              className="min-h-11 py-1 text-ui-sm text-danger hover:underline sm:min-h-0"
            >
              加载失败，重试
            </button>
          ) : others.length === 0 ? (
            <p className="py-2 text-ui-sm text-foreground-subtlest">暂无其他报道</p>
          ) : (
            <ul className="divide-y divide-card-border">
              {others.map((report) => (
                <li key={report.id} className="flex items-baseline gap-2 py-1.5 text-ui-sm">
                  <span className="w-24 shrink-0 truncate text-ui-xs text-foreground-subtlest">
                    {report.source.name}
                  </span>
                  <Link
                    to={buildHotspotItemPath(report.id)}
                    className="min-w-0 flex-1 truncate text-foreground-subtle hover:text-action"
                  >
                    {report.title}
                  </Link>
                  {report.originalUrl ? (
                    <a
                      href={report.originalUrl}
                      target="_blank"
                      rel="noopener noreferrer"
                      aria-label="打开原文"
                      className="shrink-0 text-foreground-subtlest hover:text-action"
                    >
                      <ExternalLink className="size-3.5" />
                    </a>
                  ) : null}
                </li>
              ))}
            </ul>
          )}
        </div>
      ) : null}
    </div>
  );
}
