import { useEffect, useRef, useState, type FormEvent } from "react";
import { Link, NavLink, Outlet, useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { House, Layers, List, Menu, Search, Star, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { cn } from "@/lib/utils";
import { ROUTES } from "@/router/routes";
import "@/styles/hotspot.css";
import ReadingControls, { useResolvedHotspotTheme } from "./ReadingControls";
import { useHotspotReadingStore } from "./readingStore";

const NAV_ITEMS = [
  { path: "", label: "首页", labelEn: "Home", end: true },
  { path: "/all", label: "全部动态", labelEn: "All news" },
  { path: "/hot", label: "热点榜", labelEn: "Hot" },
  { path: "/stories", label: "事件", labelEn: "Stories" },
  { path: "/daily", label: "日报", labelEn: "Daily" },
  { path: "/weekly", label: "周报", labelEn: "Weekly" },
  { path: "/monthly", label: "月报", labelEn: "Monthly" },
  { path: "/topics", label: "主题", labelEn: "Topics" },
  { path: "/starred", label: "收藏", labelEn: "Starred" },
] as const;

const MOBILE_TABS = [
  { path: "", label: "首页", labelEn: "Home", icon: House, end: true },
  { path: "/all", label: "全部", labelEn: "All", icon: List },
  { path: "/stories", label: "事件", labelEn: "Stories", icon: Layers },
  { path: "/starred", label: "收藏", labelEn: "Starred", icon: Star },
] as const;

const FOOTER_LINKS = [
  { path: "/about", label: "关于", labelEn: "About" },
  { path: "/terms", label: "使用条款", labelEn: "Terms" },
  { path: "/privacy", label: "隐私说明", labelEn: "Privacy" },
  { path: "/changelog", label: "更新日志", labelEn: "Changelog" },
  { path: "/feedback", label: "反馈", labelEn: "Feedback" },
  { path: "/more", label: "更多", labelEn: "More" },
  { path: "/agent", label: "给 Agent", labelEn: "For agents" },
] as const;

export default function PublicLayout() {
  const navigate = useNavigate();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const [query, setQuery] = useState(searchParams.get("q") ?? "");
  const [menuOpen, setMenuOpen] = useState(false);
  const menuButtonRef = useRef<HTMLButtonElement>(null);
  const menuPanelRef = useRef<HTMLDivElement>(null);
  const font = useHotspotReadingStore((state) => state.font);
  const addRecentSearch = useHotspotReadingStore((state) => state.addRecentSearch);
  const resolvedTheme = useResolvedHotspotTheme();
  const english =
    location.pathname === ROUTES.HOTSPOT_EN ||
    location.pathname.startsWith(`${ROUTES.HOTSPOT_EN}/`);
  const base = english ? ROUTES.HOTSPOT_EN : ROUTES.HOTSPOT;
  const l = (zh: string, en: string) => (english ? en : zh);
  const counterpart = () => {
    const rest = location.pathname.replace(/^\/hotspot(\/en)?/, "");
    return `${english ? ROUTES.HOTSPOT : ROUTES.HOTSPOT_EN}${rest}${location.search}${location.hash}`;
  };

  useEffect(() => {
    if (!menuOpen) {
      return;
    }
    const first = menuPanelRef.current?.querySelector<HTMLElement>("a, button");
    first?.focus();
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        setMenuOpen(false);
        menuButtonRef.current?.focus();
      }
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [menuOpen]);

  function submitSearch(event: FormEvent) {
    event.preventDefault();
    const trimmed = query.trim();
    if (trimmed) {
      addRecentSearch(trimmed);
    }
    navigate(
      trimmed
        ? `${base}/all?q=${encodeURIComponent(trimmed)}`
        : `${base}/all`
    );
    setMenuOpen(false);
  }

  return (
    <div
      className={cn(
        "hotspot-scope flex min-h-screen flex-col bg-background text-foreground",
        resolvedTheme === "dark" && "dark"
      )}
      data-hotspot-theme={resolvedTheme}
      data-hotspot-font={font}
    >
      <a href="#hotspot-main" className="hotspot-skip-link">
        {l("跳到主要内容", "Skip to main content")}
      </a>
      <header className="sticky top-0 z-30 border-b border-card-border bg-background">
        <div className="mx-auto flex h-14 w-full max-w-[var(--container-workbench)] items-center gap-3 px-4 sm:px-6">
          <Link to={base} className="flex shrink-0 items-center gap-2">
            <span className="grid size-7 place-items-center rounded-lg bg-action text-ui-sm font-semibold text-text-on-accent">
              AI
            </span>
            <span className="text-ui-lg font-semibold text-foreground">
              {l("AI热点", "AI Hot")}
            </span>
          </Link>

          <nav
            className="ml-2 hidden items-center gap-0.5 lg:flex"
            aria-label={l("主导航", "Main navigation")}
          >
            {NAV_ITEMS.map((item) => (
              <NavLink
                key={item.path}
                to={`${base}${item.path}`}
                end={"end" in item ? item.end : false}
                className={({ isActive }) =>
                  cn(
                    "rounded-full px-2.5 py-1.5 text-ui-caption transition-colors",
                    isActive
                      ? "bg-muted font-semibold text-foreground"
                      : "text-foreground-subtle hover:bg-muted hover:text-foreground"
                  )
                }
              >
                {l(item.label, item.labelEn)}
              </NavLink>
            ))}
          </nav>

          <form onSubmit={submitSearch} className="ml-auto hidden w-56 items-center md:flex">
            <div className="relative w-full">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-foreground-subtlest" />
              <Input
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                placeholder={l("搜索 AI 热点…", "Search AI news…")}
                aria-label={l("搜索 AI 热点", "Search AI news")}
                className="h-8 w-full pl-8 text-ui-caption"
              />
            </div>
          </form>

          <div className="ml-auto hidden sm:flex md:ml-2">
            <ReadingControls />
          </div>

          <Link
            to={counterpart()}
            hrefLang={english ? "zh-CN" : "en"}
            className="hidden shrink-0 rounded-full px-2 py-1 text-ui-caption text-foreground-subtle transition-colors hover:bg-muted hover:text-foreground sm:inline-flex"
          >
            {l("EN", "中文")}
          </Link>

          <Button
            ref={menuButtonRef}
            type="button"
            variant="ghost"
            size="icon-sm"
            className="ml-auto lg:hidden"
            aria-label={menuOpen ? l("关闭导航", "Close navigation") : l("打开导航", "Open navigation")}
            aria-expanded={menuOpen}
            aria-controls="hotspot-mobile-menu"
            onClick={() => setMenuOpen((open) => !open)}
          >
            {menuOpen ? <X className="size-4" /> : <Menu className="size-4" />}
          </Button>
        </div>

        {menuOpen ? (
          <div
            id="hotspot-mobile-menu"
            ref={menuPanelRef}
            className="border-t border-card-border px-4 py-3 lg:hidden"
          >
            <form onSubmit={submitSearch} className="mb-3 md:hidden">
              <div className="relative">
                <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-foreground-subtlest" />
                <Input
                  value={query}
                  onChange={(event) => setQuery(event.target.value)}
                  placeholder={l("搜索 AI 热点…", "Search AI news…")}
                  aria-label={l("搜索 AI 热点", "Search AI news")}
                  className="h-9 pl-8 text-ui-caption"
                />
              </div>
            </form>
            <div className="mb-3 sm:hidden">
              <ReadingControls />
            </div>
            <nav
              className="grid grid-cols-2 gap-2"
              aria-label={l("移动端导航", "Mobile navigation")}
            >
              {[
                ...NAV_ITEMS,
                { path: "/agent", label: "给 Agent", labelEn: "For agents", end: false },
              ].map(
                (item) => (
                  <NavLink
                    key={item.path}
                    to={`${base}${item.path}`}
                    end={"end" in item ? item.end : false}
                    onClick={() => setMenuOpen(false)}
                    className={({ isActive }) =>
                      cn(
                        "rounded-xl px-3 py-2 text-ui-caption",
                        isActive
                          ? "bg-muted font-semibold text-foreground"
                          : "text-foreground-subtle"
                      )
                    }
                  >
                    {l(item.label, item.labelEn)}
                  </NavLink>
                )
              )}
            </nav>
          </div>
        ) : null}
      </header>

      <main id="hotspot-main" tabIndex={-1} className="flex-1 pb-16 outline-none lg:pb-0">
        <Outlet />
      </main>

      <footer className="border-t border-card-border bg-surface-sunken">
        <div className="mx-auto flex w-full max-w-[var(--container-workbench)] flex-col gap-3 px-4 py-6 sm:flex-row sm:items-center sm:justify-between sm:px-6">
          <div className="text-ui-sm text-foreground-subtle">
            {l("AI热点 · 中文 AI 资讯精选、事件与报告", "AI Hot · AI news, stories and reports")}
          </div>
          <nav
            className="flex flex-wrap gap-x-4 gap-y-2 text-ui-sm text-foreground-subtle"
            aria-label={l("页脚导航", "Footer navigation")}
          >
            {FOOTER_LINKS.map((link) => (
              <Link
                key={link.path}
                to={`${base}${link.path}`}
                className="hover:text-foreground"
              >
                {l(link.label, link.labelEn)}
              </Link>
            ))}
          </nav>
        </div>
      </footer>

      <nav
        aria-label={l("移动端底部导航", "Mobile bottom navigation")}
        className="fixed inset-x-0 bottom-0 z-30 grid grid-cols-4 border-t border-card-border bg-background/95 backdrop-blur-sm lg:hidden"
      >
        {MOBILE_TABS.map((tab) => {
          const Icon = tab.icon;
          return (
            <NavLink
              key={tab.path}
              to={`${base}${tab.path}`}
              end={"end" in tab ? tab.end : false}
              className={({ isActive }) =>
                cn(
                  "flex flex-col items-center gap-1 py-2 text-ui-xs",
                  isActive ? "font-semibold text-action" : "text-foreground-subtle"
                )
              }
            >
              <Icon className="size-4" aria-hidden="true" />
              {l(tab.label, tab.labelEn)}
            </NavLink>
          );
        })}
      </nav>
    </div>
  );
}
