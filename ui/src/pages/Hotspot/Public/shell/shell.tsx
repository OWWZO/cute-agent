// Adapted from AIHOT open-source frontend components/shell/* (MIT):
// Sidebar (180px) / Rail (64px, 700-940px) / TabBar + PhoneBar (<700px) / MoreMenu.
import {
  useEffect,
  useRef,
  useState,
  type ButtonHTMLAttributes,
  type ReactNode,
} from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { useHotspotReadingStore, type HotspotFont, type HotspotTheme } from "../readingStore";
import { HotspotRingMark, HotspotWordmark, useHotspotShell } from "./context";
import {
  IconBolt,
  IconBookmark,
  IconChevronLeft,
  IconDoc,
  IconFlame,
  IconGithub,
  IconGrid,
  IconHeart,
  IconList,
  IconMessage,
  IconMonitor,
  IconMoon,
  IconPlug,
  IconSparkles,
  IconSun,
  IconUser,
} from "./icons";

type IconFn = (p: { size?: number }) => ReactNode;

interface NavItem {
  to: string;
  zh: string;
  en: string;
  icon: IconFn;
  end?: boolean;
  covers?: string[];
}

const SECTIONS: Array<{ key: string; title?: [string, string]; items: NavItem[] }> = [
  {
    key: "content",
    title: ["内容", "News"],
    items: [
      { to: "/", zh: "精选", en: "Top Picks", icon: IconBolt, end: true },
      { to: "/all", zh: "全部动态", en: "All AI News", icon: IconList },
      { to: "/hot", zh: "热点榜", en: "Trending", icon: IconFlame },
      { to: "/daily", zh: "日报", en: "Daily", icon: IconDoc, covers: ["/weekly", "/monthly"] },
      { to: "/topics", zh: "主题", en: "Topics", icon: IconGrid },
      { to: "/starred", zh: "收藏", en: "Saved", icon: IconBookmark },
    ],
  },
  {
    key: "more",
    items: [
      { to: "/agent", zh: "Agent 接入", en: "For Agents", icon: IconPlug },
      { to: "/about", zh: "关于", en: "About", icon: IconHeart },
      { to: "/changelog", zh: "更新日志", en: "Changelog", icon: IconSparkles },
      { to: "/feedback", zh: "反馈", en: "Feedback", icon: IconMessage },
    ],
  },
];

const TABS: Array<{ key: string; to: string; zh: string; en: string; icon: IconFn; covers?: string[] }> = [
  { key: "featured", to: "/", zh: "精选", en: "Top Picks", icon: IconBolt },
  { key: "hot", to: "/hot", zh: "热点", en: "Trending", icon: IconFlame },
  { key: "daily", to: "/daily", zh: "日报", en: "Daily", icon: IconDoc, covers: ["/weekly", "/monthly"] },
  { key: "me", to: "/more", zh: "我的", en: "Me", icon: IconUser },
];

const RAIL: typeof TABS = [
  TABS[0],
  { key: "all", to: "/all", zh: "全部", en: "All", icon: IconList },
  ...TABS.slice(1),
];

function isActive(item: Pick<NavItem, "to" | "end" | "covers">, localPath: string): boolean {
  if (item.end) return localPath === item.to;
  return [item.to, ...(item.covers ?? [])].some(
    (to) => localPath === to || localPath.startsWith(`${to}/`)
  );
}

/** Which phone tab a page sits under (AIHOT screens.ts equivalent, path-derived). */
export function tabForPath(localPath: string): string {
  if (localPath === "/" || localPath === "/all" || localPath.startsWith("/items")) return "featured";
  if (localPath.startsWith("/hot") || localPath.startsWith("/stories") || localPath.startsWith("/story"))
    return "hot";
  if (/^\/(daily|weekly|monthly)/.test(localPath)) return "daily";
  return "me";
}

function SideLink({ item, active }: { item: NavItem; active: boolean }) {
  const { l, to } = useHotspotShell();
  const Icon = item.icon;
  return (
    <Link
      to={to(item.to)}
      aria-current={active ? "page" : undefined}
      className={`flex h-10 items-center gap-2.5 rounded-control px-2.5 text-ui-body-sm transition-colors hs-touch:h-11 ${
        active
          ? "bg-accent/10 font-semibold text-ink hs-dark:bg-accent-soft"
          : "font-medium text-ink-3 hover:bg-bg-sunk hover:text-ink"
      }`}
    >
      <span className={`flex w-[22px] shrink-0 justify-center ${active ? "text-accent" : ""}`}>
        <Icon size={17} />
      </span>
      <span className="min-w-0 truncate">{l(item.zh, item.en)}</span>
    </Link>
  );
}

