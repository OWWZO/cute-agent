import { NavLink, Outlet } from "react-router-dom";
import { ROUTES } from "@/router/routes";
import { cn } from "@/lib/utils";
import "@/styles/hotspot.css";
import { useResolvedHotspotTheme } from "../Public/ReadingControls";
import { useHotspotReadingStore } from "../Public/readingStore";

const TABS = [
  { to: ROUTES.WORKSPACE_HOTSPOT_SOURCES, label: "信源" },
  { to: ROUTES.WORKSPACE_HOTSPOT_RUNS, label: "运行" },
  { to: ROUTES.WORKSPACE_HOTSPOT_CONTENT, label: "内容诊断" },
  { to: ROUTES.WORKSPACE_HOTSPOT_SETTINGS, label: "预算与模型" },
] as const;

export default function AdminLayout() {
  const resolvedTheme = useResolvedHotspotTheme();
  const font = useHotspotReadingStore((state) => state.font);
  return (
    <div
      className={cn(
        "hotspot-scope mx-auto flex min-h-screen w-full max-w-[var(--container-workbench)] flex-col gap-4 px-4 py-6 sm:px-6",
        resolvedTheme === "dark" && "dark"
      )}
      data-hotspot-theme={resolvedTheme}
      data-hotspot-font={font}
    >
      <header className="flex flex-wrap items-center gap-3 border-b border-card-border pb-3">
        <div className="flex items-center gap-2">
          <span className="grid size-7 place-items-center rounded-lg bg-action text-ui-sm font-semibold text-text-on-accent">
            AI
          </span>
          <h1 className="text-ui-lg font-semibold text-foreground">AI热点后台</h1>
        </div>
        <nav className="flex flex-wrap items-center gap-1 sm:ml-4">
          {TABS.map((tab) => (
            <NavLink
              key={tab.to}
              to={tab.to}
              className={({ isActive }) =>
                cn(
                  "rounded-full px-3 py-1.5 text-ui-caption transition-colors",
                  isActive
                    ? "bg-muted font-semibold text-foreground"
                    : "text-foreground-subtle hover:bg-muted hover:text-foreground"
                )
              }
            >
              {tab.label}
            </NavLink>
          ))}
        </nav>
        <NavLink
          to={ROUTES.HOTSPOT}
          className="ml-auto rounded-full border border-card-border px-3 py-1.5 text-ui-caption text-foreground-subtle hover:bg-muted hover:text-foreground"
        >
          查看公开站
        </NavLink>
      </header>
      <Outlet />
    </div>
  );
}
