// Report page frame: archive column on wide desktops, kind switch + recent
// issues on phones, issue outline sheet. Adapted from AIHOT open-source
// frontend features/report/ReportLayout.tsx + ReportNav.tsx + Nameplate.tsx
// (MIT); the nameplate is set in type with the AI热点 brand.
import { useEffect, useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import { BarButton, PhoneBar, type BackTarget } from "../shell/shell";
import { PillTabs, Sheet } from "../shell/ui";
import { IconChevronRight, IconList } from "../shell/icons";
import { jumpTo, todayBeijing, useShellSafe } from "./shared";
import {
  KINDS,
  KIND_PATH,
  archiveMark,
  kindName,
  recentIssues,
  reportPath,
  type ArchiveEntry,
  type ArchiveGroup,
  type ReportKind,
} from "./reportFormat";

/** Newspaper nameplate set in heavy type: subject in accent, kind in ink. */
export function Nameplate({
  which,
  className = "",
}: {
  which: ReportKind | "archive";
  className?: string;
}) {
  const { english } = useShellSafe();
  const parts: Array<{ text: string; accent: boolean }> = english
    ? which === "archive"
      ? [
          { text: "DAILY", accent: false },
          { text: "ARCHIVE", accent: true },
        ]
      : [
          { text: "AI", accent: true },
          { text: { daily: "DAILY", weekly: "WEEKLY", monthly: "MONTHLY" }[which], accent: false },
        ]
    : which === "archive"
      ? [
          { text: "日报", accent: false },
          { text: "合订本", accent: true },
        ]
      : [
          { text: "AI", accent: true },
          { text: kindName(which, false), accent: false },
        ];
  return (
    <span
      aria-hidden="true"
      className={`font-black leading-none  ${english ? "uppercase" : ""} ${className}`}
    >
      {parts.map((p, i) => (
        <span key={p.text} className={p.accent ? "text-action" : "text-foreground"}>
          {i > 0 && english ? ` ${p.text}` : p.text}
        </span>
      ))}
    </span>
  );
}

/** 日报 / 周报 / 月报 pill switch. */
export function KindSwitch({
  kind,
  phone = false,
  layoutId = phone ? "report-kind-phone" : "report-kind",
}: {
  kind: ReportKind;
  phone?: boolean;
  layoutId?: string;
}) {
  const { english, l, to } = useShellSafe();
  return (
    <PillTabs
      fill={!phone}
      size={phone ? "sm" : "md"}
      layoutId={layoutId}
      label={l("切换日报、周报、月报", "Switch between daily, weekly and monthly")}
      active={kind}
      items={KINDS.map((k) => ({ key: k, label: kindName(k, english), to: to(KIND_PATH[k]) }))}
    />
  );
}

/** Wide-desktop archive column: every issue of this kind, grouped. */
function ArchiveColumn({
  kind,
  groups,
  current,
}: {
  kind: ReportKind;
  groups: ArchiveGroup[];
  current: string | null;
}) {
  const { english, l, to } = useShellSafe();
  const openId = groups.find((g) => g.entries.some((e) => e.key === current))?.id ?? groups[0]?.id;
  return (
    <aside className="sticky top-0 hidden h-dvh shrink-0 flex-col border-r border-line/60 bg-background-alt w-[248px] pl-4 pr-3 hs-side:flex">
      <div className="pb-4 pt-8">
        <KindSwitch kind={kind} />
      </div>
      <div
        className={`border-b border-line-strong pb-2 pl-1 text-ui-xs font-semibold text-foreground ${
          english ? "uppercase tracking-[0.08em]" : "tracking-normal"
        }`}
      >
        {l("往期", "Past issues")}
      </div>
      <nav
        aria-label={l(`${kindName(kind, false)}历史`, `Past ${kindName(kind, true).toLowerCase()} issues`)}
        className="scrollbar-thin -mr-3 flex-1 overflow-y-auto pb-6 pr-3"
      >
        {groups.map((g) => (
          <ArchiveSection key={g.id} g={g} kind={kind} current={current} initiallyOpen={g.id === openId} />
        ))}
      </nav>
      {kind === "daily" && (
        <Link
          to={to("/daily/archive")}
          className="flex h-12 shrink-0 items-center justify-between border-t border-line pl-1 pr-1.5 text-ui-sm font-normal text-foreground transition-colors hover:text-action"
        >
          {l("日报合订本 ", "Daily archive ")}
          <IconChevronRight size={14} />
        </Link>
      )}
    </aside>
  );
}

/** Closed daily months may keep only keys; titles load when opened. */
function ArchiveSection({
  g,
  kind,
  current,
  initiallyOpen,
}: {
  g: ArchiveGroup;
  kind: ReportKind;
  current: string | null;
  initiallyOpen: boolean;
}) {
  const { english, l, to } = useShellSafe();
  const [open, setOpen] = useState(initiallyOpen);
  useEffect(() => setOpen(initiallyOpen), [initiallyOpen]);
  const [loaded, setLoaded] = useState<ArchiveEntry[] | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    if (!open || loaded || kind !== "daily" || !g.entries.some((e) => e.title === undefined)) return;
    setFailed(false);
    const controller = new AbortController();
    hotspotPublicApi
      .reportMonth(g.id, controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setLoaded(data.items);
      })
      .catch(() => {
        if (!controller.signal.aborted) setFailed(true);
      });
    return () => controller.abort();
  }, [open, kind, g.id, g.entries, loaded]);
  const entries = loaded ?? g.entries;
  return (
    <details
      open={open}
      onToggle={(event) => setOpen(event.currentTarget.open)}
      className="disclosure group/month border-b border-line"
    >
      <summary className="flex h-11 cursor-pointer items-center gap-1.5 pl-1 pr-1.5 text-ui-caption text-foreground transition-colors hover:text-action">
        <IconChevronRight size={14} className="text-foreground-subtle hs-turn group-open/month:rotate-90" />
        <span className="flex-1 font-semibold">{g.label}</span>
        <span className="num text-ui-xs text-foreground-subtle">{g.entries.length}</span>
      </summary>
      <ul className="space-y-0.5 pb-3">
        {entries.map((e) => {
          const on = e.key === current;
          const mark = archiveMark(kind, e.key, english);
          return (
            <li key={e.key}>
              <Link
                to={to(reportPath(kind, e.key))}
                aria-current={on ? "page" : undefined}
                title={e.title ?? undefined}
                className={`group flex gap-3 rounded-md py-2.5 pl-2.5 pr-2 transition-colors ${
                  on ? "bg-action-soft" : "hover:bg-surface-sunken"
                }`}
              >
                <span className="flex w-8 shrink-0 flex-col items-center">
                  <span
                    className={`num text-ui-xl font-black leading-none  ${
                      on ? "text-action" : "text-foreground"
                    }`}
                  >
                    {mark.big}
                  </span>
                  {mark.small && (
                    <span className="mt-1 whitespace-nowrap text-ui-xs leading-none text-foreground-subtle">
                      {mark.small}
                    </span>
                  )}
                </span>
                {e.title === undefined && kind === "daily" && !loaded && !failed ? (
                  <span
                    className="flex min-w-0 flex-1 flex-col gap-1.5 py-0.5"
                    aria-label={`${kindName(kind, english)} ${e.key}`}
                  >
                    <span className="skeleton h-3 w-full" />
                    <span className="skeleton h-3 w-2/3" />
                  </span>
                ) : (
                  <span
                    className={`line-clamp-2 min-w-0 text-ui-sm leading-[18px] transition-colors ${
                      loaded ? "anim-fade-in" : ""
                    } ${on ? "font-semibold text-foreground" : "text-foreground group-hover:text-foreground"}`}
                  >
                    {e.title ?? `${kindName(kind, english)} ${e.key}`}
                  </span>
                )}
              </Link>
            </li>
          );
        })}
      </ul>
      {kind === "daily" && !open && (
        <span className="sr-only">{l("查看完整日报归档", "See the full daily archive")}</span>
      )}
    </details>
  );
}