function Rail() {
  const { l, to, localPath } = useHotspotShell();
  return (
    <aside className="scrollbar-thin sticky top-0 z-30 hidden h-dvh w-16 shrink-0 flex-col items-center border-r border-line bg-sidebar px-1.5 pb-[max(14px,env(safe-area-inset-bottom))] pt-5 hs-lg:flex hs-wide:hidden hs-short:overflow-y-auto hs-short:pt-3">
      <Link
        to={to("/")}
        className="mb-3 flex size-11 shrink-0 items-center justify-center text-accent hs-short:mb-1"
        aria-label={l("AI热点 首页", "AI Hot home")}
      >
        <HotspotRingMark className="size-7" />
      </Link>
      <nav className="flex w-full flex-col gap-1" aria-label={l("主导航", "Main")}>
        {RAIL.map((tab) => {
          const on =
            tab.key === "me"
              ? localPath === tab.to || tabForPath(localPath) === "me"
              : isActive({ to: tab.to, end: tab.to === "/", covers: tab.covers }, localPath);
          const Icon = tab.icon;
          return (
            <Link
              key={tab.key}
              to={to(tab.to)}
              aria-current={on ? "page" : undefined}
              className={`relative flex h-14 shrink-0 flex-col items-center justify-center gap-[3px] rounded-control text-ui-caption-sm transition-colors hs-short:h-12 ${
                on
                  ? "bg-accent/10 font-semibold text-ink hs-dark:bg-accent-soft"
                  : "font-medium text-ink-3 hover:bg-bg-sunk hover:text-ink"
              }`}
            >
              <span className={on ? "text-accent" : ""}>
                <Icon size={20} />
              </span>
              <span className="max-w-full truncate">{l(tab.zh, tab.en)}</span>
            </Link>
          );
        })}
      </nav>
    </aside>
  );
}

export function Sidebar() {
  const { l, to, localPath } = useHotspotShell();
  const footRef = useRef<HTMLDivElement>(null);
  return (
    <>
      <Rail />
      <aside className="scrollbar-thin sticky top-0 hidden h-dvh w-[180px] shrink-0 flex-col border-r border-line bg-sidebar px-3 pb-[max(14px,env(safe-area-inset-bottom))] pt-6 hs-wide:flex hs-short:overflow-y-auto">
        <Link
          to={to("/")}
          className="mb-4 flex h-[50px] shrink-0 items-center px-1 text-ink"
          aria-label={l("AI热点 首页", "AI Hot home")}
        >
          <HotspotWordmark size={26} />
        </Link>
        <nav
          className="scrollbar-thin -mx-1 flex-1 overflow-y-auto px-1 hs-short:flex-none hs-short:overflow-visible"
          aria-label={l("主导航", "Main")}
        >
          {SECTIONS.map((section) => {
            const lit = section.items
              .filter((item) => isActive(item, localPath))
              .sort((a, b) => b.to.length - a.to.length)[0];
            return (
              <div key={section.key}>
                {section.title ? (
                  <div className="px-2.5 pb-1 pt-3.5 text-ui-caption-sm text-ink-4">
                    {l(section.title[0], section.title[1])}
                  </div>
                ) : (
                  <div className="mx-2.5 mb-2 mt-3.5 border-t border-line" />
                )}
                <div className="flex flex-col gap-1">
                  {section.items.map((item) => (
                    <SideLink key={item.to} item={item} active={item.to === lit?.to} />
                  ))}
                </div>
              </div>
            );
          })}
        </nav>
        <div className="mt-2 space-y-2.5 px-1 pt-1">
          <div ref={footRef} className="mx-1 flex items-center gap-2">
            <a
              href="https://github.com/OWWZO"
              target="_blank"
              rel="noopener noreferrer"
              aria-label={l("GitHub 开源", "Open source on GitHub")}
              title={l("GitHub 开源", "Open source on GitHub")}
              className="flex size-[34px] shrink-0 items-center justify-center rounded-full border border-line text-ink-3 transition-colors hover:bg-bg-sunk hover:text-ink hs-touch:size-11"
            >
              <IconGithub size={15} />
            </a>
            <MoreMenu anchor={() => footRef.current} />
          </div>
          <div className="-mx-1 flex flex-col items-center gap-1.5">
            <span className="whitespace-nowrap text-ui-micro-6 leading-[1.3] text-ink-4">
              {l("由 cute-agent 驱动", "Powered by cute-agent")}
            </span>
          </div>
        </div>
      </aside>
    </>
  );
}

