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
import { AnimatePresence, motion } from "motion/react";
import { SPRING_SOFT, useSpring } from "@/lib/motion";
import { ROUTES } from "@/router/routes";
import { ThemeModeSwitch } from "../ReadingControls";
import { openSearch } from "./SearchOverlay";
import { scrollWindowToTop } from "../interaction";
import { useHotspotReadingStore, type HotspotFont, type HotspotTheme } from "../readingStore";
import { HotspotRingMark, HotspotWordmark, useHotspotShell } from "./context";
import {
  IconBolt,
  IconBookmark,
  IconArrowRight,
  IconChevronLeft,
  IconDoc,
  IconFlame,
  IconGithub,
  IconGrid,
  IconHeart,
  IconList,
  IconMessage,
  IconMonitor,
  IconPlug,
  IconMoon,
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
  { key: "workspace", to: ROUTES.HOME, zh: "工作台", en: "Workspace", icon: IconArrowRight },
  { key: "me", to: "/more", zh: "我的", en: "Me", icon: IconUser },
];

const RAIL: typeof TABS = [
  TABS[0],
  { key: "all", to: "/all", zh: "全部", en: "All", icon: IconList },
  TABS[1],
  TABS[2],
  TABS[4],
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
  const spring = useSpring(SPRING_SOFT);
  const Icon = item.icon;
  return (
    <Link
      to={to(item.to)}
      aria-current={active ? "page" : undefined}
      className={`group relative flex h-9 items-center gap-2.5 rounded-md px-2.5 text-ui-base transition-colors ${
        active ? "font-semibold text-action" : "font-normal text-foreground-subtle hover:text-foreground"
      }`}
    >
      {active && (
        <motion.span
          layoutId="hotspot-sidebar-pill"
          transition={spring}
          aria-hidden="true"
          className="absolute inset-0 rounded-md bg-action-soft"
        />
      )}
      <span className={`relative z-10 flex size-5 flex-none items-center justify-center transition-colors ${active ? "text-action" : "text-foreground-subtle group-hover:text-foreground"}`}>
        <Icon size={17} />
      </span>
      <span className="relative z-10 min-w-0 flex-1 truncate">{l(item.zh, item.en)}</span>
    </Link>
  );
}

function Rail() {
  const { l, to, localPath } = useHotspotShell();
  const spring = useSpring(SPRING_SOFT);
  return (
    <aside className="scrollbar-thin hotspot-sidebar-material sticky top-0 z-30 hidden h-dvh w-20 shrink-0 flex-col items-center border-r border-line px-2 pb-[max(16px,env(safe-area-inset-bottom))] pt-6 hs-lg:flex hs-wide:hidden hs-short:overflow-y-auto">
      <Link
        to={to("/")}
        className="mb-4 flex size-10 shrink-0 items-center justify-center text-action hs-press"
        aria-label={l("AI热点 首页", "AI Hot home")}
      >
        <HotspotRingMark className="size-7" />
      </Link>
      <nav className="flex w-full flex-col gap-1.5" aria-label={l("主导航", "Main")}>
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
              className={`relative flex h-14 shrink-0 flex-col items-center justify-center gap-1 rounded-lg text-ui-xs ${
                on ? "font-semibold text-action" : "font-normal text-foreground-subtle hover:text-foreground"
              }`}
            >
              {on && (
                <motion.span
                  layoutId="hotspot-rail-pill"
                  transition={spring}
                  className="absolute inset-0 rounded-lg bg-action-soft"
                  aria-hidden="true"
                />
              )}
              <span className="relative z-10"><Icon size={20} /></span>
              <span className="relative z-10 max-w-full truncate">{l(tab.zh, tab.en)}</span>
            </Link>
          );
        })}
      </nav>
    </aside>
  );
}

