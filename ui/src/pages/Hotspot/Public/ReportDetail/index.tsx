import { useCallback, useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { ArrowLeft, ChevronLeft, ChevronRight } from "lucide-react";
import { Button } from "@/components/ui/button";
import { ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ReportDetail as ReportDetailModel } from "@/services/hotspot/types";
import {
  PageWidth,
  PublicError,
  PublicLoading,
} from "../components";
import ReportView from "../Reports/ReportView";
import { applySeo } from "../seo";

const TITLES: Record<string, string> = {
  daily: "日报",
  weekly: "周报",
  monthly: "月报",
};

const LATEST_PATHS = {
  daily: ROUTES.HOTSPOT_DAILY,
  weekly: ROUTES.HOTSPOT_WEEKLY,
  monthly: ROUTES.HOTSPOT_MONTHLY,
} as const;

export default function ReportDetail({ kind }: { kind: "daily" | "weekly" | "monthly" }) {
  const { key } = useParams<{ key: string }>();
  const [report, setReport] = useState<ReportDetailModel | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(
    async (signal?: AbortSignal) => {
      if (!key) {
        setError("报告不存在");
        setLoading(false);
        return;
      }
      setLoading(true);
      setError(null);
      try {
        setReport(await hotspotPublicApi.report(kind, key, signal));
      } catch (err) {
        if (signal?.aborted) {
          return;
        }
        setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
      } finally {
        if (!signal?.aborted) {
          setLoading(false);
        }
      }
    },
    [key, kind]
  );

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    applySeo({
      title: report?.title ?? `${TITLES[kind]} ${key ?? ""}`,
      description: report?.overview ?? report?.lead?.leadParagraph,
      path: key ? `/hotspot/${kind}/${key}` : `/hotspot/${kind}`,
      type: "article",
    });
  }, [key, kind, report]);

  const basePath = LATEST_PATHS[kind];

  if (loading) {
    return (
      <PageWidth>
        <PublicLoading label="正在打开报告…" />
      </PageWidth>
    );
  }

  if (error || !report) {
    return (
      <PageWidth>
        <PublicError message={error || "报告不存在"} onRetry={() => void load()} />
      </PageWidth>
    );
  }

  return (
    <PageWidth className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Link
          to={LATEST_PATHS[kind]}
          className="inline-flex items-center gap-1 text-ui-caption text-foreground-subtle hover:text-foreground"
        >
          <ArrowLeft className="size-3.5" />
          最新{TITLES[kind]}
        </Link>
        <div className="flex gap-2">
          {report.prev ? (
            <Button asChild size="sm" variant="outline">
              <Link to={`${basePath}/${report.prev}`}>
                <ChevronLeft className="size-3.5" />
                上一期
              </Link>
            </Button>
          ) : null}
          {report.next ? (
            <Button asChild size="sm" variant="outline">
              <Link to={`${basePath}/${report.next}`}>
                下一期
                <ChevronRight className="size-3.5" />
              </Link>
            </Button>
          ) : null}
        </div>
      </div>
      <ReportView report={report} kind={kind} />
    </PageWidth>
  );
}
