import { useCallback, useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ReportLatestPage } from "@/services/hotspot/types";
import {
  EmptyState,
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

export default function ReportLatest({ kind }: { kind: "daily" | "weekly" | "monthly" }) {
  const { key } = useParams<{ key?: string }>();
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
    [kind]
  );

  useEffect(() => {
    applySeo({
      title: `${TITLES[kind]}`,
      description: `AI热点${TITLES[kind]}，按北京时间自动汇编。`,
      path: LATEST_PATHS[kind],
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [kind, load]);

  const basePath = LATEST_PATHS[kind];
  const selectedKey = key ?? data?.report?.key ?? "";

  return (
    <PageWidth className="space-y-5">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-display-md font-semibold text-foreground">{TITLES[kind]}</h1>
          <p className="mt-1 text-ui-caption text-foreground-subtle">
            由公开报道按北京时间规则汇编，随内容更新自动重排。
          </p>
        </div>
        {kind === "daily" ? (
          <Link
            to={ROUTES.HOTSPOT_DAILY_ARCHIVE}
            className="text-ui-caption text-action hover:underline"
          >
            全部日报归档
          </Link>
        ) : null}
      </div>

      {loading ? <PublicLoading /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}

      {!loading && !error && data ? (
        <>
          {data.index.length > 0 ? (
            <div className="flex gap-2 overflow-x-auto pb-1">
              {data.index.slice(0, 24).map((entry) => (
                <Link
                  key={entry.key}
                  to={`${basePath}/${entry.key}`}
                  className={
                    entry.key === selectedKey
                      ? "shrink-0 rounded-full bg-action px-3 py-1.5 text-ui-sm font-semibold text-text-on-accent"
                      : "shrink-0 rounded-full bg-muted px-3 py-1.5 text-ui-sm text-foreground-subtle hover:text-foreground"
                  }
                >
                  {entry.key}
                </Link>
              ))}
            </div>
          ) : null}
          {data.report ? (
            <ReportView report={data.report} kind={kind} />
          ) : (
            <EmptyState text={`还没有发布过${TITLES[kind]}。`} />
          )}
        </>
      ) : null}
    </PageWidth>
  );
}