export function Sidebar() {
  const { l, to, localPath } = useHotspotShell();
  return (
    <>
      <Rail />
      <aside className="scrollbar-thin hotspot-sidebar-material sticky top-0 hidden h-dvh w-[224px] shrink-0 flex-col border-r border-line px-3.5 pb-5 pt-6 hs-wide:flex hs-short:overflow-y-auto">
        <Link
          to={to("/")}
          className="mb-5 flex h-11 shrink-0 items-center px-2 text-foreground"
          aria-label={l("AI热点 首页", "AI Hot home")}
        >
          <HotspotWordmark size={22} />
        </Link>
        <button
          type="button"
          data-hotspot-search-trigger=""
          onClick={(e) => openSearch("", e.currentTarget)}
          className="mb-4 flex h-9 items-center gap-2 rounded-lg bg-fill-2 px-3 text-ui-caption text-foreground-subtle transition-colors hover:bg-fill hover:text-foreground"
        >
          <IconSearchSmall />
          <span className="flex-1 text-left">{l("搜索 AI 资讯…", "Search AI news…")}</span>
          <kbd className="rounded bg-card px-1.5 py-0.5 text-ui-xs text-foreground-subtle">⌘K</kbd>
        </button>
        <nav
          className="scrollbar-thin flex-1 overflow-y-auto"
          aria-label={l("主导航", "Main")}
        >
          {SECTIONS.map((section) => {
            const lit = section.items
              .filter((item) => isActive(item, localPath))
              .sort((a, b) => b.to.length - a.to.length)[0];
            return (
              <div key={section.key} className={section.title ? "" : "mt-4"}>
                {section.title && (
                  <div className="px-2.5 pb-1.5 pt-1 text-ui-xs font-semibold text-foreground-subtle">
                    {l(section.title[0], section.title[1])}
                  </div>
                )}
                <div className="flex flex-col gap-0.5">
                  {section.items.map((item) => (
                    <SideLink key={item.to} item={item} active={item.to === lit?.to} />
                  ))}
                </div>
              </div>
            );
          })}
        </nav>
        <div className="space-y-3 border-t border-line/60 pt-3.5">
          <Link
            to={ROUTES.HOME}
            className="flex h-9 items-center gap-2 rounded-md px-2 text-ui-base text-foreground-subtle transition-colors hover:bg-fill hover:text-foreground"
          >
            <IconArrowRight size={17} />
            <span>{l("返回工作台", "Back to workspace")}</span>
          </Link>
          <div className="flex items-center justify-between px-2">
            <span className="text-ui-xs text-foreground-subtle">{l("外观", "Appearance")}</span>
            <ThemeModeSwitch />
          </div>
          <div className="flex items-center justify-between px-2">
            <a
              href="https://github.com/OWWZO"
              target="_blank"
              rel="noopener noreferrer"
              aria-label={l("GitHub 开源", "Open source on GitHub")}
              className="inline-flex size-7 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-fill hover:text-foreground"
            >
              <IconGithub size={15} />
            </a>
            <MoreMenu />
            <span className="text-ui-xs text-foreground-subtle">{l("Cute 驱动", "by Cute")}</span>
          </div>
        </div>
      </aside>
    </>
  );
}

function IconSearchSmall() {
  return (
    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" aria-hidden="true">
      <circle cx="11" cy="11" r="6.5" />
      <path d="M20 20l-4.2-4.2" />
    </svg>
  );
}

