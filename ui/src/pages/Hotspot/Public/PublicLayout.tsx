import { useEffect } from "react";
import { Outlet, useLocation } from "react-router-dom";
import "@/styles/hotspot.css";
import { useHotspotReadingStore } from "./readingStore";
import { HotspotShellProvider, useHotspotShell } from "./shell/context";
import { BackToTop, PullToRefresh, Sidebar, TabBar } from "./shell/shell";
import { SearchOverlay } from "./shell/SearchOverlay";

function ShellFrame() {
  const { localPath } = useHotspotShell();
  const location = useLocation();
  const font = useHotspotReadingStore((state) => state.font);
  const isArticle = localPath.startsWith("/items/");

  useEffect(() => {
    window.scrollTo({ top: 0 });
  }, [location.pathname]);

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
