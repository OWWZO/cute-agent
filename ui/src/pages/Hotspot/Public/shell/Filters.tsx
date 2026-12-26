// Adapted from AIHOT open-source frontend features/feed/Filters.tsx (MIT).
import { useEffect, useRef, useState, type FormEvent } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { CATEGORY_KEYS, categoryLabel } from "../components";
import { useHotspotReadingStore } from "../readingStore";
import { HotspotWordmark, useHotspotShell } from "./context";
import { IconCheck, IconClose, IconFilter, IconSearch } from "./icons";
import { BarButton, PhoneBar } from "./shell";
import { openSearch } from "./SearchOverlay";
import { PillTabs, Sheet } from "./ui";

export interface FeedFilter {
  category: string | null;
  channel: string;
  tag: string | null;
}

function patchParams(params: URLSearchParams, patch: Record<string, string | null>): string {
  const next = new URLSearchParams(params);
  for (const [k, v] of Object.entries(patch)) {
    if (v === null || v === "") next.delete(k);
    else next.set(k, v);
  }
  next.delete("page");
  const s = next.toString();
  return s ? `?${s}` : "";
}

export function filterKey(category: string | null, channel: string): string {
  return channel === "firstParty" ? "firstParty" : category ?? "all";
}

function useFilterOptions(base: string, noneLabel: string) {
  const [params] = useSearchParams();
  const { l, to, english } = useHotspotShell();
  const option = (key: string, label: string, patch: Record<string, string | null>) => ({
    key,
    label,
    to: `${to(base)}${patchParams(params, patch)}`,
  });
  return [
    option("all", noneLabel, { category: null, channel: null }),
    option("firstParty", l("一手", "First-party"), { category: null, channel: "firstParty" }),
    ...CATEGORY_KEYS.map((k) =>
      option(k, categoryLabel(k, english), { category: k, channel: null })
    ),
  ];
}

export function CategoryTabs({
  base,
  category,
  channel = "all",
  layoutId,
  className = "",
}: {
  base: string;
  category: string | null;
  channel?: string;
  layoutId: string;
  className?: string;
}) {
  const { l } = useHotspotShell();
  const items = useFilterOptions(base, l("全部", "All"));
  return (
    <PillTabs
      items={items}
      active={filterKey(category, channel)}
      layoutId={layoutId}
      label={l("筛选", "Filter")}
      className={className}
    />
  );
}

export function FeedBar({
  base,
  category,
  channel,
}: {
  base: "/" | "/all";
  category: string | null;
  channel: string;
}) {
  const [params] = useSearchParams();
  const { l, to } = useHotspotShell();
  const scope = (target: string) => ({
    to: `${to(target)}${patchParams(params, { q: null, tab: null })}`,
  });
  return (
    <PhoneBar
      leading={
        <Link
          to={to("/")}
          aria-label={l("AI热点 首页", "AI Hot home")}
          className="flex h-11 items-center pl-2.5 pr-2 text-ink"
        >
          <HotspotWordmark size={17} />
        </Link>
      }
      center={
        <PillTabs
          size="sm"
          layoutId="feed-scope"
          label={l("看精选或全部", "Top Picks or All")}
          active={base === "/" ? "featured" : "all"}
          items={[
            { key: "featured", label: l("精选", "Top Picks"), ...scope("/") },
            { key: "all", label: l("全部", "All"), ...scope("/all") },
          ]}
        />
      }
      actions={
        <>
          <FilterButton base={base} category={category} channel={channel} />
          <BarButton label={l("搜索", "Search")} onClick={() => openSearch("")}>
            <IconSearch size={21} />
          </BarButton>
        </>
      }
    />
  );
}

export function FilterButton({
  base,
  category,
  channel,
}: {
  base: string;
  category: string | null;
  channel: string;
}) {
  const { l } = useHotspotShell();
  const [sheet, setSheet] = useState(false);
  const filtered = filterKey(category, channel) !== "all";
  return (
    <>
      <BarButton
        label={filtered ? l("筛选（已选）", "Filter (on)") : l("筛选", "Filter")}
        on={filtered}
        onClick={() => setSheet(true)}
      >
        <IconFilter size={21} />
        {filtered && (
          <span
            aria-hidden="true"
            className="absolute right-[9px] top-[9px] size-[7px] rounded-full bg-accent ring-2 ring-bg"
          />
        )}
      </BarButton>
      <FilterSheet open={sheet} onClose={() => setSheet(false)} base={base} active={filterKey(category, channel)} />
    </>
  );
}

