// Adapted from AIHOT open-source frontend components/ui/* (MIT).
import {
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type ReactNode,
  type RefObject,
  type SelectHTMLAttributes,
} from "react";
import { Link, useLocation } from "react-router-dom";
import { useHotspotShell } from "./context";
import { IconCheck, IconChevronDown, IconChevronRight, IconClose } from "./icons";

/* ---------------- Page layouts (components/ui/Page.tsx) ---------------- */

export function ReadingLayout({ children, aside }: { children: ReactNode; aside?: ReactNode }) {
  return (
    <div className="mx-auto grid max-w-[var(--page-max-reading)] gap-8 pb-14 pt-5 hs-lg:pt-0 hs-side:grid-cols-[minmax(0,1fr)_300px] hs-side:gap-10 hs-2xl:grid-cols-[minmax(0,1fr)_340px]">
      <div className="min-w-0">{children}</div>
      {aside && (
        <aside className="min-w-0 space-y-4 hs-side:sticky hs-side:top-6 hs-side:self-start">{aside}</aside>
      )}
    </div>
  );
}

export function ArticleLayout({
  children,
  left,
  right,
}: {
  children: ReactNode;
  left?: ReactNode;
  right?: ReactNode;
}) {
  const [leftRail, leftOverscroll] = useContainedScroll<HTMLDivElement>();
  const [rightRail, rightOverscroll] = useContainedScroll<HTMLDivElement>();
  return (
    <div className="mx-auto grid max-w-[var(--page-max-reading)] grid-cols-[minmax(0,1fr)] hs-side:grid-cols-[minmax(0,1fr)_240px] hs-side:gap-x-12 hs-2xl:grid-cols-[minmax(200px,1fr)_minmax(0,760px)_minmax(200px,1fr)] hs-2xl:gap-x-12">
      <aside className="hidden hs-2xl:block">
        <div
          ref={leftRail}
          data-scroll-top=""
          className={`scrollbar-thin sticky top-6 flex max-h-[calc(100vh-3rem)] max-w-[260px] flex-col space-y-8 overflow-y-auto ${leftOverscroll}`}
        >
          {left}
        </div>
      </aside>
      <div className="min-w-0">
        <div className="mx-auto max-w-[760px]">{children}</div>
      </div>
      <aside className="hidden hs-side:block">
        <div
          ref={rightRail}
          data-scroll-top=""
          className={`scrollbar-thin sticky top-6 ml-auto flex max-h-[calc(100vh-3rem)] max-w-[260px] flex-col space-y-8 overflow-y-auto ${rightOverscroll}`}
        >
          {right}
        </div>
      </aside>
    </div>
  );
}

export function useContainedScroll<T extends HTMLElement>(): [RefObject<T | null>, string] {
  const ref = useRef<T>(null);
  const [scrolls, setScrolls] = useState(false);
  useEffect(() => {
    const box = ref.current;
    if (!box) return;
    const resize = new ResizeObserver(() => setScrolls(box.scrollHeight > box.clientHeight));
    resize.observe(box);
    for (const child of box.children) resize.observe(child);
    return () => resize.disconnect();
  }, []);
  return [ref, scrolls ? "overscroll-y-contain" : ""];
}

export function RailSection({
  title,
  shrink = false,
  children,
}: {
  title?: ReactNode;
  shrink?: boolean;
  children: ReactNode;
}) {
  const column = shrink ? "flex min-h-0 flex-col" : "";
  return (
    <section className={`border-t border-line pt-3.5 ${column}`}>
      {title && <h2 className="text-ui-caption font-semibold text-ink-3">{title}</h2>}
      <div className={`${title ? "mt-2.5" : ""} ${column}`}>{children}</div>
    </section>
  );
}

export function AsideCard({
  title,
  children,
  className = "",
}: {
  title: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={`hs-card p-5 ${className}`}>
      <h2 className="text-ui-label font-semibold text-ink">{title}</h2>
      <div className="mt-3">{children}</div>
    </section>
  );
}

export function MoreLink({
  to,
  children,
  size = "sm",
  className = "",
}: {
  to: string;
  children: ReactNode;
  size?: "sm" | "md";
  className?: string;
}) {
  const tone = size === "md" ? "gap-1 text-ui-label font-medium" : "gap-0.5 text-ui-caption font-semibold";
  return (
    <Link
      to={to}
      className={`inline-flex items-center whitespace-nowrap text-accent transition-colors hover:text-accent-ink ${tone} ${className}`}
    >
      {children}
      <IconChevronRight size={size === "md" ? 14 : 13} />
    </Link>
  );
}

