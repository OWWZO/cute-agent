// Search busy state. Adapted from AIHOT routes/search-busy.tsx (MIT);
// cute keeps its retryAfter parameter as the initial countdown.
import { useEffect, useState } from "react";
import { Link, useLocation, useSearchParams } from "react-router-dom";
import { HotspotRingMark } from "../shell/context";
import { PhoneBar } from "../shell/shell";
import { buttonClass } from "../shell/ui";
import { useShellSafe } from "../Reports/shared";
import { applySeo } from "../seo";

export default function SearchBusy() {
  const { l, to, localPath } = useShellSafe();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const initial = Math.max(1, Math.min(120, Number(searchParams.get("retryAfter") ?? "5") || 5));
  const [left, setLeft] = useState(initial);
  const fromAll = localPath.startsWith("/all") || location.pathname.includes("/all/");

  useEffect(() => {
    applySeo({
      title: l("搜索暂时繁忙", "Search is busy"),
      description: l("搜索并发达到上限，请稍后再试。", "Search is at capacity; please try again shortly."),
      path: to(fromAll ? "/all/search-busy" : "/search-busy"),
      noindex: true,
    });
  }, [fromAll, l, to]);

  useEffect(() => {
    if (left <= 0) return;
    const timer = setTimeout(() => setLeft((v) => v - 1), 1000);
    return () => clearTimeout(timer);
  }, [left]);

  // Retry returns to the original search, keeping its parameters.
  const retryParams = new URLSearchParams(searchParams);
  retryParams.delete("retryAfter");
  const hasSearch = ["q", "tag", "channel", "category", "page", "tab"].some((k) => retryParams.has(k));
  const retryTo = `${to(fromAll ? "/all" : "/")}${hasSearch ? `?${retryParams.toString()}` : ""}`;

  return (
    <>
      <PhoneBar
        back={
          fromAll
            ? { to: "/all", zh: "全部动态", en: "All News" }
            : { to: "/", zh: "精选", en: "Top Picks" }
        }
        title={l("搜索", "Search")}
      />
      <div className="mx-auto flex max-w-[var(--container-composer)] flex-col items-center px-2 py-24 text-center">
        <HotspotRingMark
          className={`size-12 text-action ${left > 0 ? "animate-spin [animation-duration:var(--loop-spin)]" : ""}`}
        />
        <h1 data-page-title="" className="mt-6 text-display-sm font-semibold text-foreground">
          {l("搜索有点忙", "Search is a bit busy")}
        </h1>
        <p aria-live="polite" className="mt-2.5 text-ui-base leading-[1.8] text-foreground-subtle">
          {left > 0
            ? l(
                `当前搜索请求较多，请等待约 ${left} 秒后重试。普通浏览不受影响。`,
                `Lots of searches right now. Please wait about ${left}s and try again—browsing is unaffected.`
              )
            : l("现在可以重试了。普通浏览一直不受影响。", "You can try again now. Browsing was never affected.")}
        </p>
        <div className="mt-7 flex flex-wrap justify-center gap-3">
          {left > 0 ? (
            <button type="button" disabled className={`${buttonClass("primary", "lg")} min-w-[150px] opacity-60`}>
              {l(`${left} 秒后可重试`, `Retry in ${left}s`)}
            </button>
          ) : (
            <Link to={retryTo} className={`${buttonClass("primary", "lg")} min-w-[150px]`}>
              {l("再搜一次", "Search again")}
            </Link>
          )}
          <Link to={to("/all")} className={buttonClass("secondary", "lg")}>
            {l("浏览全部动态", "Browse All News")}
          </Link>
          <Link to={to("/")} className={buttonClass("secondary", "lg")}>
            {l("回到精选", "Back to Top Picks")}
          </Link>
        </div>
      </div>
    </>
  );
}