export function TabBar() {
  const { l, to, localPath } = useHotspotShell();
  const active = tabForPath(localPath);
  // Article pages bring their own reader toolbar instead of the tab bar.
  if (localPath.startsWith("/items/")) return null;
  return (
    <nav
      aria-label={l("底部导航", "Tabs")}
      className="fixed inset-x-0 bottom-0 z-40 bg-surface/90 pb-[env(safe-area-inset-bottom)] pl-[env(safe-area-inset-left)] pr-[env(safe-area-inset-right)] shadow-[0_-1px_0_var(--line)] backdrop-blur-xl backdrop-saturate-150 hs-lg:hidden"
    >
      <div
        className="mx-auto grid h-[50px] max-w-[640px]"
        style={{ gridTemplateColumns: `repeat(${TABS.length}, minmax(0, 1fr))` }}
      >
        {TABS.map((tab) => {
          const on = tab.key === active;
          const Icon = tab.icon;
          return (
            <Link
              key={tab.key}
              to={to(tab.to)}
              aria-current={on ? "page" : undefined}
              onClick={(event) => {
                if (!on || localPath !== tab.to) return;
                event.preventDefault();
                if (window.scrollY > 0) window.scrollTo({ top: 0, behavior: "smooth" });
                else window.dispatchEvent(new CustomEvent("hotspot:refresh"));
              }}
              className={`relative flex flex-col items-center justify-center gap-[2px] text-ui-micro-8 transition-colors ${
                on ? "font-semibold text-accent" : "text-ink-3 active:text-ink"
              }`}
            >
              <Icon size={23} />
              <span>{l(tab.zh, tab.en)}</span>
            </Link>
          );
        })}
      </div>
    </nav>
  );
}

export interface BackTarget {
  to: string;
  zh: string;
  en: string;
}

export function PhoneBar({
  back,
  title,
  leading,
  center,
  actions,
}: {
  back?: BackTarget;
  title?: ReactNode;
  leading?: ReactNode;
  center?: ReactNode;
  actions?: ReactNode;
}) {
  const [scrolled, setScrolled] = useState(false);
  const [titleShown, setTitleShown] = useState(false);
  const location = useLocation();
  useEffect(() => {
    let frame = 0;
    const update = () => {
      frame = 0;
      setScrolled(window.scrollY > 4);
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener("scroll", onScroll);
    };
  }, []);
  useEffect(() => {
    if (center || !title) return;
    const heading = [...document.querySelectorAll<HTMLElement>("[data-page-title]")].find(
      (el) => el.getClientRects().length > 0
    );
    if (!heading) {
      setTitleShown(true);
      return;
    }
    const io = new IntersectionObserver(
      ([entry]) => setTitleShown(!!entry && !entry.isIntersecting && entry.boundingClientRect.top < 48),
      { rootMargin: "-48px 0px 0px 0px" }
    );
    io.observe(heading);
    return () => io.disconnect();
  }, [center, title, location.pathname]);
  const wideCenter = !!center && !back && !leading;
  return (
    <header
      data-phone-bar=""
      className={`hs-bleed sticky top-0 z-40 bg-bg/85 backdrop-blur-xl backdrop-saturate-150 transition-shadow hs-lg:hidden ${
        scrolled ? "shadow-[0_1px_0_var(--line-soft)]" : ""
      }`}
    >
      <div
        className={`-mx-2.5 grid h-[var(--bar-h)] items-center ${
          wideCenter ? "grid-cols-[minmax(0,1fr)_auto]" : "grid-cols-[minmax(0,1fr)_auto_minmax(0,1fr)]"
        }`}
      >
        {!wideCenter && (
          <div className="flex min-w-0 items-center">{back ? <BackButton {...back} /> : leading}</div>
        )}
        <div
          className={`flex min-w-0 justify-center ${wideCenter ? "" : "max-w-[calc(100vw-184px)]"}`}
          style={
            !center && !titleShown
              ? { maxWidth: 0, transition: "max-width 0s linear var(--dur-leave)" }
              : undefined
          }
        >
          {center ??
            (title && (
              <span
                aria-hidden={!titleShown}
                className={`truncate text-ui-body-plus font-semibold text-ink transition-[opacity,translate] ${
                  titleShown
                    ? "translate-y-0 opacity-100 duration-(--dur-move)"
                    : "translate-y-1 opacity-0 duration-(--dur-leave)"
                }`}
              >
                {title}
              </span>
            ))}
        </div>
        <div className="flex min-w-0 items-center justify-end">{actions}</div>
      </div>
    </header>
  );
}

