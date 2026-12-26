// One report with a newspaper's structure: nameplate + 报眼 (issue/date box
// with the period dot grid), a band of figures, the front page (lead,
// highlights, section index), one page per section in two columns, flashes,
// neighbouring issues and a colophon. Adapted from AIHOT open-source frontend
// features/report/ReportPaper.tsx (MIT); brand stays AI热点, mention linking
// and related/follow-up citations are absent from the cute contract.
import { useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import type { ReportCitation, ReportDetail } from "@/services/hotspot/types";
import { Badge, SourceAvatar } from "../shell/ui";
import { IconArrowLeft, IconArrowRight, IconArrowUpRight } from "../shell/icons";
import { PaperKicker, formatCount, jumpTo, pad, useShellSafe } from "./shared";
import { Nameplate, type OutlineEntry } from "./ReportShell";
import {
  dailyWindowLabel,
  dateLine,
  dateMark,
  editionLine,
  headline,
  imprintLine,
  kindName,
  metricItems,
  mottoLine,
  neighbourLabel,
  periodGrid,
  reportDateLabel,
  reportPath,
  shortDay,
  type ArchiveEntry,
  type ReportKind,
} from "./reportFormat";

const keyOf = (c: ReportCitation) => c.itemId ?? c.sourceUrl ?? c.title ?? "";
const anchorOf = (c: ReportCitation) => (c.itemId ? `r-${c.itemId}` : null);
const LINK = "inline-flex min-h-7 items-center gap-0.5 font-normal transition-colors hover:text-action";
const WITHDRAWN_ZH = "已撤回，不再展示正文与摘要";
const WITHDRAWN_EN = "This item has been taken down or is now shown differently.";

/* ---------------- Masthead ---------------- */

function IssueDots({
  kind,
  reportKey,
  issueNumber,
  index,
  className = "",
}: {
  kind: ReportKind;
  reportKey: string;
  issueNumber: number;
  index: ArchiveEntry[];
  className?: string;
}) {
  const { english, to } = useShellSafe();
  const grid = periodGrid(kind, reportKey, index, issueNumber, english);
  return (
    <div className={className}>
      <div className="flex items-baseline justify-between text-ui-xs text-foreground-subtle">
        <span className={`font-semibold text-foreground ${english ? "uppercase tracking-[0.08em]" : "tracking-[0.2em]"}`}>
          {grid.title}
        </span>
        <span className="num">{grid.note}</span>
      </div>
      {grid.heads && (
        <div
          className="mt-2 grid text-center text-ui-xs leading-none text-foreground-subtle"
          style={{ gridTemplateColumns: `repeat(${grid.columns}, minmax(0, 1fr))` }}
        >
          {grid.heads.map((h, i) => (
            <span key={i}>{h}</span>
          ))}
        </div>
      )}
      <div className="mt-1.5 grid gap-y-1" style={{ gridTemplateColumns: `repeat(${grid.columns}, minmax(0, 1fr))` }}>
        {grid.cells.map((cell, i) => {
          const dot = (
            <span
              aria-hidden="true"
              className={`block size-[7px] rounded-full ${
                cell.state === "current"
                  ? "bg-action border-2 border-action-bd/30"
                  : cell.state === "issue"
                    ? "bg-foreground-subtle"
                    : cell.state === "none"
                      ? "bg-line-strong"
                      : "bg-transparent"
              }`}
            />
          );
          const cellClass = "flex h-[18px] items-center justify-center";
          if (cell.state === "issue" && cell.key) {
            return (
              <Link
                key={i}
                to={to(reportPath(kind, cell.key))}
                title={cell.label}
                aria-label={cell.label}
                className={`${cellClass} rounded-full transition-colors hover:bg-surface-sunken`}
              >
                {dot}
              </Link>
            );
          }
          return (
            <span key={i} title={cell.label || undefined} className={cellClass}>
              {dot}
            </span>
          );
        })}
      </div>
    </div>
  );
}

function Masthead({ report, index, quiet }: { report: ReportDetail; index: ArchiveEntry[]; quiet: boolean }) {
  const { english, l } = useShellSafe();
  const mark = dateMark(report.kind, report.key, english);
  const windowLabel = report.kind === "daily" ? dailyWindowLabel(report.windowStart, report.windowEnd, english) : null;
  return (
    <header className="pt-5 hs-lg:pt-0">
      <div className="flex items-center justify-between gap-4 text-ui-caption text-foreground-subtle">
        <span className="num">{dateLine(report.kind, report.key, english)}</span>
        <span className={`hidden @min-[640px]:inline ${english ? "uppercase tracking-[0.08em]" : "tracking-normal"}`}>
          {mottoLine(report.kind, english)}
        </span>
        <span>{editionLine(report.kind, english)}</span>
      </div>

      <div className="flex items-stretch justify-between gap-5 py-6 @min-[880px]:gap-10 @min-[880px]:py-8">
        <div className="flex min-w-0 flex-col justify-center">
          <h1 id="report-start" className="scroll-mt-[calc(var(--bar-h)+1.5rem)]">
            <span className="sr-only">
              {l(`AI热点${kindName(report.kind, false)} · ${report.title}`, `AI Hot ${kindName(report.kind, true)} · ${report.title}`)}
            </span>
          </h1>
          <Nameplate
            which={report.kind}
            className="block text-display-2xl @min-[520px]:text-display-2xl @min-[880px]:text-display-2xl @min-[1040px]:text-display-2xl"
          />
          <p
            className={`mt-3 text-ui-xs text-foreground-subtle @min-[880px]:mt-4 @min-[880px]:text-ui-sm ${
              english ? "uppercase tracking-[0.08em]" : "tracking-[0.36em]"
            }`}
          >
            {imprintLine(report.kind, english)}
          </p>
          {windowLabel && <p className="num mt-1.5 text-ui-caption text-foreground-subtle">{windowLabel}</p>}
        </div>
        {/* 报眼: issue and date beside the nameplate, issue calendar on wider paper. */}
        <div className="hs-well flex shrink-0 items-stretch rounded-xl">
          <div className="flex w-[112px] flex-col items-center justify-center px-2 py-3 text-center @min-[880px]:w-[150px] @min-[880px]:py-4">
            <span className={`text-ui-xs text-foreground-subtle ${english ? "uppercase tracking-[0.08em]" : "tracking-[0.2em]"}`}>
              {l(`第 ${report.issueNumber} 期`, `Issue ${report.issueNumber}`)}
            </span>
            <span className="num mt-2 whitespace-nowrap text-display-xl font-black leading-[0.95]  text-foreground @min-[880px]:text-display-4xl">
              {mark.figure}
            </span>
            <span className="mt-2 text-ui-xs text-foreground">{mark.top}</span>
            <span className="text-ui-xs text-foreground-subtle">{mark.bottom}</span>
          </div>
          <IssueDots
            kind={report.kind}
            reportKey={report.key}
            issueNumber={report.issueNumber}
            index={index}
            className="hidden w-[176px] border-l border-line px-4 py-4 @min-[760px]:block @min-[880px]:w-[196px]"
          />
        </div>
      </div>

      {quiet ? (
        <div aria-hidden="true" className="border-t border-line-strong" />
      ) : (
        <div className="flex flex-wrap items-baseline gap-x-8 gap-y-1.5 border-y border-line-strong py-3">
          {metricItems(report.metrics, english).map((m) => (
            <span key={m.unit} className="inline-flex items-baseline gap-1.5 whitespace-nowrap">
              <span className="num text-display-sm font-bold leading-none  text-foreground @min-[880px]:text-display-sm">
                {formatCount(m.value, english)}
              </span>
              <span className="text-ui-caption text-foreground-subtle">{m.unit}</span>
            </span>
          ))}
          <span className="ml-auto whitespace-nowrap text-ui-caption text-foreground-subtle">
            {l(`约 ${report.readingMinutes} 分钟读完`, `${report.readingMinutes} min read`)}
          </span>
        </div>
      )}
    </header>
  );
}

/* ---------------- Stories ---------------- */

function Source({ c, size = 16 }: { c: ReportCitation; size?: number }) {
  const { l } = useShellSafe();
  return (
    <span className="inline-flex min-w-0 items-center gap-1.5">
      <SourceAvatar id={c.sourceId} name={c.sourceName ?? ""} iconUrl={c.sourceIconUrl} size={size} />
      <span className="truncate">{c.sourceName}</span>
      {c.firstParty && <Badge tone="accent">{l("一手", "Official")}</Badge>}
    </span>
  );
}

function Original({ c, className = "" }: { c: ReportCitation; className?: string }) {
  const { l, to } = useShellSafe();
  if (!c.sourceUrl && !c.itemId) return null;
  const label = l(
    `阅读${c.sourceName ?? ""}原文：${c.title ?? ""}`,
    `Read the original from ${c.sourceName ?? ""}: ${c.title ?? ""}`
  );
  if (c.sourceUrl) {
    return (
      <a href={c.sourceUrl} target="_blank" rel="noopener noreferrer" aria-label={label} className={`${LINK} text-ui-sm text-foreground-subtle ${className}`}>
        {l("原文 ", "Original ")}
        <IconArrowUpRight size={12} />
      </a>
    );
  }
  return (
    <Link to={to(`/items/${c.itemId}`)} aria-label={label} className={`${LINK} text-ui-sm text-foreground-subtle ${className}`}>
      {l("站内阅读 ", "Read here ")}
      <IconArrowUpRight size={12} />
    </Link>
  );
}

function Coverage({ c }: { c: ReportCitation }) {
  const { english, to } = useShellSafe();
  if (!c.otherSources) return null;
  const text = english
    ? `Also covered by ${c.otherSources} other ${c.otherSources === 1 ? "source" : "sources"}`
    : `另外 ${c.otherSources} 家也报道了`;
  return c.storyId ? (
    <Link to={to(`/story/${c.storyId}`)} className="shrink-0 text-foreground-subtle transition-colors hover:text-action">
      {text}
    </Link>
  ) : (
    <span className="shrink-0 text-foreground-subtle">{text}</span>
  );
}

function Story({ c, dated, className = "" }: { c: ReportCitation; dated: boolean; className?: string }) {
  const { english, l, to } = useShellSafe();
  return (
    <article id={anchorOf(c) ?? undefined} className={`flex min-w-0 scroll-mt-[calc(var(--bar-h)+1.5rem)] flex-col py-6 ${className}`}>
      <div className="flex items-center gap-2 text-ui-caption text-foreground-subtle">
        <Source c={c} />
        {c.available && <Coverage c={c} />}
        {dated && c.publishedAt && <span className="num ml-auto shrink-0 text-foreground-subtle">{shortDay(c.publishedAt, english)}</span>}
      </div>
      {c.available ? (
        <>
          <h3 className="mt-3 text-ui-xl font-bold leading-[1.5] tracking-[-0.01em] text-foreground [text-wrap:pretty] @min-[880px]:text-ui-xl">
            {c.itemId ? (
              <Link to={to(`/items/${c.itemId}`)} className="transition-colors hover:text-action">
                {c.title}
              </Link>
            ) : (
              c.title
            )}
          </h3>
          {c.summary && (
            <p className={`mt-2 line-clamp-4 text-ui-lg leading-[1.85] text-foreground ${english ? "" : "@min-[560px]:text-justify"}`}>{c.summary}</p>
          )}
          <div className="mt-auto pt-3">
            <Original c={c} />
          </div>
        </>
      ) : (
        <p className="mt-3 text-ui-base leading-relaxed text-foreground-subtle">
          <span className="line-through">{c.title}</span> · {l(WITHDRAWN_ZH, WITHDRAWN_EN)}
        </p>
      )}
    </article>
  );
}

/** Rows of two once wide enough, hairline between and under each row. */
export function Rows<T>({ items, children }: { items: T[]; children: (item: T, cell: string) => ReactNode }) {
  const rows: T[][] = [];
  for (let i = 0; i < items.length; i += 2) rows.push(items.slice(i, i + 2));
  return (
    <div>
      {rows.map((row, r) => (
        <div key={r} className="grid border-b border-line @min-[760px]:grid-cols-2">
          {row.map((item, i) =>
            children(
              item,
              i === 0
                ? "@min-[760px]:pr-10 @min-[1040px]:pr-12"
                : "border-t border-line @min-[760px]:border-l @min-[760px]:border-t-0 @min-[760px]:pl-10 @min-[1040px]:pl-12"
            )
          )}
        </div>
      ))}
    </div>
  );
}

interface Page {
  id: string;
  label: string;
  summary: string | null;
  items: ReportCitation[];
}

function leadStoryOf(report: ReportDetail): ReportCitation | null {
  if (!report.leadItemId) return null;
  return report.sections.flatMap((s) => s.items).find((c) => c.itemId === report.leadItemId && c.available) ?? null;
}

function dekOf(report: ReportDetail, leadStory: ReportCitation | null): string | null {
  return report.kind === "daily" || !leadStory
    ? (report.lead?.leadParagraph ?? leadStory?.summary ?? report.overview)
    : leadStory.summary;
}

/** Sections as pages; a story cited twice appears once, the lead is not repeated. */
function pagesOf(report: ReportDetail, leadStory: ReportCitation | null): Page[] {
  const seen = new Set<string>(leadStory ? [keyOf(leadStory)] : []);
  return report.sections
    .map((s, i) => ({
      id: s.key ? `s-${s.key}` : `s-${i + 1}`,
      label: s.label,
      summary: s.summary,
      items: s.items.filter((c) => {
        const k = keyOf(c);
        if (seen.has(k)) return false;
        seen.add(k);
        return true;
      }),
    }))
    .filter((p) => p.items.length > 0);
}

/* ---------------- Front page ---------------- */

function LeadPicture({
  cover,
  onError,
  className = "",
}: {
  cover: NonNullable<ReportDetail["cover"]>;
  onError: () => void;
  className?: string;
}) {
  const { l } = useShellSafe();
  const ratio = cover.width && cover.height ? cover.width / cover.height : 16 / 9;
  const shown = ratio >= 1.25 ? Math.min(2, Math.max(1.6, ratio)) : Math.max(0.8, ratio);
  return (
    <figure className={className}>
      <div className="hs-well overflow-hidden rounded-xl" style={{ aspectRatio: shown }}>
        <img
          src={cover.url}
          width={cover.width ?? undefined}
          height={cover.height ?? undefined}
          alt=""
          loading="eager"
          decoding="async"
          onError={onError}
          className="size-full object-cover"
        />
      </div>
      {cover.caption && (
        <figcaption className="mt-2.5 line-clamp-2 text-ui-sm leading-[1.6] text-foreground-subtle">
          {l(`图 · ${cover.caption}`, `Image · ${cover.caption}`)}
        </figcaption>
      )}
    </figure>
  );
}

function Overview({ text }: { text: string }) {
  const { english, l } = useShellSafe();
  return (
    <section aria-label={l("本期导读", "Overview")} className="border-b border-line py-7 @min-[880px]:py-9">
      <PaperKicker>{l("本期导读", "Overview")}</PaperKicker>
      <p className={`mt-4 max-w-[var(--container-reading)] text-ui-lg leading-[1.9] text-foreground @min-[880px]:text-ui-lg ${english ? "" : "@min-[560px]:text-justify"}`}>
        {text}
      </p>
    </section>
  );
}

function FrontPage({
  report,
  pages,
  leadStory,
  count,
}: {
  report: ReportDetail;
  pages: Page[];
  leadStory: ReportCitation | null;
  count: number;
}) {
  const { english, l, to } = useShellSafe();
  const daily = report.kind === "daily";
  const byEvent = daily || !!leadStory;
  const [broken, setBroken] = useState<string | null>(null);
  const cover = report.cover && report.cover.url !== broken ? report.cover : null;
  const wide = !cover?.width || !cover.height || cover.width / cover.height >= 1.25;
  const title = report.lead?.title ?? leadStory?.title ?? headline(report.kind, report.key, count, english);
  const dek = dekOf(report, leadStory);
  const highlights = report.highlights.filter((h) => !leadStory || keyOf(h) !== keyOf(leadStory)).slice(0, 3);
  const inPage = new Set(pages.flatMap((p) => p.items.map((c) => c.itemId)).filter(Boolean));
  const period = daily ? l("今日", "Today's") : report.kind === "weekly" ? l("本周", "This week's") : l("本月", "This month's");
  const index = [
    ...pages.map((p) => ({ id: p.id, label: p.label, n: english ? `${p.items.length}` : `${p.items.length} 件` })),
    ...(report.flashes.length > 0
      ? [{ id: "s-flash", label: l("快讯", "Briefs"), n: english ? `${report.flashes.length}` : `${report.flashes.length} 条` }]
      : []),
  ];

  return (
    <section aria-label={l("头版", "Front page")} className="grid @min-[880px]:grid-cols-[minmax(0,1fr)_300px] @min-[1040px]:grid-cols-[minmax(0,1fr)_340px]">
      <div
        id={leadStory ? (anchorOf(leadStory) ?? undefined) : undefined}
        className="flex min-w-0 scroll-mt-[calc(var(--bar-h)+1.5rem)] flex-col py-7 @min-[880px]:border-r @min-[880px]:border-line @min-[880px]:py-10 @min-[880px]:pr-10"
      >
        <PaperKicker>{byEvent ? l("头条", "Lead story") : l("本期导读", "Overview")}</PaperKicker>
        {cover && wide && <LeadPicture cover={cover} onError={() => setBroken(cover.url)} className="order-2 mt-5 @min-[560px]:order-1" />}
        <h2 className="order-1 mt-4 text-display-md font-black leading-[1.28]  text-foreground [text-wrap:balance] @min-[520px]:text-display-xl @min-[560px]:order-2 @min-[1040px]:text-display-4xl @min-[1040px]:leading-[1.22]">
          {leadStory?.itemId ? (
            <Link to={to(`/items/${leadStory.itemId}`)} className="transition-colors hover:text-action">
              {title}
            </Link>
          ) : (
            title
          )}
        </h2>
        {dek && (
          <div className={cover && !wide ? "order-3 mt-6 grid gap-6 @min-[640px]:grid-cols-[minmax(0,1fr)_minmax(0,38%)] @min-[880px]:mt-7" : "order-3"}>
            <p
              className={`text-ui-lg leading-[1.9] text-foreground @min-[880px]:text-ui-lg ${
                cover && !wide ? "" : `mt-6 @min-[880px]:mt-7 ${english ? "" : "@min-[560px]:text-justify"}`
              }`}
            >
              {dek}
            </p>
            {cover && !wide && <LeadPicture cover={cover} onError={() => setBroken(cover.url)} />}
          </div>
        )}
        {leadStory && (
          <div className="order-4 mt-5 flex flex-wrap items-center gap-x-4 gap-y-1 text-ui-sm text-foreground-subtle">
            <Source c={leadStory} size={18} />
            <Coverage c={leadStory} />
            <Original c={leadStory} />
          </div>
        )}
      </div>

      <aside className="min-w-0 border-t border-line py-7 @min-[880px]:border-t-0 @min-[880px]:py-10 @min-[880px]:pl-8">
        {highlights.length > 0 && (
          <>
            <PaperKicker>{english ? `${period} highlights` : `${period}看点`}</PaperKicker>
            <ol className="mt-2">
              {highlights.map((h, i) => {
                const anchor = anchorOf(h);
                if (!h.available) {
                  return (
                    <li key={keyOf(h)} className="flex gap-3.5 border-b border-line py-4">
                      <span className="num w-6 shrink-0 text-display-sm font-black leading-[0.95]  text-foreground-subtle">{i + 1}</span>
                      <span className="min-w-0 text-ui-caption leading-[1.55] text-foreground-subtle">
                        <span className="line-through">{h.title}</span>
                        <span className="mt-1 block text-ui-caption">{l(WITHDRAWN_ZH, WITHDRAWN_EN)}</span>
                      </span>
                    </li>
                  );
                }
                const inner = (
                  <>
                    <span className="num w-6 shrink-0 text-display-sm font-black leading-[0.95]  text-action">{i + 1}</span>
                    <span className="min-w-0">
                      <span className="block text-ui-lg font-bold leading-[1.55] text-foreground transition-colors group-hover:text-action">{h.title}</span>
                      <span className="mt-1.5 block truncate text-ui-caption text-foreground-subtle">{h.sourceName}</span>
                    </span>
                  </>
                );
                const cls = "group flex gap-3.5 border-b border-line py-4";
                return (
                  <li key={keyOf(h)}>
                    {anchor && inPage.has(h.itemId) ? (
                      <button type="button" onClick={() => jumpTo(anchor)} className={`${cls} w-full text-left`}>
                        {inner}
                      </button>
                    ) : h.itemId ? (
                      <Link to={to(`/items/${h.itemId}`)} className={cls}>
                        {inner}
                      </Link>
                    ) : h.sourceUrl ? (
                      <a href={h.sourceUrl} target="_blank" rel="noopener noreferrer" className={cls}>
                        {inner}
                      </a>
                    ) : (
                      <span className={cls}>{inner}</span>
                    )}
                  </li>
                );
              })}
            </ol>
          </>
        )}
        {index.length > 0 && (
          <nav aria-label={l("本期版面", "Sections")} className={highlights.length > 0 ? "mt-8" : ""}>
            <PaperKicker>{l("本期版面", "Sections")}</PaperKicker>
            <ol className="mt-3">
              {index.map((p, i) => (
                <li key={p.id}>
                  <button type="button" onClick={() => jumpTo(p.id)} className="group flex w-full items-baseline gap-2 py-1.5 text-left text-ui-caption">
                    <span className="num w-7 shrink-0 text-ui-base font-bold text-foreground">{pad(i + 1)}</span>
                    <span className="min-w-0 flex-1 truncate text-foreground transition-colors group-hover:text-action">{p.label}</span>
                    <span className="num shrink-0 text-ui-caption text-foreground-subtle">{p.n}</span>
                  </button>
                </li>
              ))}
            </ol>
          </nav>
        )}
      </aside>
    </section>
  );
}

function QuietFront({ lead }: { lead: NonNullable<ReportDetail["lead"]> }) {
  return (
    <section className="pt-10 @min-[880px]:pt-16">
      <h2 className="text-display-md font-black leading-[1.28]  text-foreground [text-wrap:balance] @min-[520px]:text-display-xl @min-[1040px]:text-display-4xl @min-[1040px]:leading-[1.22]">
        {lead.title}
      </h2>
      {lead.leadParagraph && (
        <p className="mt-6 max-w-[var(--container-reading)] text-ui-lg leading-[1.9] text-foreground @min-[880px]:mt-7 @min-[880px]:text-ui-lg">{lead.leadParagraph}</p>
      )}
    </section>
  );
}

/** A page of the report: its number in the accent beside its name. */
export function SectionPage({ id, no, label, children }: { id: string; no?: number; label: string; children: ReactNode }) {
  return (
    <section id={id} aria-labelledby={`${id}-t`} className="scroll-mt-[calc(var(--bar-h)+1.5rem)] pt-12 @min-[880px]:pt-16">
      <header className="flex items-baseline gap-3 border-b border-line-strong pb-3 @min-[880px]:gap-4">
        {no !== undefined && (
          <span className="num text-display-sm font-black leading-none  text-action @min-[880px]:text-display-md">{pad(no)}</span>
        )}
        <h2 id={`${id}-t`} className="min-w-0 text-display-sm font-black leading-[1.25]  text-foreground @min-[880px]:text-display-sm">
          {label}
        </h2>
      </header>
      {children}
    </section>
  );
}

const COLUMNS = "@min-[760px]:columns-2 @min-[760px]:gap-x-12 @min-[760px]:[column-rule:1px_solid_var(--line)]";

function Neighbours({ report, index }: { report: ReportDetail; index: ArchiveEntry[] }) {
  const { english, l, to } = useShellSafe();
  const titleOf = (key: string) =>
    index.find((e) => e.key === key)?.title ??
    (english ? `AI Hot ${kindName(report.kind, true)} · ${key}` : `AI热点${kindName(report.kind, false)} · ${key}`);
  const cell = "group flex min-w-0 flex-col py-6";
  const title =
    "mt-2.5 line-clamp-2 text-ui-lg font-bold leading-[1.5] text-foreground transition-colors group-hover:text-action @min-[880px]:text-ui-xl";
  return (
    <nav aria-label={l("前后各期", "Previous and next issues")} className="mt-16 grid grid-cols-2 border-y border-line-strong">
      {report.prev ? (
        <Link to={to(reportPath(report.kind, report.prev))} className={`${cell} pr-5 @min-[880px]:pr-10`}>
          <span className="inline-flex items-center gap-1 text-ui-caption text-foreground-subtle">
            <IconArrowLeft size={13} /> {neighbourLabel(report.kind, report.prev, "prev", english)}
          </span>
          <span className={title}>{titleOf(report.prev)}</span>
        </Link>
      ) : (
        <span />
      )}
      {report.next ? (
        <Link to={to(reportPath(report.kind, report.next))} className={`${cell} items-end border-l border-line pl-5 text-right @min-[880px]:pl-10`}>
          <span className="inline-flex items-center gap-1 text-ui-caption text-foreground-subtle">
            {neighbourLabel(report.kind, report.next, "next", english)} <IconArrowRight size={13} />
          </span>
          <span className={title}>{titleOf(report.next)}</span>
        </Link>
      ) : (
        <span className="border-l border-line" />
      )}
    </nav>
  );
}

function History({ report, index }: { report: ReportDetail; index: ArchiveEntry[] }) {
  const { english, l, to } = useShellSafe();
  const others = index.filter((e) => e.key !== report.key);
  if (others.length === 0) return null;
  return (
    <section id="report-history" className="scroll-mt-[calc(var(--bar-h)+1.5rem)] pt-12">
      <PaperKicker>{l(`往期${kindName(report.kind, false)}`, "Past issues")}</PaperKicker>
      <ul className="mt-3">
        {others.map((e) => (
          <li key={e.key}>
            <Link to={to(reportPath(report.kind, e.key))} className="group flex items-baseline gap-4 border-b border-line py-3">
              <span className="num w-[108px] shrink-0 text-ui-sm text-foreground-subtle">{reportDateLabel(report.kind, e.key, english)}</span>
              <span className="min-w-0 flex-1 truncate text-ui-base text-foreground transition-colors group-hover:text-action">
                {e.title ?? (english ? `AI Hot ${kindName(report.kind, true)} · ${e.key}` : `AI热点${kindName(report.kind, false)} · ${e.key}`)}
              </span>
            </Link>
          </li>
        ))}
      </ul>
    </section>
  );
}

/** The issue's pages for the outline sheet. */
export function reportOutline(report: ReportDetail, english: boolean): OutlineEntry[] {
  const pages = pagesOf(report, leadStoryOf(report));
  if (pages.length === 0 && report.flashes.length === 0) return [];
  const unit = (n: number) => (english ? `${n}` : `${n} 件`);
  return [
    { id: "report-start", text: english ? "Front page" : "头版", mark: "" },
    ...pages.map((p, i) => ({ id: p.id, text: p.label, mark: pad(i + 1), note: unit(p.items.length) })),
    ...(report.flashes.length > 0
      ? [{ id: "s-flash", text: english ? "Briefs" : "快讯", mark: pad(pages.length + 1), note: english ? `${report.flashes.length}` : `${report.flashes.length} 条` }]
      : []),
  ];
}

export default function ReportView({
  report,
  kind,
  index = [],
}: {
  report: ReportDetail;
  kind: ReportKind;
  index?: ArchiveEntry[];
}) {
  const { english, l, to } = useShellSafe();
  const daily = kind === "daily";
  const leadStory = leadStoryOf(report);
  const pages = pagesOf(report, leadStory);
  const count = pages.reduce((sum, p) => sum + p.items.length, 0) + (leadStory ? 1 : 0);
  const quiet = count === 0 && report.flashes.length === 0;
  return (
    <article className="@container [overflow-wrap:anywhere]">
      <Masthead report={report} index={index} quiet={quiet} />
      {quiet ? (
        report.lead && <QuietFront lead={report.lead} />
      ) : (
        <>
          {!daily && leadStory && report.overview && <Overview text={report.overview} />}
          <FrontPage report={report} pages={pages} leadStory={leadStory} count={count} />
        </>
      )}

      {pages.map((p, i) => (
        <SectionPage key={p.id} id={p.id} no={i + 1} label={p.label}>
          {p.summary && (
            <p className={`border-b border-line py-5 text-ui-base leading-[1.9] text-foreground ${english ? "" : "@min-[560px]:text-justify"}`}>
              <span className="mr-2 font-semibold text-action">{l("本版导读", "In this section")}</span>
              {p.summary}
            </p>
          )}
          <Rows items={p.items}>{(c, cell) => <Story key={`${p.id}-${keyOf(c)}`} c={c} dated={!daily} className={cell} />}</Rows>
        </SectionPage>
      ))}

      {report.flashes.length > 0 && (
        <SectionPage id="s-flash" no={pages.length + 1} label={l("快讯", "Briefs")}>
          <ul className={`${COLUMNS} @min-[1040px]:columns-3`}>
            {report.flashes.map((f, i) => (
              <li key={`${keyOf(f)}-${i}`} className="flex break-inside-avoid gap-2.5 border-b border-line py-3 text-ui-base leading-[1.65]">
                <span className="mt-[9px] size-1.5 shrink-0 rounded-full bg-action" aria-hidden="true" />
                <span className="min-w-0">
                  {!f.available ? (
                    <span className="text-foreground-subtle">
                      <span className="line-through">{f.title}</span>
                      <span className="ml-2 text-ui-caption">{l(WITHDRAWN_ZH, WITHDRAWN_EN)}</span>
                    </span>
                  ) : f.itemId ? (
                    <Link to={to(`/items/${f.itemId}`)} className="text-foreground transition-colors hover:text-action">
                      {f.title}
                    </Link>
                  ) : (
                    <span className="text-foreground">{f.title}</span>
                  )}
                  {f.available && <span className="ml-2 text-ui-caption text-foreground-subtle">{f.sourceName}</span>}
                </span>
              </li>
            ))}
          </ul>
        </SectionPage>
      )}

      <Neighbours report={report} index={index} />
      {!daily && <History report={report} index={index} />}
      <footer className="py-10 text-center">
        <div className={`text-ui-caption font-semibold text-foreground-subtle ${english ? "uppercase tracking-[0.08em]" : "tracking-[0.6em]"}`}>
          {l("（本期完）", "— End of issue —")}
        </div>
        <p className="mt-3 text-ui-caption text-foreground-subtle">
          {english
            ? `AI Hot ${kindName(kind, true)} is ${daily ? "compiled" : "summarized"} automatically from public reporting, with every item linked to its source · `
            : `AI热点${kindName(kind, false)}根据公开报道自动${daily ? "整理" : "汇总"}，每条都附原文 · `}
          {daily ? (
            <Link to={to("/daily/archive")} className="font-normal text-foreground-subtle transition-colors hover:text-action">
              {l("日报合订本", "Daily archive")}
            </Link>
          ) : (
            <button type="button" onClick={() => jumpTo("report-history")} className="font-normal text-foreground-subtle transition-colors hover:text-action">
              {l(`往期${kindName(kind, false)}`, "Past issues")}
            </button>
          )}
        </p>
      </footer>
    </article>
  );
}
