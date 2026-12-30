import { useEffect, useRef } from "react";
import { Outlet, useLocation, useNavigationType } from "react-router-dom";
import "@/styles/hotspot.css";
import { useHotspotReadingStore } from "./readingStore";
import { HotspotShellProvider, useHotspotShell } from "./shell/context";
import { BackToTop, PullToRefresh, Sidebar, TabBar } from "./shell/shell";
import { SearchOverlay } from "./shell/SearchOverlay";
import { peekScrollPosition, rememberScrollPosition } from "./interaction";
import {
  preloadHome,
  preloadHotspotItemDetail,
  preloadTargetForHref,
  scheduleIdlePreload,
} from "@/router/preload";
import { useAuthStore } from "@/stores/auth";

/**
 * 路由块预载：App 只在初始路径为工作台时预载 Home，从热点
 * （含刷新落在热点）返回工作台要现下整块、卡加载几十秒；
 * 条目详情同理，点击后 URL 已变旧页还留在屏上。热点首屏
 * 落位后空闲预载详情块，登录用户再预载工作台块；悬停/聚焦/
 * 按下目标链接时立即补预载。匿名访客不预载工作台块。
 */
function useHotspotRoutePreload() {
  const authenticated = useAuthStore((state) => state.status === "authenticated");
  useEffect(() => {
    const cancel = scheduleIdlePreload(() => {
      preloadHotspotItemDetail();
      if (authenticated) preloadHome();
    });
    const onIntent = (event: Event) => {
      const anchorEl =
        event.target instanceof Element
          ? event.target.closest<HTMLAnchorElement>("a[href]")
          : null;
      if (!anchorEl) return;
      const target = preloadTargetForHref(
        anchorEl.getAttribute("href") ?? ""
      );
      if (target === "hotspot-item") preloadHotspotItemDetail();
      if (target === "home" && authenticated) preloadHome();
    };
    document.addEventListener("pointerover", onIntent, { passive: true });
    document.addEventListener("pointerdown", onIntent, { passive: true });
    document.addEventListener("focusin", onIntent);
    return () => {
      cancel();
      document.removeEventListener("pointerover", onIntent);
      document.removeEventListener("pointerdown", onIntent);
      document.removeEventListener("focusin", onIntent);
    };
  }, [authenticated]);
}

function ShellFrame() {
  useHotspotRoutePreload();
  const { localPath } = useHotspotShell();
  const location = useLocation();
  const navigationType = useNavigationType();
  const font = useHotspotReadingStore((state) => state.font);
  const isArticle = localPath.startsWith("/items/");
  const entryKey = location.key;
  const firstEntry = useRef(true);

  // 按历史条目持续记录阅读位置（rAF 合并），返回时按同一条目恢复。
  useEffect(() => {
    let frame = 0;
    const save = () => {
      frame = 0;
      rememberScrollPosition(entryKey, window.scrollY);
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(save);
    };
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => {
      cancelAnimationFrame(frame);
      rememberScrollPosition(entryKey, window.scrollY);
      window.removeEventListener("scroll", onScroll);
    };
  }, [entryKey]);

  useEffect(() => {
    if (!("scrollRestoration" in window.history)) return;
    const prev = window.history.scrollRestoration;
    window.history.scrollRestoration = "manual";
    return () => {
      window.history.scrollRestoration = prev;
    };
  }, []);

  useEffect(() => {
    if (firstEntry.current) {
      // 首次进入不抢浏览器/深链的落点。
      firstEntry.current = false;
      return;
    }
    const saved = navigationType === "POP" ? peekScrollPosition(entryKey) : null;
    if (saved === null) {
      // 主动进入新页面回顶；历史返回才恢复原位。
      window.scrollTo({ top: 0 });
      return;
    }
    // 数据可能晚到、列表先矮后高：逐帧校正到目标，用户一滚动立即放弃。
    let frame = 0;
    let attempts = 0;
    let cancelled = false;
    const cancel = () => {
      cancelled = true;
    };
    const step = () => {
      if (cancelled) return;
      attempts += 1;
      if (Math.abs(window.scrollY - saved) > 2) {
        window.scrollTo({ top: saved });
      }
      const reachable =
        document.documentElement.scrollHeight - window.innerHeight >= saved - 2;
      if ((reachable && Math.abs(window.scrollY - saved) <= 2) || attempts >= 120) return;
      frame = requestAnimationFrame(step);
    };
    frame = requestAnimationFrame(step);
    window.addEventListener("wheel", cancel, { passive: true, once: true });
    window.addEventListener("touchstart", cancel, { passive: true, once: true });
    window.addEventListener("keydown", cancel, { once: true });
    return () => {
      cancelled = true;
      cancelAnimationFrame(frame);
      window.removeEventListener("wheel", cancel);
      window.removeEventListener("touchstart", cancel);
      window.removeEventListener("keydown", cancel);
    };
    // 只在历史条目变化时决定落点；同页查询参数变化保留当前阅读位置。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [entryKey]);

  return (
    <div
      className="hotspot-scope min-h-dvh text-foreground"
      data-hotspot-font={font}
    >
      <a href="#hotspot-main" className="hotspot-skip-link">
        {location.pathname.includes("/en") ? "Skip to main content" : "跳到主要内容"}
      </a>
      <div className="flex min-h-dvh pl-[env(safe-area-inset-left)] pr-[env(safe-area-inset-right)]">
        {!isArticle && <Sidebar />}
        <main
          id="hotspot-main"
          tabIndex={-1}
          data-local-path={localPath}
          className="min-w-0 flex-1 pb-[calc(84px+env(safe-area-inset-bottom))] outline-none hs-lg:px-8 hs-lg:pb-16 hs-lg:pt-8 hs-wide:px-12"
        >
          <div className="mx-auto w-full max-w-[var(--container-content)] px-[var(--gutter-l)] pr-[var(--gutter-r)] hs-lg:px-0">
            <Outlet />
          </div>
        </main>
      </div>
      <TabBar />
      <SearchOverlay />
      <PullToRefresh />
      <BackToTop />
    </div>
  );
}

export default function PublicLayout() {
  return (
    <HotspotShellProvider>
      <ShellFrame />
    </HotspotShellProvider>
  );
}