function BackButton({ to: backTo, zh, en }: BackTarget) {
  const navigate = useNavigate();
  const { l, to } = useHotspotShell();
  return (
    <button
      type="button"
      onClick={() => {
        if (window.history.length > 1) navigate(-1);
        else navigate(to(backTo));
      }}
      className="flex h-11 min-w-11 items-center pl-1 pr-2 text-ui-body-lg text-accent transition-opacity active:opacity-50"
    >
      <IconChevronLeft size={25} strokeWidth={2.1} />
      <span className="max-w-[7em] truncate">{l(zh, en)}</span>
    </button>
  );
}

export function BarButton({
  label,
  on = false,
  children,
  className = "",
  ...rest
}: ButtonHTMLAttributes<HTMLButtonElement> & { label: string; on?: boolean; children: ReactNode }) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      className={`relative grid size-11 shrink-0 place-items-center rounded-full transition-colors active:bg-bg-sunk ${
        on ? "text-accent" : "text-ink-2"
      } ${className}`}
      {...rest}
    >
      {children}
    </button>
  );
}

/** Desktop back link (AIHOT BackLink): "‹ 热点榜" above the page title. */
export function BackLink({ to: backTo, zh, en }: BackTarget) {
  const { l, to } = useHotspotShell();
  return (
    <Link
      to={to(backTo)}
      className="mb-3 hidden items-center gap-0.5 text-ui-label font-medium text-accent transition-colors hover:text-accent-ink hs-lg:inline-flex"
    >
      <IconChevronLeft size={15} />
      {l(zh, en)}
    </Link>
  );
}

const THEME_OPTIONS: Array<{ key: HotspotTheme; zh: string; en: string; icon: ReactNode }> = [
  { key: "dark", zh: "深色", en: "Dark", icon: <IconMoon size={14} /> },
  { key: "system", zh: "跟随系统", en: "System", icon: <IconMonitor size={14} /> },
  { key: "light", zh: "浅色", en: "Light", icon: <IconSun size={14} /> },
];

export function ThemeSwitch({ className = "", compact = false }: { className?: string; compact?: boolean }) {
  const { l } = useHotspotShell();
  const theme = useHotspotReadingStore((s) => s.theme);
  const setTheme = useHotspotReadingStore((s) => s.setTheme);
  const index = THEME_OPTIONS.findIndex((o) => o.key === theme);
  return (
    <div
      role="radiogroup"
      aria-label={l("外观", "Appearance")}
      className={`relative grid ${compact ? "h-7" : "h-[34px]"} grid-cols-3 rounded-full border border-line bg-bg-sunk p-[3px] ${className}`}
    >
      <span
        aria-hidden="true"
        className="absolute inset-y-[3px] left-[3px] w-[calc((100%-6px)/3)] rounded-full border border-line bg-surface shadow-card transition-transform duration-(--dur-move)"
        style={{ transform: `translateX(${index * 100}%)` }}
      />
      {THEME_OPTIONS.map((o) => (
        <button
          key={o.key}
          type="button"
          role="radio"
          aria-checked={theme === o.key}
          title={l(o.zh, o.en)}
          onClick={() => setTheme(o.key)}
          className={`relative z-10 flex items-center justify-center rounded-full transition-colors hs-touch:before:absolute hs-touch:before:inset-x-0 hs-touch:before:top-1/2 hs-touch:before:h-11 hs-touch:before:-translate-y-1/2 hs-touch:before:content-[''] ${
            theme === o.key ? "text-ink" : "text-ink-4 hover:text-ink-2"
          }`}
        >
          {o.icon}
          <span className="sr-only">{l(o.zh, o.en)}</span>
        </button>
      ))}
    </div>
  );
}

