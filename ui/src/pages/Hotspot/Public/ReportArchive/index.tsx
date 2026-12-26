// Daily archive （合订本）. Adapted from AIHOT routes/daily-archive.tsx (MIT).
import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ReportIndexResponse } from "@/services/hotspot/types";
import { EmptyState } from "../shell/ui";
import { Rows, SectionPage } from "../Reports/ReportView";
import { Nameplate, ReportShell } from "../Reports/ReportShell";
import { ErrorState, LoadingState, formatCount, useShellSafe, weekdayShort } from "../Reports/shared";
import { archiveGroups, entriesUnit } from "../Reports/reportFormat";
import { applySeo } from "../seo";

export default function ReportArchive() {
  const { english, l, to } = useShellSafe();
  const [data, setData] = useState<ReportIndexResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setData(await hotspotPublicApi.reportIndex("daily", signal));
    } catch (err) {
      if (signal?.aborted) return;
      setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
    } finally {
      if (!signal?.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    applySeo({
      title: l("日报 · 历史存档", "Daily · Archive"),
      description: l("AI热点历史日报，按日期归档。", "Past issues of the AI Hot Daily, archived by date."),
      path: to("/daily/archive"),
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [l, load, to]);

  const months = archiveGroups("daily", data?.items ?? [], english);
  const issues = data?.items[0]?.issueNumber ?? 0;

  return (
    <ReportShell
      kind="daily"
      groups={months}
      current={null}
      back={{ to: "/daily", zh: "日报", en: "Daily" }}
      title={l("日报合订本", "Daily archive")}
    >
      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : (
        <div className="@container">
          <header className="pt-5 hs-lg:pt-0">
            <div className="flex items-center justify-between gap-4 text-ui-caption text-foreground-subtle">
              <span>{l("AI热点 · 日报", "AI Hot · Daily")}</span>
              <span>
                {english ? (
                  <>
                    <span className="num">{formatCount(issues, true)}</span> {issues === 1 ? "issue" : "issues"}
                  </>
                ) : (
                  <>
                    共 <span className="num">{issues}</span> 期
                  </>
                )}
              </span>
            </div>
            <div data-page-title="" className="py-6 @min-[880px]:py-8">
              <h1 id="report-start" className="scroll-mt-[calc(var(--bar-h)+1.5rem)]">
                <span className="sr-only">{l("日报合订本", "Daily archive")}</span>
              </h1>
              <Nameplate which="archive" className="block text-display-2xl @min-[520px]:text-display-2xl @min-[880px]:text-display-2xl" />
            </div>
            <div aria-hidden="true" className="border-t border-line-strong" />
          </header>
          {months.length === 0 ? (
            <EmptyState title={l("还没有已发布的日报。", "No daily issues yet.")} />
          ) : (
            months.map((m) => (
              <SectionPage key={m.id} id={`m-${m.id}`} label={m.label}>
                <Rows items={m.entries}>
                  {(e, cell) => (
                    <Link key={e.key} to={to(`/daily/${e.key}`)} className={`group flex gap-4 py-4 ${cell}`}>
                      <span className="flex w-9 shrink-0 flex-col items-center">
                        <span className="num text-display-sm font-black leading-none  text-foreground transition-colors group-hover:text-action">
                          {e.key.slice(8, 10)}
                        </span>
                        <span className="mt-1.5 text-ui-xs leading-none text-foreground-subtle">
                          {weekdayShort(e.key, english)}
                        </span>
                      </span>
                      <span className="min-w-0">
                        <span className="block text-ui-lg font-bold leading-[1.55] text-foreground transition-colors group-hover:text-action">
                          {e.title ?? l(`日报 ${e.key}`, `Daily ${e.key}`)}
                        </span>
                        {!!e.count && (
                          <span className="mt-1 block text-ui-caption text-foreground-subtle">
                            <span className="num">{e.count}</span> {entriesUnit(e.count, english)}
                          </span>
                        )}
                      </span>
                    </Link>
                  )}
                </Rows>
              </SectionPage>
            ))
          )}
        </div>
      )}
    </ReportShell>
  );
}
