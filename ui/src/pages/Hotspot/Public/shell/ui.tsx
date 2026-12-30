// Adapted from AIHOT open-source frontend components/ui/* (MIT).
import {
  useEffect,
  useRef,
  useState,
  type ReactNode,
  type RefObject,
  type SelectHTMLAttributes,
} from "react";
import { createPortal } from "react-dom";
import { Link, useLocation } from "react-router-dom";
import { AnimatePresence, motion, useDragControls, useMotionValue, useTransform } from "motion/react";
import { DURATION_QUICK, SPRING_GENTLE, SPRING_SOFT, useSpring } from "@/lib/motion";
import { useHotspotShell } from "./context";
import { preferredScrollBehavior, sheetDragElastic } from "../interaction";
import { IconCheck, IconChevronDown, IconChevronRight, IconClose } from "./icons";

/* ---------------- Page layouts (components/ui/Page.tsx) ---------------- */

export function ReadingLayout({ children, aside }: { children: ReactNode; aside?: ReactNode }) {
  return (
    <div className="mx-auto grid max-w-[var(--container-content)] gap-8 pb-14 pt-5 hs-lg:pt-0 hs-side:grid-cols-[minmax(0,1fr)_300px] hs-side:gap-10 hs-2xl:grid-cols-[minmax(0,1fr)_340px]">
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
    <div className="mx-auto grid max-w-[var(--container-content)] grid-cols-[minmax(0,1fr)] hs-side:grid-cols-[minmax(0,1fr)_240px] hs-side:gap-x-12 hs-2xl:grid-cols-[minmax(200px,1fr)_minmax(0,760px)_minmax(200px,1fr)] hs-2xl:gap-x-12">
      <aside className="hidden hs-2xl:block">
        <div
          ref={leftRail}
          data-scroll-top=""
          className={`scrollbar-thin sticky top-6 flex max-h-[calc(100vh-3rem)] max-w-[var(--container-reading)] flex-col space-y-8 overflow-y-auto ${leftOverscroll}`}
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
          className={`scrollbar-thin sticky top-6 ml-auto flex max-h-[calc(100vh-3rem)] max-w-[var(--container-reading)] flex-col space-y-8 overflow-y-auto ${rightOverscroll}`}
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
    <section className={`border-t border-line pt-4 ${column}`}>
      {title && <h2 className="text-ui-caption font-semibold text-foreground-subtle">{title}</h2>}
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
      <h2 className="text-ui-caption font-semibold text-foreground">{title}</h2>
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
  const tone = size === "md" ? "gap-1 text-ui-caption font-normal" : "gap-0.5 text-ui-caption font-semibold";
  return (
    <Link
      to={to}
      className={`inline-flex items-center whitespace-nowrap text-action transition-colors hover:text-action-hover ${tone} ${className}`}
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
      <div className="text-ui-lg font-semibold text-foreground">{title}</div>
      {children && <p className="mt-1.5 max-w-[var(--container-composer)] text-ui-caption leading-relaxed text-foreground-subtle">{children}</p>}
      {action && <div className="mt-4">{action}</div>}
    </div>
  );
}

/* ---------------- Controls (components/ui/Controls.tsx) ---------------- */

type Variant = "primary" | "secondary";
const VARIANTS: Record<Variant, string> = {
  primary: "bg-action text-white hover:bg-action-hover disabled:opacity-45",
  secondary:
    "border border-line-strong bg-card text-foreground hover:border-line-strong hover:text-foreground disabled:opacity-50",
};
type Size = "sm" | "md" | "lg";
const SIZES: Record<Size, string> = {
  sm: "h-11 px-3.5 text-ui-sm hs-lg:h-8 hs-touch:h-11",
  md: "h-11 px-4 text-ui-caption hs-lg:h-9 hs-touch:h-11",
  lg: "h-11 px-5 text-ui-base",
};

export function buttonClass(variant: Variant = "secondary", size: Size = "md"): string {
  return `inline-flex items-center justify-center gap-1.5 rounded-full font-normal hs-press ${SIZES[size]} ${VARIANTS[variant]}`;
}

export function Select({ className = "", children, ...rest }: SelectHTMLAttributes<HTMLSelectElement>) {
  return (
    <span className={`relative inline-flex ${className}`}>
      <select
        className="h-11 w-full cursor-pointer appearance-none rounded-full bg-fill-2 py-0 pl-3.5 pr-8 text-ui-lg text-foreground outline-none transition-colors hover:bg-fill focus:shadow-[var(--focus-ring)] hs-lg:h-8 hs-lg:text-ui-sm hs-touch:h-11"
        {...rest}
      >
        {children}
      </select>
      <IconChevronDown
        size={14}
        className="pointer-events-none absolute right-3 top-1/2 -translate-y-1/2 text-foreground-subtle"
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
      className={`inline-flex h-11 shrink-0 select-none items-center gap-1.5 whitespace-nowrap rounded-full pl-3 pr-3.5 text-ui-caption hs-press hs-lg:h-8 hs-touch:h-11 ${
        on
          ? "bg-action-soft text-action font-semibold"
          : "bg-fill-2 text-foreground-subtle hover:bg-fill hover:text-foreground"
      }`}
    >
      {on && <IconCheck size={13} strokeWidth={2.4} aria-hidden="true" />}
      {children}
    </button>
  );
}

/* ---------------- PillTabs (components/ui/Tabs.tsx) ---------------- */

function Thumb({ id }: { id: string }) {
  const spring = useSpring(SPRING_SOFT);
  return (
    <motion.span
      layoutId={id}
      transition={spring}
      aria-hidden="true"
      className="absolute inset-0 rounded-full bg-card shadow-sm border border-line/60"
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
  md: "h-11 px-4 text-ui-base hs-lg:h-8 hs-touch:h-11",
  sm: "h-11 px-3.5 text-ui-caption hs-lg:h-7 hs-touch:h-11",
  xs: "h-11 px-3 text-ui-sm hs-lg:h-7 hs-touch:h-11",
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
    if (to !== null) box.scrollTo({ left: to, behavior: opened ? "auto" : preferredScrollBehavior() });
  }, [active]);
  const { pathname, search } = useLocation();
  const here = `${pathname}${search}`;
  return (
    <div ref={row} className={`scrollbar-none max-w-full overflow-x-auto ${fill ? "w-full" : ""} ${className}`}>
      <Track
        data-pill-track=""
        aria-label={label}
        role={links ? undefined : "tablist"}
        className={`${fill ? "grid w-full" : "inline-flex w-max"} rounded-full bg-fill-2 p-1 hs-lg:p-[3px]`}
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
                  <span className={`num text-[0.86em] font-normal ${on ? "text-foreground-subtle" : "text-foreground-subtle"}`}>
                    {t.count}
                  </span>
                )}
              </span>
            </>
          );
          const cls = `relative inline-flex shrink-0 select-none items-center justify-center whitespace-nowrap rounded-full outline-offset-1 ${TAB_SIZES[size]} ${
            on ? "font-semibold text-foreground" : "font-normal text-foreground-subtle hover:text-foreground"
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
  selected: "bg-action-soft text-action",
  accent: "bg-action-soft text-action",
  amber: "bg-warning-soft text-warning",
  hot: "bg-danger-soft text-danger",
  ok: "bg-success-soft text-success-text",
  neutral: "bg-fill-2 text-foreground-subtle",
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
      className={`inline-flex h-[18px] shrink-0 items-center gap-1 rounded-full px-2 text-ui-xs font-normal leading-none ${TONES[tone]} ${className}`}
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

export function ScoreLabel({ score, compact = false }: { score: number | null; compact?: boolean }) {
  const { l } = useHotspotShell();
  if (score === null || score === undefined) return null;
  const value = Math.round(score);
  const high = value >= 85;
  return (
    <span
      aria-label={l(`AI 评分 ${value} 分`, `AI score: ${value} out of 100`)}
      className={`num inline-flex h-5 shrink-0 items-center rounded-full px-2 text-ui-xs tabular-nums ${
        high ? "bg-action-soft text-action font-semibold" : "bg-fill-2 text-foreground-subtle"
      }`}
    >
      {compact ? value : `AI ${value}`}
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
        className="shrink-0 rounded-full bg-surface-sunken object-cover"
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
      } text-action ${className}`}
    >
      <span className="h-[2px] w-6 rounded-full bg-action" aria-hidden="true" />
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
      className={`inline-flex shrink-0 items-center justify-center border border-line bg-action-soft font-semibold text-action ${className}`}
      style={{ width: size, height: size, borderRadius: radius, fontSize: Math.round(size * 0.4) }}
      aria-hidden="true"
    >
      {brand?.monogram ?? "?"}
    </span>
  );
}

