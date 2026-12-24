import { useEffect, useRef, useState, type FormEvent } from "react";
import { Link, NavLink, Outlet, useNavigate, useSearchParams } from "react-router-dom";
import { House, Layers, List, Menu, Search, Star, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { cn } from "@/lib/utils";
import { ROUTES } from "@/router/routes";
import "@/styles/hotspot.css";
import ReadingControls, { useResolvedHotspotTheme } from "./ReadingControls";
import { useHotspotReadingStore } from "./readingStore";

const NAV_ITEMS = [
  { to: ROUTES.HOTSPOT, label: "首页", end: true },
  { to: ROUTES.HOTSPOT_ALL, label: "全部动态" },
  { to: ROUTES.HOTSPOT_HOT, label: "热点榜" },
  { to: ROUTES.HOTSPOT_STORIES, label: "事件" },
  { to: ROUTES.HOTSPOT_DAILY, label: "日报" },
  { to: ROUTES.HOTSPOT_WEEKLY, label: "周报" },
  { to: ROUTES.HOTSPOT_MONTHLY, label: "月报" },
  { to: ROUTES.HOTSPOT_TOPICS, label: "主题" },
  { to: ROUTES.HOTSPOT_STARRED, label: "收藏" },
] as const;

const MOBILE_TABS = [
  { to: ROUTES.HOTSPOT, label: "首页", icon: House, end: true },
  { to: ROUTES.HOTSPOT_ALL, label: "全部", icon: List },
  { to: ROUTES.HOTSPOT_STORIES, label: "事件", icon: Layers },
  { to: ROUTES.HOTSPOT_STARRED, label: "收藏", icon: Star },
] as const;

const FOOTER_LINKS = [
  { to: ROUTES.HOTSPOT_ABOUT, label: "关于" },
  { to: ROUTES.HOTSPOT_TERMS, label: "使用条款" },
  { to: ROUTES.HOTSPOT_PRIVACY, label: "隐私说明" },
  { to: ROUTES.HOTSPOT_CHANGELOG, label: "更新日志" },
  { to: ROUTES.HOTSPOT_FEEDBACK, label: "反馈" },
  { to: ROUTES.HOTSPOT_MORE, label: "更多" },
  { to: ROUTES.HOTSPOT_AGENT, label: "给 Agent" },
] as const;

export default function PublicLayout() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const [query, setQuery] = useState(searchParams.get("q") ?? "");
  const [menuOpen, setMenuOpen] = useState(false);
  const menuButtonRef = useRef<HTMLButtonElement>(null);
  const menuPanelRef = useRef<HTMLDivElement>(null);
  const font = useHotspotReadingStore((state) => state.font);
  const addRecentSearch = useHotspotReadingStore((state) => state.addRecentSearch);
  const resolvedTheme = useResolvedHotspotTheme();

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
        ? `${ROUTES.HOTSPOT_ALL}?q=${encodeURIComponent(trimmed)}`
        : ROUTES.HOTSPOT_ALL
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
        跳到主要内容
      </a>
      <header className="sticky top-0 z-30 border-b border-card-border bg-background">
        <div className="mx-auto flex h-14 w-full max-w-[var(--container-workbench)] items-center gap-3 px-4 sm:px-6">
          <Link to={ROUTES.HOTSPOT} className="flex shrink-0 items-center gap-2">
            <span className="grid size-7 place-items-center rounded-lg bg-action text-ui-sm font-semibold text-text-on-accent">
              AI
            </span>
            <span className="text-ui-lg font-semibold text-foreground">AI热点</span>
          </Link>

          <nav className="ml-2 hidden items-center gap-0.5 lg:flex" aria-label="主导航">
            {NAV_ITEMS.map((item) => (
              <NavLink
                key={item.to}
                to={item.to}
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
                {item.label}
              </NavLink>
            ))}
          </nav>

          <form onSubmit={submitSearch} className="ml-auto hidden w-56 items-center md:flex">
            <div className="relative w-full">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-foreground-subtlest" />
              <Input
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                placeholder="搜索 AI 热点…"
                aria-label="搜索 AI 热点"
                className="h-8 w-full pl-8 text-ui-caption"
              />
            </div>
          </form>

          <div className="ml-auto hidden sm:flex md:ml-2">
            <ReadingControls />
          </div>

          <Button
            ref={menuButtonRef}
            type="button"
            variant="ghost"
            size="icon-sm"
            className="ml-auto lg:hidden"
            aria-label={menuOpen ? "关闭导航" : "打开导航"}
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
                  placeholder="搜索 AI 热点…"
                  aria-label="搜索 AI 热点"
                  className="h-9 pl-8 text-ui-caption"
                />
              </div>
            </form>
            <div className="mb-3 sm:hidden">
              <ReadingControls />
            </div>
            <nav className="grid grid-cols-2 gap-2" aria-label="移动端导航">
              {[...NAV_ITEMS, { to: ROUTES.HOTSPOT_AGENT, label: "给 Agent", end: false }].map(
                (item) => (
                  <NavLink
                    key={item.to}
                    to={item.to}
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
                    {item.label}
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
            AI热点 · 中文 AI 资讯精选、事件与报告
          </div>
          <nav className="flex flex-wrap gap-x-4 gap-y-2 text-ui-sm text-foreground-subtle" aria-label="页脚导航">
            {FOOTER_LINKS.map((link) => (
              <Link key={link.to} to={link.to} className="hover:text-foreground">
                {link.label}
              </Link>
            ))}
          </nav>
        </div>
      </footer>

      <nav
        aria-label="移动端底部导航"
        className="fixed inset-x-0 bottom-0 z-30 grid grid-cols-4 border-t border-card-border bg-background/95 backdrop-blur-sm lg:hidden"
      >
        {MOBILE_TABS.map((tab) => {
          const Icon = tab.icon;
          return (
            <NavLink
              key={tab.to}
              to={tab.to}
              end={"end" in tab ? tab.end : false}
              className={({ isActive }) =>
                cn(
                  "flex flex-col items-center gap-1 py-2 text-ui-xs",
                  isActive ? "font-semibold text-action" : "text-foreground-subtle"
                )
              }
            >
              <Icon className="size-4" aria-hidden="true" />
              {tab.label}
            </NavLink>
          );
        })}
      </nav>
    </div>
  );
}