export function EmptyState({
  title,
  children,
  action,
}: {
  title: ReactNode;
  children?: ReactNode;
  action?: ReactNode;
}) {
  return (
    <div className="flex flex-col items-center px-6 py-14 text-center">
      <div className="text-ui-body font-semibold text-ink-2">{title}</div>
      {children && <p className="mt-1.5 max-w-sm text-ui-label leading-relaxed text-ink-4">{children}</p>}
      {action && <div className="mt-4">{action}</div>}
    </div>
  );
}

/* ---------------- Controls (components/ui/Controls.tsx) ---------------- */

type Variant = "primary" | "secondary";
const VARIANTS: Record<Variant, string> = {
  primary: "bg-accent text-accent-contrast hover:bg-accent-ink disabled:opacity-45",
  secondary:
    "border border-line-strong bg-surface text-ink-2 hover:border-ink-4 hover:text-ink disabled:opacity-50",
};
type Size = "sm" | "md" | "lg";
const SIZES: Record<Size, string> = {
  sm: "h-11 px-3.5 text-ui-caption-lg hs-lg:h-8 hs-touch:h-11",
  md: "h-11 px-4 text-ui-label-lg hs-lg:h-9 hs-touch:h-11",
  lg: "h-11 px-5 text-ui-body-sm-plus",
};

export function buttonClass(variant: Variant = "secondary", size: Size = "md"): string {
  return `inline-flex items-center justify-center gap-1.5 rounded-full font-medium hs-press ${SIZES[size]} ${VARIANTS[variant]}`;
}

export function Select({ className = "", children, ...rest }: SelectHTMLAttributes<HTMLSelectElement>) {
  return (
    <span className={`relative inline-flex ${className}`}>
      <select
        className="h-11 w-full cursor-pointer appearance-none rounded-full border border-line-strong bg-surface py-0 pl-3.5 pr-8 text-ui-body-lg text-ink-2 outline-none transition-colors hover:border-ink-4 focus:border-accent hs-lg:h-8 hs-lg:text-ui-caption-lg hs-touch:h-11"
        {...rest}
      >
        {children}
      </select>
      <IconChevronDown
        size={14}
        className="pointer-events-none absolute right-3 top-1/2 -translate-y-1/2 text-ink-4"
      />
    </span>
  );
}

export function ToggleChip({
  on,
  onToggle,
  children,
}: {
  on: boolean;
  onToggle: () => void;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      aria-pressed={on}
      onClick={onToggle}
      className={`inline-flex h-11 shrink-0 select-none items-center gap-1.5 whitespace-nowrap rounded-full border pl-2 pr-3.5 text-ui-label font-medium hs-press hs-lg:h-8 hs-touch:h-11 ${
        on
          ? "border-accent/35 bg-accent-soft text-accent"
          : "border-line-strong bg-surface text-ink-2 hover:border-ink-4 hover:text-ink"
      }`}
    >
      <span
        aria-hidden="true"
        className={`inline-flex size-4 items-center justify-center rounded-full border transition-colors ${
          on ? "border-accent bg-accent text-accent-contrast" : "border-line-strong"
        }`}
      >
        {on && <IconCheck size={11} strokeWidth={3} className="anim-swap-in" />}
      </span>
      {children}
    </button>
  );
}

/* ---------------- PillTabs (components/ui/Tabs.tsx) ---------------- */

const thumbs = new Map<string, { left: number; width: number; at: number }>();

function placeOf(el: HTMLElement) {
  const thumb = el.getBoundingClientRect();
  const track = el.closest("[data-pill-track]")?.getBoundingClientRect();
  return { left: thumb.left - (track?.left ?? 0), width: thumb.width, at: Date.now() };
}