function FilterSheet({
  open,
  onClose,
  base,
  active,
}: {
  open: boolean;
  onClose: () => void;
  base: string;
  active: string;
}) {
  const { l } = useHotspotShell();
  const options = useFilterOptions(base, l("不限", "Any"));
  return (
    <Sheet open={open} onClose={onClose} title={l("筛选", "Filter")}>
      <ul className="mx-4 divide-y divide-line-soft">
        {options.map((o) => {
          const on = o.key === active;
          return (
            <li key={o.key}>
              <Link
                to={o.to}
                onClick={(e) => {
                  if (on) e.preventDefault();
                  onClose();
                }}
                aria-current={on ? "true" : undefined}
                className={`-mx-2 flex min-h-11 items-center justify-between rounded-tile px-2 py-2 text-ui-body ${
                  on ? "font-semibold text-accent" : "text-ink-2"
                }`}
              >
                {o.label}
                {on && <IconCheck size={17} strokeWidth={2.4} />}
              </Link>
            </li>
          );
        })}
      </ul>
    </Sheet>
  );
}

export function ActiveFilters({
  base,
  category,
  channel,
  tag,
}: {
  base: string;
  category: string | null;
  channel: string;
  tag: string | null;
}) {
  const [params] = useSearchParams();
  const { l, to, english } = useHotspotShell();
  const label =
    channel === "firstParty" ? l("一手", "First-party") : category ? categoryLabel(category, english) : null;
  if (!label && !tag) return null;
  const chip =
    "inline-flex min-h-11 max-w-full items-center gap-1 rounded-full bg-accent-soft pl-3 pr-2 text-ui-label font-medium text-accent transition-opacity active:opacity-60";
  return (
    <div className="flex flex-wrap gap-2 pb-3 pt-1 hs-lg:hidden">
      {label && (
        <Link
          to={`${to(base)}${patchParams(params, { category: null, channel: null })}`}
          aria-label={l(`取消筛选：${label}`, `Clear filter: ${label}`)}
          className={chip}
        >
          {l(`只看${label}`, `${label} only`)}
          <IconClose size={14} strokeWidth={2} />
        </Link>
      )}
      {tag && (
        <Link
          to={`${to(base)}${patchParams(params, { tag: null })}`}
          aria-label={l(`取消标签：${tag}`, `Clear tag: ${tag}`)}
          className={chip}
        >
          <span className="truncate">#{tag}</span>
          <IconClose size={14} strokeWidth={2} className="shrink-0" />
        </Link>
      )}
    </div>
  );
}

export function TagClear({ base, tag }: { base: string; tag: string }) {
  const [params] = useSearchParams();
  const { l, to } = useHotspotShell();
  return (
    <Link
      to={`${to(base)}${patchParams(params, { tag: null })}`}
      aria-label={l(`取消标签：${tag}`, `Clear tag: ${tag}`)}
      title={l("取消标签", "Clear tag")}
      className="hidden size-8 place-items-center rounded-full text-ink-4 transition-colors hover:bg-bg-sunk hover:text-ink hs-lg:grid hs-touch:size-11"
    >
      <IconClose size={16} />
    </Link>
  );
}