export function FontSelect() {
  const { l } = useHotspotShell();
  const font = useHotspotReadingStore((s) => s.font);
  const setFont = useHotspotReadingStore((s) => s.setFont);
  return (
    <span className="relative inline-flex">
      <select
        aria-label={l("字体", "Font")}
        value={font}
        onChange={(e) => setFont(e.target.value as HotspotFont)}
        className="h-11 w-full cursor-pointer appearance-none rounded-full border border-line-strong bg-surface py-0 pl-3.5 pr-8 text-ui-body-lg text-ink-2 outline-none transition-colors hover:border-ink-4 focus:border-accent hs-lg:h-8 hs-lg:text-ui-caption-lg hs-touch:h-11"
      >
        <option value="system">{l("网站字体", "Site font")}</option>
        <option value="sans">{l("界面字体", "UI font")}</option>
        <option value="serif">{l("衬线字体", "Serif")}</option>
      </select>
      <svg
        width="14"
        height="14"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth={1.7}
        strokeLinecap="round"
        aria-hidden="true"
        className="pointer-events-none absolute right-3 top-1/2 -translate-y-1/2 text-ink-4"
      >
        <path d="M6 9l6 6 6-6" />
      </svg>
    </span>
  );
}

export function LanguageSwitch({ className = "", compact = false }: { className?: string; compact?: boolean }) {
  const { english, counterpart } = useHotspotShell();
  const index = english ? 1 : 0;
  const options = [
    { key: "zh", label: "中文", lang: "zh-CN" },
    { key: "en", label: "English", lang: "en" },
  ] as const;
  return (
    <nav
      aria-label="语言 / Language"
      className={`relative grid ${compact ? "h-7" : "h-[34px]"} grid-cols-2 rounded-full border border-line bg-bg-sunk p-[3px] ${className}`}
    >
      <span
        aria-hidden="true"
        className="absolute inset-y-[3px] left-[3px] w-[calc((100%-6px)/2)] rounded-full border border-line bg-surface shadow-card"
        style={{ transform: `translateX(${index * 100}%)` }}
      />
      {options.map((o) => {
        const on = (o.key === "en") === english;
        return (
          <Link
            key={o.key}
            to={on ? "#" : counterpart()}
            lang={o.lang}
            hrefLang={o.lang}
            onClick={(e) => {
              if (on) e.preventDefault();
            }}
            aria-current={on ? "page" : undefined}
            className={`relative z-10 flex items-center justify-center rounded-full ${
              compact ? "text-ui-caption" : "text-ui-label"
            } transition-colors ${on ? "text-ink" : "text-ink-4 hover:text-ink-2"}`}
          >
            {o.label}
          </Link>
        );
      })}
    </nav>
  );
}

function MenuRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex min-h-10 items-center gap-3 px-3 hs-touch:min-h-11">
      <span className="min-w-0 flex-1 text-ui-label text-ink-2">{label}</span>
      {children}
    </div>
  );
}

