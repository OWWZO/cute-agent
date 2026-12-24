import { Link } from "react-router-dom";
import { buildHotspotItemPath, buildHotspotStoryPath } from "@/router/routes";
import type { ReportCitation, ReportDetail } from "@/services/hotspot/types";
import { Pill, formatDateTime } from "../components";

function Citation({ citation }: { citation: ReportCitation }) {
  if (!citation.available) {
    return (
      <div className="rounded-xl border border-dashed border-card-border px-3 py-2.5 text-ui-sm text-foreground-subtlest">
        <span className="line-through">{citation.title ?? "已撤回内容"}</span>
        <span className="ml-2">已撤回，不再展示正文与摘要</span>
      </div>
    );
  }
  return (
    <div className="rounded-xl bg-surface-sunken px-3 py-2.5">
      <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
        <span className="font-semibold">{citation.sourceName}</span>
        {citation.firstParty ? <Pill tone="accent">第一方</Pill> : null}
        {citation.publishedAt ? <span>{formatDateTime(citation.publishedAt)}</span> : null}
      </div>
      {citation.itemId ? (
        <Link
          to={buildHotspotItemPath(citation.itemId)}
          className="mt-1 block text-ui-base font-semibold text-foreground hover:text-action"
        >
          {citation.title}
        </Link>
      ) : (
        <p className="mt-1 text-ui-base font-semibold text-foreground">{citation.title}</p>
      )}
      {citation.summary ? (
        <p className="mt-1 text-ui-sm leading-relaxed text-foreground-subtle">
          {citation.summary}
        </p>
      ) : null}
      {citation.storyId ? (
        <Link
          to={buildHotspotStoryPath(citation.storyId)}
          className="mt-1 inline-block text-ui-sm text-action hover:underline"
        >
          查看事件
        </Link>
      ) : null}
    </div>
  );
}

const KIND_LABEL: Record<string, string> = {
  daily: "日报",
  weekly: "周报",
  monthly: "月报",
};

export default function ReportView({
  report,
  kind,
}: {
  report: ReportDetail;
  kind: "daily" | "weekly" | "monthly";
}) {
  return (
    <article className="space-y-5">
      <header className="rounded-3xl border border-card-border bg-surface px-5 py-7 sm:px-8">
        {report.cover ? (
          <img
            src={report.cover.url}
            alt={report.cover.caption ?? report.title}
            className="mb-5 aspect-[1200/630] w-full rounded-xl object-cover"
          />
        ) : null}
        <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
          <Pill tone="accent">{KIND_LABEL[kind]}</Pill>
          <span>第 {report.issueNumber} 期</span>
          <span>·</span>
          <span>{formatDateTime(report.generatedAt)}</span>
          <span>·</span>
          <span>约 {report.readingMinutes} 分钟读完</span>
        </div>
        <h1 className="mt-3 text-display-md font-semibold leading-tight text-foreground">
          {report.title}
        </h1>
        {report.lead ? (
          <div className="mt-4 rounded-xl bg-surface-sunken px-4 py-3">
            <p className="text-ui-base font-semibold text-foreground">{report.lead.title}</p>
            {report.lead.leadParagraph ? (
              <p className="mt-1 text-ui-base leading-relaxed text-foreground-subtle">
                {report.lead.leadParagraph}
              </p>
            ) : null}
          </div>
        ) : null}
        {report.overview ? (
          <p className="mt-4 whitespace-pre-line text-ui-base leading-relaxed text-foreground-subtle">
            {report.overview}
          </p>
        ) : null}
      </header>

      {report.highlights.length > 0 ? (
        <section className="rounded-xl border border-card-border bg-surface p-5 sm:p-6">
          <h2 className="text-display-sm font-semibold text-foreground">重点推荐</h2>
          <div className="mt-3 space-y-2.5">
            {report.highlights.map((citation, index) => (
              <Citation key={citation.itemId ?? `${index}-${citation.title}`} citation={citation} />
            ))}
          </div>
        </section>
      ) : null}

      {report.sections.map((section, index) => (
        <section
          key={section.key ?? `${index}-${section.label}`}
          className="rounded-xl border border-card-border bg-surface p-5 sm:p-6"
        >
          <h2 className="text-display-sm font-semibold text-foreground">{section.label}</h2>
          {section.summary ? (
            <p className="mt-1 text-ui-base leading-relaxed text-foreground-subtle">
              {section.summary}
            </p>
          ) : null}
          <div className="mt-3 space-y-2.5">
            {section.items.map((citation, itemIndex) => (
              <Citation
                key={citation.itemId ?? `${itemIndex}-${citation.title}`}
                citation={citation}
              />
            ))}
          </div>
        </section>
      ))}

      {report.flashes.length > 0 ? (
        <section className="rounded-xl border border-card-border bg-surface p-5 sm:p-6">
          <h2 className="text-display-sm font-semibold text-foreground">快讯</h2>
          <div className="mt-3 space-y-2">
            {report.flashes.map((citation, index) => (
              <Citation key={citation.itemId ?? `${index}-${citation.title}`} citation={citation} />
            ))}
          </div>
        </section>
      ) : null}
    </article>
  );
}
