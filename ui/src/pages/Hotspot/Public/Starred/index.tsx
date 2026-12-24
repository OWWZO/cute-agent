import { useCallback, useEffect, useMemo, useRef, useState, type ChangeEvent } from "react";
import { Link } from "react-router-dom";
import { Download, Trash2, Upload } from "lucide-react";
import { Button } from "@/components/ui/button";
import { buildHotspotItemPath, ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ItemAvailabilityMap } from "@/services/hotspot/types";
import {
  EmptyState,
  PageWidth,
  Pill,
  PublicLoading,
  formatDateTime,
} from "../components";
import { applySeo } from "../seo";
import {
  useHotspotReadingStore,
  type FavoriteEntry,
} from "../readingStore";

type Filter = "all" | "unread";

export function availabilityLabel(status?: string): { text: string; tone: "success" | "warning" | "neutral" } {
  if (status === "public") {
    return { text: "可阅读", tone: "success" };
  }
  if (status === "summary-only") {
    return { text: "仅摘要", tone: "warning" };
  }
  if (status === "unavailable") {
    return { text: "已下架", tone: "neutral" };
  }
  return { text: "状态待刷新", tone: "neutral" };
}

export default function Starred() {
  const favorites = useHotspotReadingStore((state) => state.favorites);
  const read = useHotspotReadingStore((state) => state.read);
  const removeFavorite = useHotspotReadingStore((state) => state.removeFavorite);
  const markRead = useHotspotReadingStore((state) => state.markRead);
  const unmarkRead = useHotspotReadingStore((state) => state.unmarkRead);
  const clearRead = useHotspotReadingStore((state) => state.clearRead);
  const exportFavorites = useHotspotReadingStore((state) => state.exportFavorites);
  const importFavorites = useHotspotReadingStore((state) => state.importFavorites);
  const [availability, setAvailability] = useState<ItemAvailabilityMap>({});
  const [filter, setFilter] = useState<Filter>("all");
  const [loading, setLoading] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const fileRef = useRef<HTMLInputElement>(null);

  const readIds = useMemo(() => new Set(read.map((entry) => entry.id)), [read]);
  const idsKey = favorites.map((item) => item.id).join(",");

  useEffect(() => {
    applySeo({
      title: "收藏",
      description: "AI热点本地收藏与已读记录。",
      path: ROUTES.HOTSPOT_STARRED,
      noindex: true,
    });
  }, []);

  useEffect(() => {
    if (!idsKey) {
      setAvailability({});
      return;
    }
    const controller = new AbortController();
    setLoading(true);
    hotspotPublicApi
      .availability(idsKey.split(","), controller.signal)
      .then((payload) => setAvailability(payload))
      .catch(() => {
        if (!controller.signal.aborted) {
          setNotice("暂时无法刷新条目状态，列表仍可查看。");
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) {
          setLoading(false);
        }
      });
    return () => controller.abort();
  }, [idsKey]);

  const visible = useCallback(
    (entries: FavoriteEntry[]) =>
      filter === "unread" ? entries.filter((item) => !readIds.has(item.id)) : entries,
    [filter, readIds]
  );

  function handleExport() {
    if (typeof window === "undefined" || favorites.length === 0) {
      return;
    }
    const blob = new Blob([exportFavorites()], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement("a");
    anchor.href = url;
    anchor.download = "aihot-favorites.json";
    anchor.click();
    URL.revokeObjectURL(url);
    setNotice(`已导出 ${favorites.length} 条收藏。`);
  }

  async function handleImport(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) {
      return;
    }
    try {
      const result = importFavorites(await file.text());
      setNotice(`已导入 ${result.added} 条，跳过 ${result.skipped} 条。`);
    } catch (error) {
      setNotice(
        `导入失败：${error instanceof Error ? error.message : "文件格式不正确"}，原有收藏未改动。`
      );
    }
  }

  const rows = visible(favorites);

  return (
    <PageWidth className="space-y-5">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-display-md font-semibold text-foreground">我的收藏</h1>
          <p className="mt-1 text-ui-caption text-foreground-subtle">
            收藏和已读记录只保存在当前浏览器，不需要登录。
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button
            type="button"
            size="sm"
            variant="outline"
            disabled={favorites.length === 0}
            onClick={handleExport}
          >
            <Download className="size-3.5" />
            导出 JSON
          </Button>
          <Button
            type="button"
            size="sm"
            variant="outline"
            onClick={() => fileRef.current?.click()}
          >
            <Upload className="size-3.5" />
            导入 JSON
          </Button>
          <input
            ref={fileRef}
            type="file"
            accept="application/json,.json"
            className="hidden"
            aria-label="导入收藏 JSON 文件"
            onChange={(event) => void handleImport(event)}
          />
        </div>
      </div>

      <div className="flex flex-wrap items-center gap-2 rounded-xl border border-card-border bg-surface p-3">
        <div className="flex items-center gap-1 rounded-full bg-muted p-1">
          {(
            [
              { value: "all", label: "全部" },
              { value: "unread", label: "只看未读" },
            ] as const
          ).map((option) => (
            <button
              key={option.value}
              type="button"
              aria-pressed={filter === option.value}
              onClick={() => setFilter(option.value)}
              className={
                filter === option.value
                  ? "rounded-full bg-surface px-3 py-1 text-ui-sm font-semibold text-foreground shadow-sm"
                  : "rounded-full px-3 py-1 text-ui-sm text-foreground-subtle hover:text-foreground"
              }
            >
              {option.label}
            </button>
          ))}
        </div>
        <span className="text-ui-sm text-foreground-subtle">
          共 {favorites.length} 条，已读 {read.length} 条
        </span>
        {read.length > 0 ? (
          <Button
            type="button"
            size="sm"
            variant="ghost"
            className="ml-auto"
            onClick={() => {
              clearRead();
              setNotice("已清空已读记录。");
            }}
          >
            <Trash2 className="size-3.5" />
            清空已读
          </Button>
        ) : null}
      </div>

      {notice ? (
        <p role="status" className="rounded-xl bg-surface-sunken px-4 py-3 text-ui-caption text-foreground-subtle">
          {notice}
        </p>
      ) : null}
      {loading ? <PublicLoading label="正在刷新条目状态…" /> : null}

      {rows.length === 0 ? (
        <EmptyState
          text={
            favorites.length === 0
              ? "还没有收藏，去首页或全部动态点星标收藏感兴趣的内容。"
              : "没有未读的收藏。"
          }
        />
      ) : (
        <div className="space-y-3">
          {rows.map((entry) => {
            const status = availability[entry.id]?.status;
            const label = availabilityLabel(status);
            const isRead = readIds.has(entry.id);
            return (
              <article
                key={entry.id}
                className="rounded-xl border border-card-border bg-surface p-4"
              >
                <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
                  {entry.sourceName ? <span>{entry.sourceName}</span> : null}
                  <time dateTime={entry.savedAt}>{formatDateTime(entry.savedAt)} 收藏</time>
                  <Pill tone={label.tone}>{label.text}</Pill>
                  {isRead ? <Pill tone="neutral">已读</Pill> : null}
                </div>
                <Link
                  to={buildHotspotItemPath(entry.id)}
                  onClick={() => markRead(entry.id)}
                  className="mt-2 block text-ui-lg font-semibold leading-snug text-foreground hover:text-action"
                >
                  {availability[entry.id]?.title ?? entry.title}
                </Link>
                {availability[entry.id]?.summary ? (
                  <p className="mt-2 text-ui-base leading-relaxed text-foreground-subtle">
                    {availability[entry.id]?.summary}
                  </p>
                ) : null}
                <div className="mt-3 flex flex-wrap items-center gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    onClick={() => (isRead ? unmarkRead(entry.id) : markRead(entry.id))}
                  >
                    {isRead ? "标为未读" : "标为已读"}
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    onClick={() => removeFavorite(entry.id)}
                  >
                    取消收藏
                  </Button>
                </div>
              </article>
            );
          })}
        </div>
      )}
    </PageWidth>
  );
}
