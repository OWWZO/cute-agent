// Hotspot public shell, adapted from AIHOT open-source frontend (MIT):
// desktop sidebar / narrow rail / phone TabBar, scoped hotspot design tokens.
import { useEffect } from "react";
import { Outlet, useLocation } from "react-router-dom";
import "@/styles/hotspot.css";
import { useResolvedHotspotTheme } from "./ReadingControls";
import { useHotspotReadingStore } from "./readingStore";
import { HotspotShellProvider, useHotspotShell } from "./shell/context";
import { BackToTop, PullToRefresh, Sidebar, TabBar } from "./shell/shell";
import { SearchOverlay } from "./shell/SearchOverlay";

function ShellFrame() {
  const { l, localPath } = useHotspotShell();
  const location = useLocation();
  const font = useHotspotReadingStore((state) => state.font);
  const resolvedTheme = useResolvedHotspotTheme();

  useEffect(() => {
    window.scrollTo({ top: 0 });
  }, [location.pathname]);

  return (
    <div
      className="hotspot-scope min-h-dvh"
      data-hotspot-theme={resolvedTheme}
      data-hotspot-font={font}
    >
      <a href="#hotspot-main" className="hotspot-skip-link">
        {l("跳到主要内容", "Skip to main content")}
      </a>
      <div className="flex min-h-dvh pl-[env(safe-area-inset-left)] pr-[env(safe-area-inset-right)]">
        <Sidebar />
        <main
          id="hotspot-main"
          tabIndex={-1}
          data-local-path={localPath}
          className="min-w-0 flex-1 pb-[calc(72px+env(safe-area-inset-bottom))] outline-none hs-lg:px-5 hs-lg:pb-[72px] hs-lg:pt-6 hs-wide:px-7"
        >
          <div className="mx-auto w-full max-w-[640px] pl-[var(--gutter-l)] pr-[var(--gutter-r)] hs-lg:max-w-[var(--page-max-wide)] hs-lg:px-0">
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