export function SearchField({
  defaultValue = "",
  keep = {},
}: {
  defaultValue?: string;
  keep?: Record<string, string | null>;
}) {
  const [value, setValue] = useState(defaultValue);
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const { l, to } = useHotspotShell();
  const addRecentSearch = useHotspotReadingStore((s) => s.addRecentSearch);
  const inputRef = useRef<HTMLInputElement>(null);
  useEffect(() => setValue(defaultValue), [defaultValue]);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      if (
        e.key === "/" &&
        !(target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement || target?.isContentEditable)
      ) {
        e.preventDefault();
        inputRef.current?.focus();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  function submit(e: FormEvent) {
    e.preventDefault();
    const q = value.trim();
    if (!q) {
      if (defaultValue) navigate(`${to("/all")}${patchParams(params, { q: null, tab: null })}`);
      return;
    }
    addRecentSearch(q);
    const next = new URLSearchParams();
    for (const [k, v] of Object.entries(keep)) if (v) next.set(k, v);
    next.set("q", q);
    navigate(`${to("/all")}?${next.toString()}`);
  }

  return (
    <form role="search" onSubmit={submit} className="group relative w-full shrink-0 hs-lg:w-60">
      <label htmlFor="hotspot-site-search" className="sr-only">
        {l("搜索标题和摘要", "Search titles and summaries")}
      </label>
      <IconSearch
        size={16}
        className="pointer-events-none absolute left-4 top-1/2 -translate-y-1/2 text-ink-4 transition-colors group-focus-within:text-ink-3"
      />
      <input
        ref={inputRef}
        id="hotspot-site-search"
        name="q"
        value={value}
        onChange={(e) => setValue(e.target.value)}
        placeholder={l("搜索标题、摘要…", "Search titles, summaries…")}
        maxLength={200}
        autoComplete="off"
        className="h-[42px] w-full rounded-full bg-well pl-10 pr-10 text-ui-body-lg text-ink outline-none ring-1 ring-inset ring-line-soft transition-[background-color,box-shadow] placeholder:text-ink-4 hover:ring-line-strong focus:bg-surface focus:shadow-[0_0_0_3px_var(--accent-soft)] focus:ring-accent hs-sm:text-ui-body-sm"
      />
      {value ? (
        <span className="absolute right-3 top-1/2 grid -translate-y-1/2">
          <button
            type="button"
            aria-label={l("清空", "Clear")}
            onClick={() => {
              setValue("");
              inputRef.current?.focus();
            }}
            className="relative grid size-6 place-items-center rounded-full text-ink-4 transition-colors before:absolute before:-inset-[10px] before:content-[''] hover:bg-bg-sunk hover:text-ink"
          >
            <IconClose size={13} />
          </button>
        </span>
      ) : (
        <kbd className="mono pointer-events-none absolute right-4 top-1/2 hidden -translate-y-1/2 rounded-mark border border-line-strong bg-surface px-1.5 text-ui-micro-8 leading-4 text-ink-4 hs-lg:block">
          /
        </kbd>
      )}
    </form>
  );
}

export function Pagination({
  page,
  pageCount,
  href,
}: {
  page: number;
  pageCount: number;
  href: (p: number) => string;
}) {
  const { l } = useHotspotShell();
  if (pageCount <= 1) return null;
  const pages = [
    ...new Set(
      [1, pageCount, page - 2, page - 1, page, page + 1, page + 2].filter((p) => p >= 1 && p <= pageCount)
    ),
  ].sort((a, b) => a - b);
  const btn =
    "inline-flex h-9 min-w-9 items-center justify-center rounded-full px-2.5 transition-colors hs-touch:h-11 hs-touch:min-w-11";
  return (
    <nav aria-label={l("分页", "Pages")} className="mt-6 flex flex-wrap items-center justify-center gap-3 hs-lg:gap-1">
      {page > 1 && (
        <Link
          to={href(page - 1)}
          className={`${btn} h-11 border border-line-strong bg-surface px-5 text-ui-body-sm text-ink-2 active:bg-bg-sunk hs-lg:h-9 hs-lg:px-3 hs-lg:text-ui-label hs-lg:text-ink-3 hs-lg:hover:border-ink-4 hs-lg:hover:text-ink hs-touch:h-11`}
        >
          {l("上一页", "Previous")}
        </Link>
      )}
      <span className="num px-1 text-ui-label text-ink-4 hs-lg:hidden">
        {page} / {pageCount}
      </span>
      {pages.map((p, i) => (
        <span key={p} className="hidden items-center gap-1 hs-lg:flex">
          {i > 0 && p - pages[i - 1] > 1 && <span className="px-0.5 text-ink-4">…</span>}
          <Link
            to={href(p)}
            aria-current={p === page ? "page" : undefined}
            className={`num ${btn} text-ui-label ${
              p === page ? "bg-ink font-semibold text-bg" : "text-ink-3 hover:bg-bg-sunk hover:text-ink"
            }`}
          >
            {p}
          </Link>
        </span>
      ))}
      {page < pageCount && (
        <Link
          to={href(page + 1)}
          className={`${btn} h-11 gap-0.5 border border-line-strong bg-surface px-5 text-ui-body-sm text-ink-2 active:bg-bg-sunk hs-lg:h-9 hs-lg:px-3 hs-lg:text-ui-label hs-lg:text-ink-3 hs-lg:hover:border-ink-4 hs-lg:hover:text-ink hs-touch:h-11`}
        >
          {l("下一页", "Next")}
        </Link>
      )}
    </nav>
  );
}