function Thumb({ id }: { id: string }) {
  const ref = useRef<HTMLSpanElement>(null);
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const now = placeOf(el);
    const prev = thumbs.get(id);
    if (
      prev &&
      now.at - prev.at < 1000 &&
      (Math.abs(prev.left - now.left) > 0.5 || Math.abs(prev.width - now.width) > 0.5) &&
      el.animate &&
      !window.matchMedia("(prefers-reduced-motion: reduce)").matches
    ) {
      el.animate(
        [
          { transform: `translateX(${prev.left - now.left}px)`, width: `${prev.width}px` },
          { transform: "translateX(0)", width: `${now.width}px` },
        ],
        { duration: 240, easing: "cubic-bezier(0.25, 1, 0.5, 1)" }
      );
    }
    return () => {
      thumbs.set(id, placeOf(el));
    };
  }, [id]);
  return (
    <span
      ref={ref}
      className="absolute inset-0 rounded-full bg-surface shadow-thumb ring-1 ring-line hs-dark:bg-raised"
    />
  );
}

export interface TabItem {
  key: string;
  label: ReactNode;
  to?: string;
  replace?: boolean;
  count?: number | null;
}

const TAB_SIZES = {
  md: "h-11 px-4 text-ui-body-sm hs-lg:h-9 hs-touch:h-11",
  sm: "h-11 px-3.5 text-ui-label hs-lg:h-8 hs-touch:h-11",
  xs: "h-11 px-3 text-ui-caption-lg hs-lg:h-7 hs-touch:h-11",
} as const;

export function PillTabs({
  items,
  active,
  onSelect,
  layoutId,
  size = "md",
  label,
  fill = false,
  className = "",
}: {
  items: TabItem[];
  active: string;
  onSelect?: (key: string) => void;
  layoutId: string;
  size?: keyof typeof TAB_SIZES;
  label?: string;
  fill?: boolean;
  className?: string;
}) {
  const links = items.some((t) => t.to);
  const Track = links ? "nav" : "div";
  const row = useRef<HTMLDivElement>(null);
  const first = useRef(true);
  useEffect(() => {
    const box = row.current;
    const tab = box?.querySelector<HTMLElement>('[aria-current="page"], [aria-selected="true"]');
    const opened = first.current;
    first.current = false;
    if (!box || !tab || box.scrollWidth <= box.clientWidth) return;
    const edge = 16;
    const at = tab.getBoundingClientRect().left - box.getBoundingClientRect().left + box.scrollLeft;
    const left = at - edge;
    const right = at + tab.offsetWidth + edge - box.clientWidth;
    const to = box.scrollLeft > left ? left : box.scrollLeft < right ? right : null;
    if (to !== null) box.scrollTo({ left: to, behavior: opened ? "auto" : "smooth" });
  }, [active]);
  const { pathname, search } = useLocation();
  const here = `${pathname}${search}`;
  return (
    <div ref={row} className={`scrollbar-none max-w-full overflow-x-auto ${fill ? "w-full" : ""} ${className}`}>
      <Track
        data-pill-track=""
        aria-label={label}
        role={links ? undefined : "tablist"}
        className={`${fill ? "grid w-full" : "inline-flex w-max"} gap-0.5 rounded-full bg-well p-0.5 ring-1 ring-inset ring-line-soft hs-lg:p-[3px]`}
        style={fill ? { gridTemplateColumns: `repeat(${items.length}, minmax(0, 1fr))` } : undefined}
      >
        {items.map((t) => {
          const on = t.key === active;
          const inner = (
            <>
              {on && <Thumb id={layoutId} />}
              <span className="relative inline-flex items-center gap-1">
                {t.label}
                {t.count !== undefined && t.count !== null && (
                  <span className={`num text-[0.86em] font-normal ${on ? "text-ink-3" : "text-ink-4"}`}>
                    {t.count}
                  </span>
                )}
              </span>
            </>
          );
          const cls = `relative inline-flex shrink-0 select-none items-center justify-center whitespace-nowrap rounded-full font-medium outline-offset-1 hs-press ${TAB_SIZES[size]} ${
            on ? "text-ink" : "text-ink-3 hover:text-ink"
          }`;
          return t.to ? (
            <Link
              key={t.key}
              to={t.to}
              replace={t.replace}
              aria-current={on ? "page" : undefined}
              onClick={on && t.to === here ? (e) => e.preventDefault() : undefined}
              className={cls}
            >
              {inner}
            </Link>
          ) : (
            <button
              key={t.key}
              type="button"
              role="tab"
              aria-selected={on}
              onClick={() => onSelect?.(t.key)}
              className={cls}
            >
              {inner}
            </button>
          );
        })}
      </Track>
    </div>
  );
}

