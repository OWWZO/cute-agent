import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { Flame, TrendingDown, TrendingUp } from "lucide-react";
import { buildHotspotStoryPath, ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { HotResponse } from "@/services/hotspot/types";
import {
  EmptyState,
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
  formatDateTime,
} from "../components";
import { applySeo } from "../seo";

const TREND_LABEL: Record<string, string> = {
  up: "升温",
  down: "降温",
  flat: "平稳",
  new: "新上榜",
  unknown: "暂无对比",
};

export default function Hot() {
  const [data, setData] = useState<HotResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setData(await hotspotPublicApi.hot(signal));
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
      title: "热点榜",
      description: "AI热点正在升温的事件榜，按 48 小时热度与参与来源综合计算。",
      path: ROUTES.HOTSPOT_HOT,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  return (
    <PageWidth className="space-y-5">
      <div>
        <h1 className="flex items-center gap-2 text-display-md font-semibold text-foreground">
          <Flame className="size-6 text-warning" />
          热点榜
        </h1>
        <p className="mt-1 text-ui-caption text-foreground-subtle">
          {data?.computedAt
            ? `更新于 ${formatDateTime(data.computedAt)} · 观察窗口 ${data.windowHours} 小时`
            : "按事件参与度与时间衰减计算"}
        </p>
      </div>

      {loading ? <PublicLoading /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}

      {!loading && !error && data ? (
        data.entries.length === 0 ? (
          <EmptyState text="目前还没有形成热度的公开事件。" />
        ) : (
          <div className="space-y-3">
            {data.entries.map((entry) => (
              <article
                key={entry.story.publicId}
                className="rounded-xl border border-card-border bg-surface p-4 sm:p-5"
              >
                <div className="flex items-start gap-4">
                  <div className="grid size-10 shrink-0 place-items-center rounded-xl bg-warning-soft text-ui-lg font-semibold text-warning">
                    {entry.rank}
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      {entry.badges.map((badge) => (
                        <Pill key={badge} tone={badge === "surge" ? "danger" : "accent"}>
                          {badge === "surge" ? "激增" : badge === "new" ? "新事件" : "上升"}
                        </Pill>
                      ))}
                      <Pill tone={entry.trend === "down" ? "neutral" : "success"}>
                        {entry.trend === "up" ? (
                          <TrendingUp className="mr-1 size-3" />
                        ) : entry.trend === "down" ? (
                          <TrendingDown className="mr-1 size-3" />
                        ) : null}
                        {TREND_LABEL[entry.trend] ?? entry.trend}
                      </Pill>
                      <span className="text-ui-sm text-foreground-subtlest">
                        热度 {Math.round(entry.heat)} · {entry.participantCount} 个参与来源
                      </span>
                    </div>
                    <Link
                      to={buildHotspotStoryPath(entry.story.publicId)}
                      className="mt-2 block text-ui-lg font-semibold text-foreground hover:text-action"
                    >
                      {entry.story.title}
                    </Link>
                    {entry.summary ? (
                      <p className="mt-1.5 text-ui-base leading-relaxed text-foreground-subtle">
                        {entry.summary}
                      </p>
                    ) : null}
                    <div className="mt-3 flex flex-wrap gap-x-3 gap-y-1 text-ui-sm text-foreground-subtle">
                      {entry.sourceNames.slice(0, 5).map((name) => (
                        <span key={name}>{name}</span>
                      ))}
                      {entry.latest ? (
                        <span className="text-foreground-subtlest">
                          最新：{formatDateTime(entry.latest)}
                        </span>
                      ) : null}
                    </div>
                  </div>
                </div>
              </article>
            ))}
          </div>
        )
      ) : null}
    </PageWidth>
  );
}
