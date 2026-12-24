import { useEffect } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { TimerReset } from "lucide-react";
import { Button } from "@/components/ui/button";
import { ROUTES } from "@/router/routes";
import { PageWidth } from "../components";
import { applySeo } from "../seo";

export default function SearchBusy() {
  const [searchParams] = useSearchParams();
  const retryAfter = Math.max(1, Number(searchParams.get("retryAfter") ?? "5") || 5);

  useEffect(() => {
    applySeo({
      title: "搜索暂时繁忙",
      description: "搜索并发达到上限，请稍后再试。",
      path: ROUTES.HOTSPOT_SEARCH_BUSY,
    });
  }, []);

  return (
    <PageWidth>
      <div className="mx-auto max-w-[var(--container-reading)] rounded-3xl border border-card-border bg-surface px-6 py-12 text-center">
        <div className="mx-auto grid size-12 place-items-center rounded-full bg-warning-soft text-warning">
          <TimerReset className="size-6" />
        </div>
        <h1 className="mt-4 text-display-sm font-semibold text-foreground">搜索暂时繁忙</h1>
        <p className="mt-2 text-ui-base text-foreground-subtle">
          当前搜索请求较多，请等待约 {retryAfter} 秒后重试。普通浏览不受影响。
        </p>
        <div className="mt-6 flex justify-center gap-2">
          <Button asChild>
            <Link to={ROUTES.HOTSPOT_ALL}>返回全部动态</Link>
          </Button>
          <Button asChild variant="outline">
            <Link to={ROUTES.HOTSPOT}>看今日精选</Link>
          </Button>
        </div>
      </div>
    </PageWidth>
  );
}