/** Phones under the bar, narrow desktops above the paper: three latest issues + a way back. */
function ReportPhoneNav({
  kind,
  groups,
  current,
}: {
  kind: ReportKind;
  groups: ArchiveGroup[];
  current: string | null;
}) {
  const { english, l, to } = useShellSafe();
  const recent = recentIssues(kind, groups, todayBeijing(), english);
  const chip = "inline-flex h-11 shrink-0 items-center rounded-full border px-4 text-ui-caption transition-colors";
  if (recent.length === 0) return null;
  const total = groups.reduce((sum, g) => sum + g.entries.length, 0);
  return (
    <nav
      aria-label={l(`最近的${kindName(kind, false)}`, "Recent issues")}
      className="scrollbar-none hs-bleed flex gap-2 overflow-x-auto pb-1 pt-1.5 hs-lg:mx-0 hs-lg:w-full hs-lg:max-w-[var(--container-content)] hs-lg:px-0 hs-lg:pb-4 hs-lg:pt-3 hs-side:hidden"
    >
      {recent.map((e) => {
        const on = e.key === current;
        return (
          <Link
            key={e.key}
            to={to(reportPath(kind, e.key))}
            aria-current={on ? "page" : undefined}
            className={`${chip} ${
              on
                ? "border-ink bg-foreground font-semibold text-background-alt"
                : "border-line-strong bg-card text-foreground active:bg-surface-sunken"
            }`}
          >
            {e.label}
          </Link>
        );
      })}
      {total > 3 &&
        (kind === "daily" ? (
          <Link
            to={to("/daily/archive")}
            className={`${chip} border-line-strong bg-card text-foreground active:bg-surface-sunken`}
          >
            {l("更早", "Earlier")}
          </Link>
        ) : (
          <button
            type="button"
            onClick={() => jumpTo("report-history")}
            className={`${chip} border-line-strong bg-card text-foreground active:bg-surface-sunken`}
          >
            {l("更早", "Earlier")}
          </button>
        ))}
    </nav>
  );
}

