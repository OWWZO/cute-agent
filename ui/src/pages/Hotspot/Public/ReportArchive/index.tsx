import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { ArrowLeft } from "lucide-react";
import { ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ReportIndexResponse } from "@/services/hotspot/types";
import {
  EmptyState,
  PageWidth,
  PublicError,
  PublicLoading,
} from "../components";
import { applySeo } from "../seo";

export default function ReportArchive() {
  const [data, setData] = useState<ReportIndexResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setData(await hotspotPublicApi.reportIndex("daily", signal));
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
  }, []);

  useEffect(() => {
    applySeo({
      title: "日报归档",
      description: "AI热点往期日报，按月份归档。",
      path: ROUTES.HOTSPOT_DAILY_ARCHIVE,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  const grouped = new Map<string, ReportIndexResponse["items"]>();
  for (const item of data?.items ?? []) {
    const month = item.key.slice(0, 7);
    const list = grouped.get(month) ?? [];
    list.push(item);
    grouped.set(month, list);
  }

  return (
    <PageWidth className="space-y-5">
      <Link
        to={ROUTES.HOTSPOT_DAILY}
        className="inline-flex items-center gap-1 text-ui-caption text-foreground-subtle hover:text-foreground"
      >
        <ArrowLeft className="size-3.5" />
        最新日报
      </Link>
      <div>
        <h1 className="text-display-md font-semibold text-foreground">日报归档</h1>
        <p className="mt-1 text-ui-caption text-foreground-subtle">按月份回看每一期日报。</p>
      </div>

      {loading ? <PublicLoading /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}
      {!loading && !error && data ? (
        data.items.length === 0 ? (
          <EmptyState text="还没有已发布的日报。" />
        ) : (
          <div className="space-y-6">
            {Array.from(grouped.entries()).map(([month, items]) => (
              <section key={month} className="rounded-xl border border-card-border bg-surface p-5">
                <h2 className="text-ui-base font-semibold text-foreground">{month}</h2>
                <div className="mt-3 divide-y divide-card-border">
                  {items.map((item) => (
                    <Link
                      key={item.key}
                      to={`${ROUTES.HOTSPOT_DAILY}/${item.key}`}
                      className="flex items-center justify-between gap-3 py-2.5 text-ui-base hover:text-action"
                    >
                      <span className="font-semibold text-foreground">{item.title ?? item.key}</span>
                      <span className="shrink-0 text-ui-sm text-foreground-subtlest">
                        {item.key} · 第 {item.issueNumber} 期
                      </span>
                    </Link>
                  ))}
                </div>
              </section>
            ))}
          </div>
        )
      ) : null}
    </PageWidth>
  );
}