export function MoreMenu({ anchor }: { anchor: () => HTMLElement | null }) {
  const { l } = useHotspotShell();
  const [open, setOpen] = useState(false);
  const [at, setAt] = useState<{ left: number; bottom: number } | null>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const panelRef = useRef<HTMLDivElement>(null);
  const toggle = () => {
    if (open) return setOpen(false);
    const r = (anchor() ?? triggerRef.current)?.getBoundingClientRect();
    if (r) setAt({ left: r.left, bottom: window.innerHeight - r.top + 8 });
    setOpen(true);
  };
  useEffect(() => {
    if (!open) return;
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node;
      if (!panelRef.current?.contains(t) && !triggerRef.current?.contains(t)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      e.preventDefault();
      setOpen(false);
      triggerRef.current?.focus();
    };
    const onMove = () => setOpen(false);
    document.addEventListener("pointerdown", onDown);
    document.addEventListener("keydown", onKey);
    document.addEventListener("scroll", onMove, true);
    window.addEventListener("resize", onMove);
    return () => {
      document.removeEventListener("pointerdown", onDown);
      document.removeEventListener("keydown", onKey);
      document.removeEventListener("scroll", onMove, true);
      window.removeEventListener("resize", onMove);
    };
  }, [open ]);
  return (
    <>
      <button
        ref={triggerRef}
        type="button"
        aria-haspopup="dialog"
        aria-expanded={open}
        onClick={toggle}
        className={`flex h-[34px] min-w-0 flex-1 items-center justify-center rounded-full border border-line text-ui-caption-lg transition-colors hs-touch:h-11 ${
          open ? "bg-bg-sunk text-ink" : "text-ink-3 hover:bg-bg-sunk hover:text-ink"
        }`}
      >
        {l("更多", "More")}
      </button>
      {open && (
        <div
          ref={panelRef}
          role="dialog"
          aria-label={l("更多", "More")}
          style={at ? { left: at.left, bottom: at.bottom } : undefined}
          className="fx-pop fixed z-50 w-[236px] origin-bottom-left overflow-hidden rounded-tile border border-line bg-raised py-1 shadow-pop"
        >
          <MenuRow label={l("外观", "Appearance")}>
            <ThemeSwitch compact className="w-24 hs-touch:w-[138px]" />
          </MenuRow>
          <MenuRow label={l("字体", "Font")}>
            <FontSelect />
          </MenuRow>
          <MenuRow label={l("语言", "Language")}>
            <LanguageSwitch compact className="w-[124px]" />
          </MenuRow>
        </div>
      )}
    </>
  );
}

export function BackToTop() {
  const { l } = useHotspotShell();
  const [shown, setShown] = useState(false);
  useEffect(() => {
    let frame = 0;
    const update = () => {
      frame = 0;
      setShown(window.scrollY > window.innerHeight * 1.2);
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener("scroll", onScroll);
    };
  }, []);
  return (
    <button
      type="button"
      aria-label={l("回到顶部", "Back to top")}
      onClick={() => window.scrollTo({ top: 0, behavior: "smooth" })}
      className={`fixed bottom-[max(24px,env(safe-area-inset-bottom))] right-[max(24px,env(safe-area-inset-right))] z-30 hidden size-11 items-center justify-center rounded-full border border-line bg-surface text-ink-2 shadow-soft transition-[opacity,translate,scale,color] hover:text-ink active:scale-[0.97] hs-lg:flex ${
        shown
          ? "translate-y-0 opacity-100 duration-(--dur-move)"
          : "pointer-events-none translate-y-2 opacity-0 duration-(--dur-leave)"
      }`}
    >
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.7} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M12 19V5M6 11l6-6 6 6" />
      </svg>
    </button>
  );
}

/** Pull-to-refresh (phones): drag down at the top past the threshold to refresh. */
export function PullToRefresh() {
  const [pull, setPull] = useState(0);
  const startY = useRef<number | null>(null);
  useEffect(() => {
    const onStart = (e: TouchEvent) => {
      startY.current = window.scrollY <= 0 ? e.touches[0].clientY : null;
    };
    const onMove = (e: TouchEvent) => {
      if (startY.current === null) return;
      const dy = e.touches[0].clientY - startY.current;
      setPull(dy > 0 ? Math.min(dy * 0.45, 72) : 0);
    };
    const onEnd = () => {
      if (pull > 52) window.dispatchEvent(new CustomEvent("hotspot:refresh"));
      setPull(0);
      startY.current = null;
    };
    window.addEventListener("touchstart", onStart, { passive: true });
    window.addEventListener("touchmove", onMove, { passive: true });
    window.addEventListener("touchend", onEnd);
    return () => {
      window.removeEventListener("touchstart", onStart);
      window.removeEventListener("touchmove", onMove);
      window.removeEventListener("touchend", onEnd);
    };
  }, [pull]);
  if (pull <= 0) return null;
  return (
    <div
      aria-hidden="true"
      className="pointer-events-none fixed left-1/2 top-[calc(var(--bar-h)+8px)] z-50 grid size-9 -translate-x-1/2 place-items-center rounded-full border border-line bg-surface shadow-soft hs-lg:hidden"
      style={{ transform: `translate(-50%, ${pull - 36}px) rotate(${pull * 4}deg)`, opacity: Math.min(pull / 40, 1) }}
    >
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.7} strokeLinecap="round" strokeLinejoin="round" className="text-accent">
        <path d="M20 12a8 8 0 11-2.3-5.6M20 3v4h-4" />
      </svg>
    </div>
  );
}
