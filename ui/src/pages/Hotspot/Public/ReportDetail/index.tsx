// One dated daily/weekly/monthly issue. Adapted from AIHOT routes/report-detail.tsx (MIT).
import { useCallback, useEffect, useState } from "react";
import { useParams } from "react-router-dom";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ReportDetail as ReportDetailModel } from "@/services/hotspot/types";
import ReportView, { reportOutline } from "../Reports/ReportView";
import { ReportShell } from "../Reports/ReportShell";
import { ErrorState, LoadingState, useShellSafe } from "../Reports/shared";
import {
  archiveGroups,
  kindName,
  reportPath,
  type ArchiveEntry,
  type ReportKind,
} from "../Reports/reportFormat";
import { applySeo } from "../seo";

export default function ReportDetail({ kind }: { kind: ReportKind }) {
  const { key } = useParams<{ key: string }>();
  const { english, l, to } = useShellSafe();
  const [report, setReport] = useState<ReportDetailModel | null>(null);
  const [index, setIndex] = useState<ArchiveEntry[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      if (!key) {
        setError(l("报告不存在", "Report not found"));
        setLoading(false);
        return;
      }
      setLoading(true);
      setError(null);
      try {
        const [detail, navigation] = await Promise.all([
          hotspotPublicApi.report(kind, key, signal),
          hotspotPublicApi.reportNavigation(kind, key, signal).catch(() => null),
        ]);
        if (signal?.aborted) return;
        setReport(detail);
        setIndex(navigation?.items ?? []);
      } catch (err) {
        if (signal?.aborted) return;
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [key, kind, l]
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    applySeo({
      title: report?.title ?? `${kindName(kind, english)} ${key ?? ""}`,
      description: report?.overview ?? report?.lead?.leadParagraph,
      path: key ? to(reportPath(kind, key)) : to(`/${kind}`),
      type: "article",
      image: report?.cover?.url,
    });
  }, [english, key, kind, report, to]);

  return (
    <ReportShell
      kind={kind}
      groups={archiveGroups(kind, index, english)}
      current={report?.key ?? key ?? null}
      outline={report ? reportOutline(report, english) : []}
    >
      {loading ? (
        <LoadingState label={l("正在打开报告…", "Opening the report…")} />
      ) : error || !report ? (
        <ErrorState message={error || l("报告不存在", "Report not found")} onRetry={() => void load()} />
      ) : (
        <ReportView report={report} kind={kind} index={index} />
      )}
    </ReportShell>
  );
}
