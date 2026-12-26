import { useEffect, useRef, useState, useSyncExternalStore, type FormEvent } from "react";
import { createPortal } from "react-dom";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { AnimatePresence, motion } from "motion/react";
import { DURATION_QUICK, SPRING_SOFT, useSpring } from "@/lib/motion";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { SearchSuggestions } from "@/services/hotspot/types";
import { useHotspotReadingStore } from "../readingStore";
import { useHotspotShell } from "./context";
import { IconArrowRight, IconClose, IconSearch, IconSparkles } from "./icons";

let open = false;
let initialQuery = "";
const listeners = new Set<() => void>();
const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => listeners.delete(l);
};
function setOpen(next: boolean) {
  open = next;
  for (const l of listeners) l();
}

export function openSearch(query = "") {
  initialQuery = query;
  setOpen(true);
}

export function SearchOverlay() {
  const shown = useSyncExternalStore(subscribe, () => open, () => false);
  const { l, to, localPath } = useHotspotShell();
  const navigate = useNavigate();
  const location = useLocation();
  const input = useRef<HTMLInputElement>(null);
  const [value, setValue] = useState("");
  const recent = useHotspotReadingStore((s) => s.recentSearches);
  const addRecentSearch = useHotspotReadingStore((s) => s.addRecentSearch);
  const clearRecentSearches = useHotspotReadingStore((s) => s.clearRecentSearches);
  const [more, setMore] = useState<SearchSuggestions | null>(null);
  const spring = useSpring(SPRING_SOFT);
  const [desktop, setDesktop] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function"
      ? window.matchMedia("(min-width: 700px)").matches
      : true
  );

  useEffect(() => {
    const mq = window.matchMedia("(min-width: 700px)");
    const update = () => setDesktop(mq.matches);
    update();
    mq.addEventListener("change", update);
    return () => mq.removeEventListener("change", update);
  }, []);

  // Global Spotlight shortcut: Cmd/Ctrl + K opens search from anywhere in the site.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        if (open) close();
        else openSearch("");
      } else if (e.key === "Escape" && open) {
        close();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  useEffect(() => {
    if (!shown) return;
    setValue(initialQuery);
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    const timer = window.setTimeout(() => {
      input.current?.focus();
      input.current?.select();
    }, 40);
    const ctrl = new AbortController();
    hotspotPublicApi
      .suggestions(ctrl.signal)
      .then(setMore)
      .catch(() => setMore(null));
    return () => {
      window.clearTimeout(timer);
      ctrl.abort();
      document.body.style.overflow = prevOverflow;
    };
  }, [shown]);

  useEffect(() => {
    if (open) close();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [location.pathname]);

  function close() {
    input.current?.blur();
    setOpen(false);
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    const q = value.trim();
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

  if (typeof document === "undefined") return null;
  return createPortal(
    <AnimatePresence>
      {shown && (
        <motion.div
          role="dialog"
          aria-modal="true"
          aria-label={l("搜索", "Search")}
          initial={{ opacity: 0 }}
          animate={{ opacity: 1 }}
          exit={{ opacity: 0 }}
          transition={DURATION_QUICK}
          className={desktop ? "fixed inset-0 z-[75] flex items-start justify-center px-4 pt-[14vh]" : "fixed inset-0 z-[75] flex flex-col bg-background-alt"}
        >
          <button
            type="button"
            aria-label={l("关闭搜索", "Close search")}
            onClick={close}
            className={desktop ? "absolute inset-0 cursor-default bg-black/25" : "hidden"}
          />
          <motion.div
            initial={desktop ? { opacity: 0, scale: 0.94, y: -16 } : { opacity: 0, y: 32 }}
            animate={desktop ? { opacity: 1, scale: 1, y: 0 } : { opacity: 1, y: 0 }}
            exit={desktop ? { opacity: 0, scale: 0.96, y: -10 } : { opacity: 0, y: 24 }}
            transition={spring}
            className={
              desktop
                ? "hotspot-popover-material relative z-10 flex max-h-[76vh] w-full max-w-[var(--container-composer)] flex-col overflow-hidden rounded-[22px] shadow-elevated"
                : "relative z-10 flex min-h-0 flex-1 flex-col"
            }
          >
            <form
              role="search"
              onSubmit={submit}
              className={`flex shrink-0 items-center gap-3 px-4 ${desktop ? "border-b border-line/60 py-3.5" : "pt-[max(12px,env(safe-area-inset-top))] pb-3"}`}
            >
              <div className="relative flex-1">
                <IconSearch size={19} className="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-foreground-subtle" />
                <input
                  ref={input}
                  name="q"
                  type="search"
                  value={value}
                  onChange={(e) => setValue(e.target.value)}
                  placeholder={l("搜索 AI 资讯、公司、主题…", "Search AI news, companies, topics…")}
                  maxLength={200}
                  autoComplete="off"
                  enterKeyHint="search"
                  className={`w-full rounded-full bg-fill-2 pl-10 pr-10 text-foreground outline-none transition-shadow focus:bg-card focus:shadow-[var(--focus-ring)] [&::-webkit-search-cancel-button]:hidden ${desktop ? "h-11 text-ui-lg" : "h-11 text-ui-base"}`}
                />
                {value && (
                  <button
                    type="button"
                    aria-label={l("清空", "Clear")}
                    onClick={() => {
                      setValue("");
                      input.current?.focus();
                    }}
                    className="absolute right-2 top-1/2 grid size-7 -translate-y-1/2 place-items-center rounded-full bg-fill text-foreground-subtle"
                  >
                    <IconClose size={13} />
                  </button>
                )}
              </div>
              <button
                type="button"
                onClick={close}
                className="hs-press shrink-0 rounded-full px-2 py-2 text-ui-base text-action"
              >
                {l("取消", "Cancel")}
              </button>
            </form>

            <div className={`min-h-0 flex-1 overflow-y-auto overscroll-contain px-4 pb-5 ${desktop ? "" : "pt-2 pb-[max(24px,env(safe-area-inset-bottom))]"}`}>
              {recent.length > 0 && (
                <section className="pt-3">
                  <div className="flex items-center justify-between px-1">
                    <h2 className="text-ui-xs font-semibold text-foreground-subtle">{l("最近搜索", "Recent searches")}</h2>
                    <button type="button" onClick={clearRecentSearches} className="py-1 text-ui-xs text-foreground-subtle hover:text-foreground">
                      {l("清除", "Clear")}
                    </button>
                  </div>
                  <div className="mt-2 flex flex-wrap gap-2">
                    {recent.map((q) => (
                      <Link
                        key={q}
                        to={`${to("/all")}?q=${encodeURIComponent(q)}`}
                        onClick={() => addRecentSearch(q)}
                        className="inline-flex h-8 items-center rounded-full bg-card px-3 text-ui-sm text-foreground-subtle transition-colors hover:bg-action-soft hover:text-action"
                      >
                        {q}
                      </Link>
                    ))}
                  </div>
                </section>
              )}

              {companies.length > 0 && (
                <section className="pt-5">
                  <h2 className="px-1 text-ui-xs font-semibold text-foreground-subtle">{l("热门主题", "Browse by topic")}</h2>
                  <div className="mt-2 flex flex-wrap gap-2">
                    {companies.map((topic) => (
                      <Link
                        key={topic.slug}
                        to={to(`/topics/${topic.slug}`)}
                        className="inline-flex h-8 items-center rounded-full bg-card px-3 text-ui-sm text-foreground-subtle transition-colors hover:bg-action-soft hover:text-action"
                      >
                        {topic.name}
                      </Link>
                    ))}
                  </div>
                </section>
              )}

              {(more?.hot.length ?? 0) > 0 && (
                <section className="pt-5">
                  <h2 className="px-1 text-ui-xs font-semibold text-foreground-subtle">{l("当前热点", "Trending now")}</h2>
                  <ol className="mt-1.5 space-y-0.5">
                    {more!.hot.slice(0, 6).map((h, i) => (
                      <li key={`${h.rank}-${h.to}`}>
                        <Link
                          to={h.to.startsWith("/hotspot") ? h.to : to(h.to)}
                          onClick={close}
                          className="group flex items-center gap-3 rounded-lg px-2 py-2 transition-colors hover:bg-fill-2"
                        >
                          <span className={`num w-5 text-center text-ui-caption font-semibold ${i === 0 ? "text-danger" : "text-foreground-subtle"}`}>
                            {h.rank}
                          </span>
                          <span className="min-w-0 flex-1 truncate text-ui-base text-foreground group-hover:text-action">{h.title}</span>
                          <IconArrowRight size={14} className="text-foreground-subtle opacity-0 transition-opacity group-hover:opacity-100" />
                        </Link>
                      </li>
                    ))}
                  </ol>
                </section>
              )}

              {recent.length === 0 && !more && (
                <div className="flex flex-col items-center gap-2 py-12 text-center text-foreground-subtle">
                  <IconSparkles size={22} className="text-action" />
                  <p className="text-ui-sm">{l("输入关键词，回车搜索全部动态", "Type a keyword and press Enter to search")}</p>
                </div>
              )}
            </div>
          </motion.div>
        </motion.div>
      )}
    </AnimatePresence>
  , document.body);
}