/* ---------------- Sheet (motion: spring + interruptible exit + drag-to-dismiss) ---------------- */

function SheetPanel({
  onClose,
  title,
  children,
  centered,
}: {
  onClose: () => void;
  title?: ReactNode;
  children: ReactNode;
  centered: boolean;
}) {
  const spring = useSpring(SPRING_GENTLE);
  const controls = useDragControls();
  // 跟手：y 是原始位移值，不经弹簧滞后；松手才由 animate/退场收尾。
  const y = useMotionValue(0);
  const backdropOpacity = useTransform(y, [0, 500], [1, 0.2]);

  return (
    <motion.div
      className="hotspot-scope fixed inset-0 z-[80]"
      role="dialog"
      aria-modal="true"
      aria-label={typeof title === "string" ? title : undefined}
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      exit={{ opacity: 0 }}
      transition={DURATION_QUICK}
    >
      <motion.button
        type="button"
        aria-label="关闭"
        onClick={onClose}
        style={{ opacity: centered ? undefined : backdropOpacity }}
        className="sheet-backdrop absolute inset-0 h-full w-full cursor-default bg-black/25"
      />
      <motion.div
        drag={centered ? false : "y"}
        dragListener={false}
        dragControls={controls}
        dragConstraints={{ top: 0, bottom: 0 }}
        dragElastic={sheetDragElastic}
        onDragEnd={(_, info) => {
          if (info.offset.y > 110 || info.velocity.y > 650) onClose();
        }}
        style={centered ? undefined : { y }}
        initial={centered ? { opacity: 0, scale: 0.95, x: "-50%", y: "-48%" } : { y: "100%" }}
        animate={centered ? { opacity: 1, scale: 1, x: "-50%", y: "-50%" } : { y: 0 }}
        exit={centered ? { opacity: 0, scale: 0.96, x: "-50%", y: "-48%" } : { y: "100%" }}
        transition={spring}
        className={`absolute inset-x-0 bottom-0 max-h-[88dvh] overflow-y-auto rounded-t-2xl bg-card pb-[max(16px,env(safe-area-inset-bottom))] shadow-elevated ${
          centered
            ? "left-1/2 top-1/2 bottom-auto w-[min(480px,calc(100vw-32px))]"
            : "hs-sm:left-[max(16px,calc(50%-280px))] hs-sm:right-auto hs-sm:w-[min(560px,calc(100vw-32px))]"
        }`}
      >
        <div
          onPointerDown={(e) => controls.start(e)}
          className="cursor-grab touch-none pt-2 pb-1 active:cursor-grabbing"
        >
          <div className="mx-auto h-1.5 w-10 rounded-full bg-fill" aria-hidden="true" />
        </div>
        {title && (
          <div className="flex items-center justify-between px-5 pb-2 pt-1">
            <div className="text-ui-lg font-semibold text-foreground">{title}</div>
            <button
              type="button"
              onClick={onClose}
              aria-label="关闭"
              className="grid size-8 place-items-center rounded-full bg-fill-2 text-foreground-subtle transition-colors hover:bg-fill hover:text-foreground"
            >
              <IconClose size={15} />
            </button>
          </div>
        )}
        {children}
      </motion.div>
    </motion.div>
  );
}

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
  const lockedOverflow = useRef<string | null>(null);
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    document.addEventListener("keydown", onKey);
    if (lockedOverflow.current === null) {
      lockedOverflow.current = document.body.style.overflow;
      document.body.style.overflow = "hidden";
    }
    return () => {
      document.removeEventListener("keydown", onKey);
      // body 锁等退场完成再释放，快速重开不闪解锁。
    };
  }, [open, onClose]);

  const tree = (
    <AnimatePresence
      onExitComplete={() => {
        if (!open && lockedOverflow.current !== null) {
          document.body.style.overflow = lockedOverflow.current;
          lockedOverflow.current = null;
        }
      }}
    >
      {open && <SheetPanel onClose={onClose} title={title} centered={centered}>{children}</SheetPanel>}
    </AnimatePresence>
  );
  return typeof document === "undefined" ? tree : createPortal(tree, document.body);
}

let toastTimer: number | undefined;
export function showHotspotToast(message: string) {
  document.querySelector("[data-hotspot-toast]")?.remove();
  const el = document.createElement("div");
  el.dataset.hotspotToast = "";
  el.textContent = message;
  el.className =
    "hotspot-popover-material fixed bottom-[calc(88px+env(safe-area-inset-bottom))] left-1/2 z-[70] -translate-x-1/2 rounded-full px-4 py-2 text-ui-caption font-semibold text-foreground shadow-md";
  document.querySelector(".hotspot-scope")?.appendChild(el);
  window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => el.remove(), 2200);
}
