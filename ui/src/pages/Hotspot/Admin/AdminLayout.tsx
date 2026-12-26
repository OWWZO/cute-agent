// Admin shell adapted from AIHOT routes/admin/module-layout.tsx (MIT).
import { Link, NavLink, Outlet } from "react-router-dom";
import { ROUTES } from "@/router/routes";
import { useHotspotReadingStore } from "../Public/readingStore";
import { HotspotShellProvider } from "../Public/shell/context";
import { IconChevronLeft } from "../Public/shell/icons";

const TABS = [
  { to: ROUTES.WORKSPACE_HOTSPOT_SOURCES, label: "信源" },
  { to: ROUTES.WORKSPACE_HOTSPOT_RUNS, label: "运行" },
  { to: ROUTES.WORKSPACE_HOTSPOT_CONTENT, label: "内容诊断" },
  { to: ROUTES.WORKSPACE_HOTSPOT_SETTINGS, label: "预算与模型" },
] as const;

function RingMark() {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={2.2}
      aria-hidden="true"
      className="size-6 shrink-0 text-action"
    >
      <circle cx="12" cy="12" r="8.5" />
      <circle cx="12" cy="12" r="2.6" fill="currentColor" stroke="none" />
    </svg>
  );
}

export default function AdminLayout() {
  const font = useHotspotReadingStore((state) => state.font);
  const brand = (
    <span className="flex items-center gap-2">
      <RingMark />
      <span className="text-ui-lg font-semibold text-foreground">AI热点后台</span>
    </span>
  );
  return (
    <HotspotShellProvider>
      <div
        className="flex min-h-dvh bg-background-alt text-foreground"
        data-hotspot-font={font}
      >
        <aside className="sticky top-0 hidden h-dvh w-[216px] shrink-0 flex-col border-r border-line bg-fill-2 px-3 py-4 hs-lg:flex">
          <div className="mb-5 px-2">{brand}</div>
          <nav className="scrollbar-thin flex-1 space-y-0.5 overflow-y-auto" aria-label="后台导航">
            {TABS.map((tab) => (
              <NavLink
                key={tab.to}
                to={tab.to}
                className={({ isActive }) =>
                  `block rounded-sm px-3 py-[7px] text-ui-caption transition-colors ${
                    isActive
                      ? "bg-card font-normal text-foreground shadow-sm border border-line"
                      : "text-foreground-subtle hover:text-foreground"
                  }`
                }
              >
                {tab.label}
              </NavLink>
            ))}
          </nav>
          <div className="mt-3 border-t border-line px-2 pt-3 text-ui-sm">
            <Link
              to={ROUTES.HOTSPOT}
              className="inline-flex items-center gap-0.5 text-foreground-subtle transition-colors hover:text-foreground"
            >
              <IconChevronLeft size={13} />
              回到 AI热点
            </Link>
          </div>
        </aside>
        <div className="flex min-w-0 flex-1 flex-col">
          <div className="sticky top-0 z-40 hotspot-material border-b border-line hs-lg:hidden">
            <div className="flex items-center gap-2 pl-4 pr-2">
              {brand}
              <Link
                to={ROUTES.HOTSPOT}
                className="ml-auto inline-flex min-h-11 items-center px-2 text-ui-caption text-foreground-subtle"
              >
                回到 AI热点
              </Link>
            </div>
            <nav className="scrollbar-none flex gap-1 overflow-x-auto px-3 pb-2" aria-label="后台导航">
              {TABS.map((tab) => (
                <NavLink
                  key={tab.to}
                  to={tab.to}
                  className={({ isActive }) =>
                    `inline-flex min-h-9 shrink-0 items-center whitespace-nowrap rounded-full px-3 text-ui-caption ${
                      isActive ? "bg-foreground text-background-alt" : "text-foreground-subtle"
                    }`
                  }
                >
                  {tab.label}
                </NavLink>
              ))}
            </nav>
          </div>
          <main className="min-w-0 flex-1 px-4 pb-10 pt-4 hs-lg:px-8 hs-lg:pt-6">
            <div className="mx-auto max-w-[1180px]">
              <Outlet />
            </div>
          </main>
        </div>
      </div>
    </HotspotShellProvider>
  );
}
