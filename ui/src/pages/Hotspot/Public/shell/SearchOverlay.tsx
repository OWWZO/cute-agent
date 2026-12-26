// Adapted from AIHOT open-source frontend features/search/SearchOverlay.tsx (MIT).
// Phone search overlay: recent searches, topics to browse, what is hot now.
import { useEffect, useRef, useState, useSyncExternalStore, type FormEvent } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { SearchSuggestions } from "@/services/hotspot/types";
import { useHotspotReadingStore } from "../readingStore";
import { useHotspotShell } from "./context";
import { IconClose, IconSearch } from "./icons";

let open = false;
let field: HTMLInputElement | null = null;
const listeners = new Set<() => void>();
const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => {
    listeners.delete(l);
  };
};
function setOpen(next: boolean) {
  open = next;
  for (const l of listeners) l();
}

/** Opens the search over the page; call it from the tap itself so the keyboard comes up. */
export function openSearch(query = "") {
  if (field) {
    field.value = query;
    field.focus({ preventScroll: true });
  }
  setOpen(true);
}

const RANK_COLOR = ["text-rank-1", "text-rank-2", "text-rank-3"];

export function SearchOverlay() {
  const shown = useSyncExternalStore(subscribe, () => open, () => false);
  const { l, to, localPath } = useHotspotShell();
  const navigate = useNavigate();
  const location = useLocation();
  const input = useRef<HTMLInputElement>(null);
  const [hasText, setHasText] = useState(false);
  const recent = useHotspotReadingStore((s) => s.recentSearches);
  const addRecentSearch = useHotspotReadingStore((s) => s.addRecentSearch);
  const clearRecentSearches = useHotspotReadingStore((s) => s.clearRecentSearches);
  const [more, setMore] = useState<SearchSuggestions | null>(null);
  const [opened, setOpened] = useState(false);
  const openedAt = useRef(location.pathname);

  useEffect(() => {
    field = input.current;
    return () => {
      field = null;
      setOpen(false);
    };
  }, []);

  useEffect(() => {
    if (!shown) return;
    openedAt.current = location.pathname;
    setHasText(!!input.current?.value);
    setOpened(true);
    let active = true;
    const ctrl = new AbortController();
    hotspotPublicApi
      .suggestions(ctrl.signal)
      .then((value) => {
        if (active) setMore(value);
      })
      .catch(() => {
        if (active && !ctrl.signal.aborted) setMore(null);
      });
    const desktop = window.matchMedia("(min-width: 700px)");
    const onResize = () => {
      if (desktop.matches) close();
    };
    desktop.addEventListener("change", onResize);
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") close();
    };
    document.addEventListener("keydown", onKey);
    return () => {
      active = false;
      ctrl.abort();
      desktop.removeEventListener("change", onResize);
      document.removeEventListener("keydown", onKey);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [shown]);

  // Leaving for the results (or anywhere) closes the search.
  useEffect(() => {
    if (open && openedAt.current !== location.pathname) close();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [location.pathname]);

  function close() {
    input.current?.blur();
    setOpen(false);
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    const q = input.current?.value.trim() ?? "";
    if (!q) return;
    addRecentSearch(q);
    const here = new URLSearchParams(location.search);
    const keep = new URLSearchParams();
    if (localPath === "/" || localPath === "/all") {
      for (const k of ["channel", "category", "tag"]) {
        const v = here.get(k);
        if (v) keep.set(k, v);
      }
    }
    keep.set("q", q);
    close();
    navigate(`${to("/all")}?${keep.toString()}`);
  }

  const companies = (more?.topics ?? []).filter((t) => t.group === "company").slice(0, 6);
  const chip = "inline-flex h-11 max-w-full items-center rounded-full px-3.5 text-ui-body-sm transition-colors";
  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={l("搜索", "Search")}
      aria-hidden={!shown}
      className={`fixed inset-0 z-[75] flex flex-col bg-bg pl-[env(safe-area-inset-left)] pr-[env(safe-area-inset-right)] transition-[opacity,translate] hs-lg:hidden ${
        shown
          ? "translate-y-0 opacity-100 duration-(--dur-move)"
          : "pointer-events-none -translate-y-1 opacity-0 duration-(--dur-leave)"
      }`}
    >
      <form
        role="search"
        onSubmit={submit}
        className="flex h-14 shrink-0 items-center gap-1 pl-4 pr-1 pt-[env(safe-area-inset-top)]"
      >
        <label className="relative flex-1">
          <span className="sr-only">{l("搜索标题和摘要", "Search titles and summaries")}</span>
          <IconSearch
            size={18}
            className="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-ink-4"
          />
          <input
            ref={input}
            name="q"
            type="search"
            onInput={(e) => setHasText(!!e.currentTarget.value)}
            tabIndex={shown ? 0 : -1}
            placeholder={l("搜索标题、摘要…", "Search titles, summaries…")}
            maxLength={200}
            autoComplete="off"
            enterKeyHint="search"
            className="h-10 w-full rounded-full bg-surface pl-10 pr-9 text-ui-body-lg text-ink outline-none ring-1 ring-inset ring-line-strong transition-shadow placeholder:text-ink-4 focus:shadow-[0_0_0_3px_var(--accent-soft)] focus:ring-accent [&::-webkit-search-cancel-button]:hidden"
          />
          {hasText && (
            <button
              type="button"
              aria-label={l("清空", "Clear")}
              tabIndex={shown ? 0 : -1}
              onClick={() => {
                if (input.current) input.current.value = "";
                setHasText(false);
                input.current?.focus();
              }}
              className="absolute right-1 top-1/2 grid size-11 -translate-y-1/2 place-items-center rounded-full text-ink-4"
            >
              <IconClose size={15} />
            </button>
          )}
        </label>
        <button
          type="button"
          tabIndex={shown ? 0 : -1}
          onClick={close}
          className="hs-press h-11 shrink-0 px-3 text-ui-body-lg text-accent active:opacity-60"
        >
          {l("取消", "Cancel")}
        </button>
      </form>

      {opened && (
        <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-4 pb-[max(24px,env(safe-area-inset-bottom))]">
          {recent.length > 0 && (
            <section className="pt-3">
              <div className="flex items-center justify-between">
                <h2 className="text-ui-label font-semibold text-ink-3">{l("最近搜索", "Recent searches")}</h2>
                <button
                  type="button"
                  onClick={clearRecentSearches}
                  className="hs-press -mr-2 h-11 px-2 text-ui-label text-ink-4 active:text-ink-2"
                >
                  {l("清除", "Clear")}
                </button>
              </div>
              <div className="mt-1.5 flex flex-wrap gap-2">
                {recent.map((q) => (
                  <Link
                    key={q}
                    to={`${to("/all")}?q=${encodeURIComponent(q)}`}
                    onClick={() => addRecentSearch(q)}
                    className={`${chip} bg-surface text-ink-2 ring-1 ring-inset ring-line active:bg-bg-sunk`}
                  >
                    <span className="truncate">{q}</span>
                  </Link>
                ))}
              </div>
            </section>
          )}

          {companies.length > 0 && (
            <section className="anim-fade-in pt-6">
              <h2 className="text-ui-label font-semibold text-ink-3">{l("按主题找", "Browse by topic")}</h2>
              <div className="mt-2.5 flex flex-wrap gap-2">
                {companies.map((topic) => (
                  <Link
                    key={topic.slug}
                    to={to(`/topics/${topic.slug}`)}
                    className={`${chip} bg-well text-ink-2 ring-1 ring-inset ring-line-soft active:bg-bg-muted`}
                  >
                    <span className="truncate">{topic.name}</span>
                  </Link>
                ))}
                <Link to={to("/topics")} className={`${chip} gap-0.5 font-medium text-accent`}>
                  {l(`全部 ${more!.topics.length} 个主题`, `All ${more!.topics.length} topics`)}
                </Link>
              </div>
            </section>
          )}

          {(more?.hot.length ?? 0) > 0 && (
            <section className="anim-fade-in pt-6">
              <h2 className="text-ui-label font-semibold text-ink-3">{l("当前热点", "Trending now")}</h2>
              <ol className="mt-1 divide-y divide-line-soft">
                {more!.hot.map((h, i) => (
                  <li key={`${h.rank}-${h.to}`}>
                    <Link
                      to={h.to.startsWith("/hotspot") ? h.to : to(h.to)}
                      className="grid h-12 grid-cols-[18px_minmax(0,1fr)] items-center gap-x-3 active:opacity-60"
                    >
                      <span className={`num text-center text-ui-body font-black ${RANK_COLOR[i] ?? "text-rank-rest"}`}>
                        {h.rank}
                      </span>
                      <span className="truncate text-ui-body text-ink">{h.title}</span>
                    </Link>
                  </li>
                ))}
              </ol>
            </section>
          )}
        </div>
      )}
    </div>
  );
}
