// Saved items in this browser. Adapted from AIHOT routes/starred.tsx (MIT);
// cute keeps its unread filter, read marking and availability labels.
import { useEffect, useMemo, useRef, useState, type ChangeEvent } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ItemAvailabilityMap } from "@/services/hotspot/types";
import { PhoneBar } from "../shell/shell";
import { Badge, PillTabs } from "../shell/ui";
import { IconBookmark, IconClose, IconDownload } from "../shell/icons";
import { fullDateTime, useShellSafe } from "../Reports/shared";
import { applySeo } from "../seo";
import { useHotspotReadingStore, type FavoriteEntry } from "../readingStore";

type Filter = "all" | "unread";

export function availabilityLabel(status?: string): {
  text: string;
  tone: "success" | "warning" | "neutral";
} {
  if (status === "public") return { text: "可阅读", tone: "success" };
  if (status === "summary-only") return { text: "仅摘要", tone: "warning" };
  if (status === "unavailable") return { text: "已下架", tone: "neutral" };
  return { text: "状态待刷新", tone: "neutral" };
}

export default function Starred() {
  const { english, l, to } = useShellSafe();
  const favorites = useHotspotReadingStore((state) => state.favorites);
  const read = useHotspotReadingStore((state) => state.read);
  const removeFavorite = useHotspotReadingStore((state) => state.removeFavorite);
  const toggleFavorite = useHotspotReadingStore((state) => state.toggleFavorite);
  const markRead = useHotspotReadingStore((state) => state.markRead);
  const unmarkRead = useHotspotReadingStore((state) => state.unmarkRead);
  const clearRead = useHotspotReadingStore((state) => state.clearRead);
  const exportFavorites = useHotspotReadingStore((state) => state.exportFavorites);
  const importFavorites = useHotspotReadingStore((state) => state.importFavorites);
  const [availability, setAvailability] = useState<ItemAvailabilityMap>({});
  const [filter, setFilter] = useState<Filter>("all");
  const [notice, setNotice] = useState<{ kind: "ok" | "error"; text: string } | null>(null);
  const fileRef = useRef<HTMLInputElement>(null);
  // A row taken out here stays where it was, faded, for as long as the reader
  // is on this page: pressing its bookmark again puts it back as it was.
  const [removed, setRemoved] = useState<Array<{ item: FavoriteEntry; index: number }>>([]);
  const [bumped, setBumped] = useState<Record<string, number>>({});

  const readIds = useMemo(() => new Set(read.map((entry) => entry.id)), [read]);
  const idsKey = favorites.map((item) => item.id).join(",");

  useEffect(() => {
    applySeo({
      title: l("我的收藏", "Saved"),
      description: l(
        "收藏的 AI热点 内容，适合稍后阅读和回看。",
        "What you've saved on AI Hot, to read later or come back to."
      ),
      path: to("/starred"),
      noindex: true,
    });
  }, [l, to]);

  useEffect(() => {
    if (!idsKey) {
      setAvailability({});
      return;
    }
    const controller = new AbortController();
    const ids = idsKey.split(",");
    // Availability is checked in batches of 100, merging as answers land.
    for (let i = 0; i < ids.length; i += 100) {
      const batch = ids.slice(i, i + 100);
      hotspotPublicApi
        .availability(batch, controller.signal)
        .then((payload) => {
          if (!controller.signal.aborted) setAvailability((old) => ({ ...old, ...payload }));
        })
        .catch(() => {
          if (!controller.signal.aborted) {
            setNotice({
              kind: "error",
              text: l("暂时无法刷新条目状态，列表仍可查看。", "Couldn't refresh item status; the list still works."),
            });
          }
        });
    }
    return () => controller.abort();
  }, [idsKey, l]);

  const rows = useMemo(() => {
    const list = favorites.map((item) => ({ item, on: true }));
    for (const r of [...removed].sort((a, b) => a.index - b.index)) {
      if (!favorites.some((s) => s.id === r.item.id)) {
        list.splice(Math.min(r.index, list.length), 0, { item: r.item, on: false });
      }
    }
    return filter === "unread" ? list.filter(({ item, on }) => !on || !readIds.has(item.id)) : list;
  }, [favorites, filter, readIds, removed]);

  const unstar = (item: FavoriteEntry, index: number) => {
    setRemoved((rs) => [...rs.filter((r) => r.item.id !== item.id), { item, index }]);
    removeFavorite(item.id);
  };
  const restar = (item: FavoriteEntry) => {
    toggleFavorite({ id: item.id, title: item.title, sourceName: item.sourceName });
    setRemoved((rs) => rs.filter((r) => r.item.id !== item.id));
    setBumped((b) => ({ ...b, [item.id]: (b[item.id] ?? 0) + 1 }));
  };

  function handleExport() {
    if (typeof window === "undefined" || favorites.length === 0) return;
    const blob = new Blob([exportFavorites()], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement("a");
    anchor.href = url;
    anchor.download = `hotspot-favorites-${new Date().toISOString().slice(0, 10)}.json`;
    anchor.click();
    URL.revokeObjectURL(url);
    setNotice({
      kind: "ok",
      text: l(`已导出 ${favorites.length} 条收藏。`, `Exported ${favorites.length} saved items.`),
    });
  }

  async function handleImport(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    try {
      const result = importFavorites(await file.text());
      setNotice({
        kind: "ok",
        text: l(
          `导入完成：新增收藏 ${result.added} 条，跳过 ${result.skipped} 条。`,
          `Import complete: ${result.added} saved, ${result.skipped} skipped.`
        ),
      });
    } catch (error) {
      setNotice({
        kind: "error",
        text: l(
          `导入失败：${error instanceof Error ? error.message : "文件格式不正确"}，原有收藏未改动。`,
          "Import failed; your saved items were not changed."
        ),
      });
    }
  }

  const action =
    "inline-flex min-h-11 items-center text-ui-sm text-foreground-subtle transition-colors hover:text-action hs-lg:min-h-0 hs-touch:min-h-11";

  return (
    <div className="pb-12">
      <PhoneBar back={{ to: "/more", zh: "我的", en: "Me" }} title={l("收藏", "Saved")} />
      <header className="flex flex-col gap-2 pb-4 pt-3 hs-sm:flex-row hs-sm:items-start hs-sm:justify-between hs-lg:pt-1">
        <div>
          <h1 data-page-title="" className="text-display-sm font-semibold leading-[1.3] text-foreground">
            {l("收藏", "Saved")}
          </h1>
          <p className="mt-1.5 text-ui-caption text-foreground-subtle">
            {l(
              "收藏的 AI热点 内容，适合稍后阅读和回看。",
              "What you've saved on AI Hot, to read later or come back to."
            )}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-x-4 gap-y-1 hs-sm:pt-1.5">
          <button type="button" onClick={() => fileRef.current?.click()} className={action}>
            {l("导入文件", "Import file")}
          </button>
          {favorites.length > 0 && (
            <button type="button" onClick={handleExport} className={`${action} gap-1`}>
              <IconDownload size={13} /> {l("导出", "Export")}
            </button>
          )}
          <input
            ref={fileRef}
            type="file"
            accept="application/json,.json"
            className="sr-only"
            aria-label={l("导入收藏 JSON 文件", "Import saved-items JSON file")}
            onChange={(event) => void handleImport(event)}
          />
        </div>
      </header>

      <p className="rounded-md border border-line bg-card px-4 py-2.5 text-ui-sm text-foreground-subtle">
        {l(
          "不用登录，收藏直接存在这个浏览器里；清除浏览器数据或换设备都不会同步，换设备前可以先导出备份。",
          "No sign-in needed: saved items are kept in this browser. They don't carry over if you clear browser data or switch devices, so export a backup before you switch."
        )}
      </p>

      {notice && (
        <div className="pt-3">
          <div
            role="status"
            className={`flex items-start justify-between gap-3 rounded-md px-4 py-2.5 text-ui-caption ${
              notice.kind === "ok" ? "bg-action-soft text-action-hover dark:text-action" : "bg-danger-soft text-danger"
            }`}
          >
            {notice.text}
            <button
              type="button"
              aria-label={l("关闭", "Close")}
              onClick={() => setNotice(null)}
              className="relative shrink-0 opacity-70 transition-opacity before:absolute before:-inset-[15px] before:content-[''] hover:opacity-100"
            >
              <IconClose size={14} />
            </button>
          </div>
        </div>
      )}

      <div className="mt-4 flex flex-wrap items-center gap-3">
        <PillTabs
          size="sm"
          layoutId="starred-filter"
          label={l("收藏筛选", "Filter saved")}
          active={filter}
          onSelect={(key) => setFilter(key as Filter)}
          items={[
            { key: "all", label: l("全部", "All"), count: favorites.length },
            {
              key: "unread",
              label: l("只看未读", "Unread only"),
              count: favorites.filter((f) => !readIds.has(f.id)).length,
            },
          ]}
        />
        <span className="text-ui-sm text-foreground-subtle">
          {l(`共 ${favorites.length} 条，已读 ${read.length} 条`, `${favorites.length} saved · ${read.length} read`)}
        </span>
        {read.length > 0 && (
          <button
            type="button"
            className={`${action} ml-auto`}
            onClick={() => {
              clearRead();
              setNotice({ kind: "ok", text: l("已清空已读记录。", "Read history cleared.") });
            }}
          >
            {l("清空已读", "Clear read history")}
          </button>
        )}
      </div>

      {rows.length === 0 ? (
        <div className="mt-3 flex flex-col items-center rounded-lg border border-dashed border-line-strong px-6 py-12 text-center">
          <IconBookmark size={20} className="text-foreground-subtle" />
          <p className="mt-3 text-ui-caption text-foreground-subtle">
            {favorites.length === 0
              ? l(
                  "还没有收藏。点卡片或文章里的书签，就能收进来。",
                  "Nothing saved yet. Select the bookmark on any story to save it here."
                )
              : l("没有未读的收藏。", "No unread saved items.")}
          </p>
          <Link to={to("/")} className="mt-4 text-ui-sm font-normal text-action hover:text-action-hover">
            {l("去看精选 →", "See Top Picks →")}
          </Link>
        </div>
      ) : (
        <ul className="mt-3 hs-lg:space-y-3">
          {rows.map(({ item: entry, on }, index) => {
            const current = availability[entry.id];
            const status = current?.status;
            const unavailable = status === "unavailable";
            const label = availabilityLabel(status);
            const isRead = readIds.has(entry.id);
            const title = current?.title ?? entry.title;
            const summary = current?.summary ?? null;
            return (
              <li
                key={entry.id}
                data-card-key={entry.id}
                className={`relative border-b border-line/60 py-4 transition-opacity hs-lg:hs-card hs-lg:px-[18px] hs-lg:py-[15px] ${
                  !on ? "opacity-50" : unavailable ? "opacity-70" : "hs-lg:hs-card-hover"
                }`}
              >
                <div className="flex items-center gap-2 text-ui-sm text-foreground-subtle">
                  <span className="min-w-0 truncate text-foreground-subtle">{current?.sourceName ?? entry.sourceName}</span>
                  {status && status !== "public" && (
                    <Badge tone={status === "summary-only" ? "amber" : "neutral"}>{label.text}</Badge>
                  )}
                  {isRead && <Badge>{l("已读", "Read")}</Badge>}
                  <span className="ml-auto hidden shrink-0 hs-sm:inline">
                    {english ? (
                      <>
                        Saved <span className="num">{fullDateTime(entry.savedAt)}</span>
                      </>
                    ) : (
                      <>
                        收藏于 <span className="num">{fullDateTime(entry.savedAt)}</span>
                      </>
                    )}
                  </span>
                  <button
                    type="button"
                    aria-pressed={on}
                    aria-label={on ? l("取消收藏", "Remove from Saved") : l("收藏", "Save")}
                    title={on ? l("取消收藏", "Remove from Saved") : l("收藏", "Save")}
                    onClick={() => (on ? unstar(entry, index) : restar(entry))}
                    className={`hs-press relative z-10 -my-[11px] -mr-3 ml-auto grid size-11 shrink-0 place-items-center rounded-sm hs-sm:ml-0 hs-lg:-my-1 hs-lg:mr-0 hs-lg:size-[26px] ${
                      on ? "text-action" : "text-foreground-subtle hover:bg-surface-sunken hover:text-foreground"
                    }`}
                  >
                    <span key={bumped[entry.id] ?? 0} className={`flex ${bumped[entry.id] ? "anim-bump" : ""}`}>
                      <IconBookmark size={16} filled={on} />
                    </span>
                  </button>
                </div>
                <h2 className="mt-1.5 text-ui-lg font-[650] leading-[1.55] text-foreground">
                  {unavailable ? (
                    title
                  ) : (
                    <Link
                      to={to(`/items/${entry.id}`)}
                      onClick={() => markRead(entry.id)}
                      className="transition-colors after:absolute after:inset-0 after:content-[''] hover:text-action"
                    >
                      {title}
                    </Link>
                  )}
                </h2>
                {summary && <p className="mt-1.5 line-clamp-2 text-ui-base leading-[1.75] text-foreground-subtle">{summary}</p>}
                {unavailable && (
                  <p className="mt-2 text-ui-sm text-danger">
                    {l(
                      "这条内容已经下架，收藏会一直保留，直到你手动移除。",
                      "This story has been taken down. It stays in Saved until you remove it."
                    )}
                  </p>
                )}
                {status === "summary-only" && (
                  <p className="mt-2 text-ui-sm text-warning">
                    {l("这条内容现在只提供摘要。", "Only the summary of this story is available now.")}
                  </p>
                )}
                <div className="relative z-10 mt-2.5 flex items-center gap-4">
                  <button
                    type="button"
                    className="inline-flex min-h-11 items-center text-ui-sm text-foreground-subtle transition-colors hover:text-action hs-lg:min-h-0 hs-touch:min-h-11"
                    onClick={() => (isRead ? unmarkRead(entry.id) : markRead(entry.id))}
                  >
                    {isRead ? l("标为未读", "Mark unread") : l("标为已读", "Mark read")}
                  </button>
                  {on && (
                    <button
                      type="button"
                      className="inline-flex min-h-11 items-center text-ui-sm text-foreground-subtle transition-colors hover:text-danger hs-lg:min-h-0 hs-touch:min-h-11"
                      onClick={() => unstar(entry, index)}
                    >
                      {l("取消收藏", "Remove")}
                    </button>
                  )}
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}