export function TabBar() {
  const { l, to, localPath } = useHotspotShell();
  const active = tabForPath(localPath);
  const spring = useSpring(SPRING_SOFT);
  if (localPath.startsWith("/items/")) return null;
  return (
    <nav
      aria-label={l("底部导航", "Tabs")}
      className="hotspot-material fixed inset-x-0 bottom-0 z-40 pb-[env(safe-area-inset-bottom)] pl-[env(safe-area-inset-left)] pr-[env(safe-area-inset-right)] hs-lg:hidden"
    >
      <div
        className="mx-auto grid h-[54px] max-w-[var(--container-composer)]"
        style={{ gridTemplateColumns: `repeat(${TABS.length}, minmax(0, 1fr))` }}
      >
        {TABS.map((tab) => {
          const on = tab.key === active;
          const Icon = tab.icon;
          return (
            <Link
              key={tab.key}
              to={tab.key === "workspace" ? tab.to : to(tab.to)}
              aria-current={on ? "page" : undefined}
              onClick={(event) => {
                if (tab.key === "workspace" || !on || localPath !== tab.to) return;
                event.preventDefault();
                if (window.scrollY > 0) scrollWindowToTop();
                else window.dispatchEvent(new CustomEvent("hotspot:refresh"));
              }}
              className={`relative flex flex-col items-center justify-center gap-0.5 text-ui-xs transition-colors ${
                on ? "font-semibold text-action" : "text-foreground-subtle active:text-foreground"
              }`}
            >
              <motion.span
                animate={on ? { scale: 1.04, y: -1 } : { scale: 1, y: 0 }}
                transition={spring}
                className="flex"
              >
                <Icon size={22} />
              </motion.span>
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
      className={`hs-bleed hotspot-material sticky top-0 z-40 hs-lg:hidden ${scrolled ? "border-b border-line/60" : ""}`}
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
          className={`flex min-w-0 justify-center ${wideCenter ? "" : "max-w-[var(--container-reading)]"}`}
          style={
            !center && !titleShown
              ? { maxWidth: 0 }
              : undefined
          }
        >
          {center ??
            (title && (
              <span
                aria-hidden={!titleShown}
                className={`truncate text-ui-base font-semibold text-foreground transition-[opacity,translate] ${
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
      className="flex h-11 min-w-11 items-center pl-1 pr-2 text-ui-lg text-action transition-opacity active:opacity-50"
    >
      <IconChevronLeft size={25} strokeWidth={2.1} />
      <span className="max-w-32 truncate">{l(zh, en)}</span>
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
      className={`relative grid size-11 shrink-0 place-items-center rounded-full transition-colors active:bg-surface-sunken ${
        on ? "text-action" : "text-foreground"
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
      className="mb-4 inline-flex items-center gap-0.5 rounded-full bg-card px-3 py-1.5 text-ui-caption text-action shadow-xs transition-colors hover:bg-action-soft"
    >
      <IconChevronLeft size={15} />
      {l(zh, en)}
    </Link>
  );
}

const THEME_OPTIONS: Array<{ key: HotspotTheme; zh: string; en: string; icon: ReactNode }> = [
  { key: "dark", zh: "深色", en: "Dark", icon: <IconMoon size={13} /> },
  { key: "system", zh: "跟随系统", en: "System", icon: <IconMonitor size={13} /> },
  { key: "light", zh: "浅色", en: "Light", icon: <IconSun size={13} /> },
];

export function ThemeSwitch({ className = "" }: { className?: string; compact?: boolean }) {
  const { l } = useHotspotShell();
  const theme = useHotspotReadingStore((s) => s.theme);
  const setTheme = useHotspotReadingStore((s) => s.setTheme);
  const spring = useSpring(SPRING_SOFT);
  return (
    <div
      role="radiogroup"
      aria-label={l("外观", "Appearance")}
      className={`relative grid grid-cols-3 rounded-full bg-fill-2 p-0.5 ${className}`}
    >
      {THEME_OPTIONS.map((o) => {
        const on = theme === o.key;
        return (
          <button
            key={o.key}
            type="button"
            role="radio"
            aria-checked={on}
            onClick={() => setTheme(o.key)}
            className={`relative z-10 flex h-8 items-center justify-center rounded-full ${on ? "text-foreground" : "text-foreground-subtle hover:text-foreground"}`}
          >
            {on && <motion.span layoutId="hotspot-theme-thumb" transition={spring} className="absolute inset-0 rounded-full bg-card shadow-xs" />}
            <span className="relative z-10 flex">{o.icon}<span className="sr-only">{l(o.zh, o.en)}</span></span>
          </button>
        );
      })}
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
        className="h-8 w-full cursor-pointer appearance-none rounded-lg bg-fill-2 py-0 pl-2.5 pr-6 text-ui-caption text-foreground outline-none"
      >
        <option value="system">{l("网站字体", "Site font")}</option>
        <option value="sans">{l("界面字体", "UI font")}</option>
        <option value="serif">{l("衬线字体", "Serif")}</option>
      </select>
      <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2} aria-hidden="true" className="pointer-events-none absolute right-2 top-1/2 -translate-y-1/2 text-foreground-subtle"><path d="M6 9l6 6 6-6" /></svg>
    </span>
  );
}

export function LanguageSwitch({ className = "" }: { className?: string; compact?: boolean }) {
  const { english, counterpart } = useHotspotShell();
  const spring = useSpring(SPRING_SOFT);
  const options = [{ key: "zh", label: "中文", lang: "zh-CN", on: !english }, { key: "en", label: "EN", lang: "en", on: english }] as const;
  return (
    <nav aria-label="语言 / Language" className={`relative grid h-8 grid-cols-2 rounded-full bg-fill-2 p-0.5 ${className}`}>
      {options.map((o) => (
        <Link
          key={o.key}
          to={o.on ? "#" : counterpart()}
          lang={o.lang}
          hrefLang={o.lang}
          onClick={(e) => { if (o.on) e.preventDefault(); }}
          className={`relative z-10 flex items-center justify-center rounded-full text-ui-xs ${o.on ? "font-semibold text-foreground" : "text-foreground-subtle"}`}
        >
          {o.on && <motion.span layoutId="hotspot-lang-thumb" transition={spring} className="absolute inset-0 rounded-full bg-card shadow-xs" />}
          <span className="relative z-10">{o.label}</span>
        </Link>
      ))}
    </nav>
  );
}

export function MoreMenu() {
  const { l } = useHotspotShell();
  const [open, setOpen] = useState(false);
  const wrapRef = useRef<HTMLDivElement>(null);
  const spring = useSpring(SPRING_SOFT);
  useEffect(() => {
    if (!open) return;
    const onDown = (e: PointerEvent) => {
      if (!wrapRef.current?.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(false);
    };
    document.addEventListener("pointerdown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("pointerdown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [open]);
  return (
    <div ref={wrapRef} className="relative">
      <button
        type="button"
        aria-haspopup="dialog"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        className="rounded-full bg-fill-2 px-2.5 py-1 text-ui-xs text-foreground-subtle transition-colors hover:bg-fill hover:text-foreground"
      >
        {l("更多", "More")}
      </button>
      <AnimatePresence>
        {open && (
          <motion.div
            role="dialog"
            aria-label={l("显示设置", "Display settings")}
            initial={{ opacity: 0, scale: 0.92, y: 8 }}
            animate={{ opacity: 1, scale: 1, y: 0 }}
            exit={{ opacity: 0, scale: 0.95, y: 6 }}
            transition={spring}
            style={{ transformOrigin: "50% 100%" }}
            className="hotspot-popover-material absolute bottom-9 left-0 z-50 w-56 space-y-3 rounded-lg p-3.5 shadow-lg"
          >
            <div className="flex items-center justify-between">
              <span className="text-ui-caption text-foreground-subtle">{l("外观", "Theme")}</span>
              <ThemeSwitch className="w-24" />
            </div>
            <div className="flex items-center justify-between">
              <span className="text-ui-caption text-foreground-subtle">{l("字体", "Font")}</span>
              <FontSelect />
            </div>
            <div className="flex items-center justify-between">
              <span className="text-ui-caption text-foreground-subtle">{l("语言", "Language")}</span>
              <LanguageSwitch className="w-24" compact />
            </div>
          </motion.div>
        )}
      </AnimatePresence>
    </div>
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
      onClick={scrollWindowToTop}
      className={`fixed bottom-[max(24px,env(safe-area-inset-bottom))] right-[max(24px,env(safe-area-inset-right))] z-30 hidden size-11 items-center justify-center rounded-full border border-line bg-card text-foreground shadow-md transition-[opacity,translate,scale,color] hover:text-foreground active:scale-[0.97] hs-lg:flex ${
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
  const { localPath } = useHotspotShell();
  const [pull, setPull] = useState(0);
  const pullRef = useRef(0);
  const startRef = useRef<{ x: number; y: number } | null>(null);
  const frameRef = useRef(0);
  const routeRef = useRef(localPath);
  routeRef.current = localPath;

  useEffect(() => {
    const setPullBoth = (value: number) => {
      pullRef.current = value;
      if (!frameRef.current) {
        frameRef.current = requestAnimationFrame(() => {
          frameRef.current = 0;
          setPull(pullRef.current);
        });
      }
    };
    const reset = () => {
      startRef.current = null;
      setPullBoth(0);
    };
    const onStart = (e: TouchEvent) => {
      // 仅可刷新列表路由、页面顶部、单指、无顶层弹窗时竞争手势。
      const refreshable = routeRef.current === "/" || routeRef.current === "/all";
      const dialogOpen = document.querySelector('[role="dialog"][aria-modal="true"]');
      if (!refreshable || dialogOpen || e.touches.length !== 1 || window.scrollY > 0) {
        startRef.current = null;
        return;
      }
      startRef.current = { x: e.touches[0].clientX, y: e.touches[0].clientY };
    };
    const onMove = (e: TouchEvent) => {
      if (!startRef.current) return;
      if (e.touches.length !== 1) {
        reset();
        return;
      }
      const dx = e.touches[0].clientX - startRef.current.x;
      const dy = e.touches[0].clientY - startRef.current.y;
      // 横滑让给分类横滚，不触发下拉。
      if (Math.abs(dx) > 12 && Math.abs(dx) > Math.abs(dy)) {
        reset();
        return;
      }
      if (dy <= 0) {
        setPullBoth(0);
        return;
      }
      const resisted = (dy * 60) / (60 + dy * 0.35);
      setPullBoth(Math.min(resisted, 78));
    };
    const onEnd = () => {
      if (startRef.current && pullRef.current > 52) {
        window.dispatchEvent(new CustomEvent("hotspot:refresh"));
      }
      reset();
    };
    // touchcancel（来电/系统手势/多指）只复位，绝不刷新。
    const onCancel = () => reset();
    window.addEventListener("touchstart", onStart, { passive: true });
    window.addEventListener("touchmove", onMove, { passive: true });
    window.addEventListener("touchend", onEnd);
    window.addEventListener("touchcancel", onCancel);
    return () => {
      cancelAnimationFrame(frameRef.current);
      window.removeEventListener("touchstart", onStart);
      window.removeEventListener("touchmove", onMove);
      window.removeEventListener("touchend", onEnd);
      window.removeEventListener("touchcancel", onCancel);
    };
  }, []);
  if (pull <= 0) return null;
  return (
    <div
      aria-hidden="true"
      data-hotspot-pull-indicator=""
      className="pointer-events-none fixed left-1/2 top-[calc(var(--bar-h)+8px)] z-50 grid size-9 place-items-center rounded-full border border-line bg-card shadow-md hs-lg:hidden"
      style={{ transform: `translate(-50%, ${pull - 36}px) rotate(${pull * 4}deg)`, opacity: Math.min(pull / 40, 1) }}
    >
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.7} strokeLinecap="round" strokeLinejoin="round" className="text-action">
        <path d="M20 12a8 8 0 11-2.3-5.6M20 3v4h-4" />
      </svg>
    </div>
  );
}
