// Latest daily/weekly/monthly issue. Adapted from AIHOT routes/report-latest.tsx (MIT).
import { useCallback, useEffect, useState } from "react";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ReportLatestPage } from "@/services/hotspot/types";
import { EmptyState } from "../shell/ui";
import ReportView, { reportOutline } from "../Reports/ReportView";
import { ReportShell } from "../Reports/ReportShell";
import { ErrorState, LoadingState, useShellSafe } from "../Reports/shared";
import { archiveGroups, kindName, KIND_PATH, type ReportKind } from "../Reports/reportFormat";
import { applySeo } from "../seo";

export default function ReportLatest({ kind }: { kind: ReportKind }) {
  const { english, l, to } = useShellSafe();
  const [data, setData] = useState<ReportLatestPage | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      setLoading(true);
      setError(null);
      try {
        setData(await hotspotPublicApi.reportLatest(kind, signal));
      } catch (err) {
        if (signal?.aborted) return;
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [kind]
  );

  useEffect(() => {
    applySeo({
      title: data?.report?.title ?? kindName(kind, english),
      description:
        data?.report?.overview ??
        data?.report?.lead?.leadParagraph ??
        l(`AI热点${kindName(kind, false)}，按北京时间自动汇编。`, `AI Hot ${kindName(kind, true)}, compiled automatically (GMT+8).`),
      path: to(KIND_PATH[kind]),
    });
  }, [data, english, kind, l, to]);

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  const report = data?.report ?? null;
  return (
    <ReportShell
      key={kind}
      kind={kind}
      groups={archiveGroups(kind, data?.index ?? [], english)}
      current={report?.key ?? null}
      outline={report ? reportOutline(report, english) : []}
    >
      {loading ? (
        <LoadingState label={l("正在打开报告…", "Opening the report…")} />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : report ? (
        <ReportView report={report} kind={kind} index={data?.index ?? []} />
      ) : (
        <EmptyState title={l(`还没有发布${kindName(kind, false)}`, `No ${kindName(kind, true)} issues yet`)}>
          {l("第一期发布后会出现在这里。", "The first issue will appear here once it's out.")}
        </EmptyState>
      )}
    </ReportShell>
  );
}