/* ---------------- Badge / Score / Avatar / Kicker / BrandMark ---------------- */

type Tone = "selected" | "accent" | "amber" | "hot" | "ok" | "neutral";
const TONES: Record<Tone, string> = {
  selected: "bg-amber-soft text-amber-ink",
  accent: "bg-accent-soft text-accent",
  amber: "bg-amber-soft text-amber-ink",
  hot: "bg-hot-soft text-hot",
  ok: "bg-ok-soft text-ok",
  neutral: "bg-bg-sunk text-ink-3 border border-line-soft",
};

export function Badge({
  tone = "neutral",
  dot = false,
  children,
  className = "",
  title,
}: {
  tone?: Tone;
  dot?: boolean;
  children: ReactNode;
  className?: string;
  title?: string;
}) {
  return (
    <span
      title={title}
      className={`inline-flex h-[18px] shrink-0 items-center gap-1 rounded-full px-2 text-ui-caption-sm font-medium leading-none ${TONES[tone]} ${className}`}
    >
      {dot && <span className="size-[5px] rounded-full bg-current" aria-hidden="true" />}
      {children}
    </span>
  );
}

export function SelectedBadge() {
  const { l } = useHotspotShell();
  return (
    <Badge tone="selected" dot>
      {l("精选", "Top Pick")}
    </Badge>
  );
}

export function SameEventBadge() {
  const { l } = useHotspotShell();
  return (
    <Badge title={l("这件事已有另一篇入选精选", "Another report on this story is already in Top Picks")}>
      {l("同事件", "Same story")}
    </Badge>
  );
}

const SCORE_TIERS = [
  { min: 85, className: "bg-hot/10 text-hot ring-hot/25" },
  { min: 70, className: "bg-accent-soft text-accent ring-accent/20" },
  { min: 0, className: "text-ink-4 ring-line-soft" },
];

export function ScoreLabel({ score, compact = false }: { score: number | null; compact?: boolean }) {
  const { l } = useHotspotShell();
  if (score === null || score === undefined) return null;
  const value = Math.round(score);
  const tier = SCORE_TIERS.find((level) => value >= level.min)!;
  return (
    <span
      title={l(`AI 评分 ${value}/100`, `AI score ${value}/100`)}
      aria-label={l(`AI 评分 ${value} 分`, `AI score: ${value} out of 100`)}
      className={`inline-flex h-[20px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full px-2 ring-1 ring-inset ${tier.className}`}
    >
      {!compact && (
        <>
          <span className="-translate-y-px text-ui-caption-sm font-medium leading-none opacity-80">
            {l("AI 评分", "AI score")}
          </span>
          <span className="h-2.5 w-px bg-current opacity-25" aria-hidden="true" />
        </>
      )}
      <span className="mono translate-y-[0.5px] text-ui-caption-lg font-bold leading-none tabular-nums">
        {value}
      </span>
    </span>
  );
}

export function sourceInitial(name: string): string {
  const trimmed = name.trim();
  return trimmed ? [...trimmed][0].toUpperCase() : "?";
}

export function SourceAvatar({
  id,
  name,
  iconUrl,
  size = 18,
}: {
  id?: string | null;
  name: string;
  iconUrl?: string | null;
  size?: number;
}) {
  const [failed, setFailed] = useState(false);
  if (iconUrl && !failed) {
    return (
      <img
        src={iconUrl}
        decoding="async"
        alt=""
        width={size}
        height={size}
        loading="lazy"
        onError={() => setFailed(true)}
        className="shrink-0 rounded-full bg-bg-sunk object-cover"
        style={{ width: size, height: size }}
      />
    );
  }
  let h = 0;
  for (const ch of id || name) h = (h * 31 + ch.charCodeAt(0)) % 360;
  return (
    <span
      aria-hidden="true"
      className="inline-flex shrink-0 items-center justify-center rounded-full font-semibold text-white"
      style={{
        width: size,
        height: size,
        fontSize: Math.max(9, Math.round(size * 0.5)),
        background: `oklch(0.6 0.07 ${h})`,
      }}
    >
      {sourceInitial(name)}
    </span>
  );
}