export interface OutlineEntry {
  id: string;
  text: string;
  mark: string;
  note?: string;
}

function OutlineSheet({
  open,
  onClose,
  outline,
}: {
  open: boolean;
  onClose: () => void;
  outline: OutlineEntry[];
}) {
  const { l } = useShellSafe();
  return (
    <Sheet open={open} onClose={onClose} title={l("本期目录", "In this issue")}>
      <ol className="px-3 pb-4">
        {outline.map((o) => (
          <li key={o.id}>
            <button
              type="button"
              onClick={() => {
                onClose();
                jumpTo(o.id);
              }}
              className="flex w-full items-baseline gap-3 rounded-md px-2 py-2.5 text-left transition-colors hover:bg-surface-sunken"
            >
              <span className="num w-7 shrink-0 text-ui-base font-bold text-action">{o.mark}</span>
              <span className="min-w-0 flex-1 truncate text-ui-base text-foreground">{o.text}</span>
              {o.note && <span className="num shrink-0 text-ui-caption text-foreground-subtle">{o.note}</span>}
            </button>
          </li>
        ))}
      </ol>
    </Sheet>
  );
}

/**
 * Report pages sit beside their own archive column (desktop from hs-side),
 * flush against the site sidebar; phones get the kind switch in the bar and
 * recent issues under it. The archive page gets a back bar instead.
 */
export function ReportShell({
  kind,
  groups,
  current,
  outline = [],
  back,
  title,
  children,
}: {
  kind: ReportKind;
  groups: ArchiveGroup[];
  current: string | null;
  outline?: OutlineEntry[];
  back?: BackTarget;
  title?: string;
  children: ReactNode;
}) {
  const { l } = useShellSafe();
  const [outlineOpen, setOutlineOpen] = useState(false);
  return (
    <div className="report-shell hs-lg:-mx-5 hs-lg:-mb-[72px] hs-lg:-mt-6 hs-lg:flex hs-lg:min-h-dvh hs-wide:-mx-7">
      <ArchiveColumn kind={kind} groups={groups} current={current} />
      <div className="min-w-0 flex-1 pb-6 hs-lg:flex hs-lg:flex-col hs-lg:items-center hs-lg:px-10 hs-lg:pb-16 hs-lg:pt-9">
        {back ? (
          <PhoneBar back={back} title={title} />
        ) : (
          <>
            <PhoneBar
              center={<KindSwitch kind={kind} phone />}
              actions={
                outline.length > 0 && (
                  <BarButton label={l("本期目录", "In this issue")} onClick={() => setOutlineOpen(true)}>
                    <IconList size={21} />
                  </BarButton>
                )
              }
            />
            <div className="hidden w-full max-w-[var(--container-content)] items-center justify-between gap-4 hs-lg:flex hs-side:hidden">
              <KindSwitch kind={kind} phone layoutId="report-kind-narrow" />
              {outline.length > 0 && (
                <button
                  type="button"
                  onClick={() => setOutlineOpen(true)}
                  className="inline-flex h-9 items-center gap-1.5 rounded-full px-3 text-ui-caption font-normal text-foreground-subtle transition-colors hover:bg-surface-sunken hover:text-foreground"
                >
                  <IconList size={16} />
                  {l(" 本期目录", " In this issue")}
                </button>
              )}
            </div>
            <ReportPhoneNav kind={kind} groups={groups} current={current} />
            {outline.length > 0 && (
              <OutlineSheet open={outlineOpen} onClose={() => setOutlineOpen(false)} outline={outline} />
            )}
          </>
        )}
        <div className="w-full hs-lg:max-w-[var(--container-content)]">{children}</div>
      </div>
    </div>
  );
}