export function Kicker({ children, className = "" }: { children: ReactNode; className?: string }) {
  const { english } = useHotspotShell();
  return (
    <div
      className={`flex items-center gap-2.5 text-ui-caption font-semibold ${
        english ? "uppercase tracking-[0.08em]" : "tracking-[0.3em]"
      } text-accent ${className}`}
    >
      <span className="h-[2px] w-6 rounded-full bg-accent" aria-hidden="true" />
      {children}
    </div>
  );
}

export interface BrandInfo {
  src: string | null;
  monogram: string;
  raster: boolean;
  fill?: boolean;
}

export function BrandMark({
  brand,
  size = 28,
  className = "",
}: {
  brand: BrandInfo | null;
  size?: number;
  className?: string;
}) {
  const radius = Math.round(size * 0.27);
  if (brand?.src) {
    const fit = brand.fill ? "h-full w-full" : "h-[64%] w-[64%]";
    return (
      <span
        className={`inline-flex shrink-0 items-center justify-center overflow-hidden border border-line bg-white ${className}`}
        style={{ width: size, height: size, borderRadius: radius }}
        aria-hidden="true"
      >
        <img
          src={brand.src}
          alt=""
          width={size}
          height={size}
          loading="lazy"
          decoding="async"
          className={`object-contain ${fit}`}
        />
      </span>
    );
  }
  return (
    <span
      className={`inline-flex shrink-0 items-center justify-center border border-line bg-accent-soft font-semibold text-accent ${className}`}
      style={{ width: size, height: size, borderRadius: radius, fontSize: Math.round(size * 0.4) }}
      aria-hidden="true"
    >
      {brand?.monogram ?? "?"}
    </span>
  );
}

/* ---------------- Sheet / Toast (simplified Presence) ---------------- */

export function Sheet({
  open,
  onClose,
  title,
  children,
  centered = false,
}: {
  open: boolean;
  onClose: () => void;
  title?: ReactNode;
  children: ReactNode;
  centered?: boolean;
}) {
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    document.addEventListener("keydown", onKey);
    const prev = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.style.overflow = prev;
    };
  }, [open, onClose]);
  if (!open) return null;
  return (
    <div className="fx-sheet fixed inset-0 z-[60]" role="dialog" aria-modal="true" aria-label={typeof title === "string" ? title : undefined}>
      <button
        type="button"
        aria-label="关闭"
        onClick={onClose}
        className="sheet-backdrop absolute inset-0 h-full w-full cursor-default bg-black/40"
      />
      <div
        className={`sheet-panel absolute inset-x-0 bottom-0 max-h-[88dvh] overflow-y-auto rounded-t-sheet bg-surface pb-[max(16px,env(safe-area-inset-bottom))] shadow-pop ${
          centered
            ? "sheet-centered hs-sm:inset-x-auto hs-sm:left-1/2 hs-sm:top-1/2 hs-sm:bottom-auto hs-sm:w-[min(480px,calc(100vw-32px))] hs-sm:-translate-x-1/2 hs-sm:-translate-y-1/2 hs-sm:rounded-sheet"
            : "hs-sm:left-1/2 hs-sm:right-auto hs-sm:w-[min(560px,calc(100vw-32px))] hs-sm:-translate-x-1/2 hs-sm:rounded-t-sheet"
        }`}
      >
        <div className="mx-auto mt-2 h-1 w-9 rounded-full bg-line-strong hs-sm:hidden" aria-hidden="true" />
        {title && (
          <div className="flex items-center justify-between px-5 pb-1 pt-3">
            <div className="text-ui-body font-semibold text-ink">{title}</div>
            <button
              type="button"
              onClick={onClose}
              aria-label="关闭"
              className="grid size-9 place-items-center rounded-full text-ink-3 transition-colors hover:bg-bg-sunk hover:text-ink"
            >
              <IconClose size={17} />
            </button>
          </div>
        )}
        {children}
      </div>
    </div>
  );
}

let toastTimer: number | undefined;
export function showHotspotToast(message: string) {
  document.querySelector("[data-hotspot-toast]")?.remove();
  const el = document.createElement("div");
  el.dataset.hotspotToast = "";
  el.textContent = message;
  el.className =
    "fx-float fixed bottom-[calc(80px+env(safe-area-inset-bottom))] left-1/2 z-[70] -translate-x-1/2 rounded-full bg-ink px-4 py-2 text-ui-label font-medium text-bg shadow-pop";
  document.querySelector(".hotspot-scope")?.appendChild(el);
  window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => el.remove(), 2200);
}
