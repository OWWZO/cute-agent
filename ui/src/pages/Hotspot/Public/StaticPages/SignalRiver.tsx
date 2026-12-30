// Simplified SignalRiver: source streams converge, merge, pass the picks
// gate and land on the paper. Adapted from AIHOT features/about (MIT),
// reduced to one canvas + HTML stage labels and rotating latest picks.
import { useEffect, useRef, useState } from "react";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { useShellSafe } from "../Reports/shared";

const STAGES = [
  { key: "collect", zh: "采集", en: "Collect" },
  { key: "merge", zh: "归并", en: "Merge" },
  { key: "pick", zh: "精选", en: "Pick" },
  { key: "publish", zh: "成刊", en: "Publish" },
] as const;

export default function SignalRiver({
  sourceNames,
  latest,
}: {
  sourceNames: string[];
  latest: Array<{ id: string; title: string; source: string }>;
}) {
  const { l, english } = useShellSafe();
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [stage, setStage] = useState<number | null>(null);
  const stageRef = useRef<number | null>(null);
  stageRef.current = stage;
  const [pickIndex, setPickIndex] = useState(0);
  const figureRef = useRef<HTMLElement>(null);
  const reduced = usePrefersReducedMotion();
  const [inView, setInView] = useState(true);
  const [pageVisible, setPageVisible] = useState(
    () => typeof document === "undefined" || !document.hidden
  );
  const drawRef = useRef<((now: number) => void) | null>(null);
  const active = inView && pageVisible;

  useEffect(() => {
    const figure = figureRef.current;
    if (!figure || typeof IntersectionObserver !== "function") return;
    const observer = new IntersectionObserver(
      (entries) => setInView(entries[0]?.isIntersecting ?? true),
      { rootMargin: "64px" }
    );
    observer.observe(figure);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    const onVisibilityChange = () => setPageVisible(!document.hidden);
    onVisibilityChange();
    document.addEventListener("visibilitychange", onVisibilityChange);
    return () =>
      document.removeEventListener("visibilitychange", onVisibilityChange);
  }, []);

  // 轮播收口（计划 P2）：reduced 固定可读内容；离屏/后台停轮播，
  // 回来重新计时、不追播。
  useEffect(() => {
    if (latest.length < 2 || reduced || !active) return;
    const timer = setInterval(() => setPickIndex((i) => (i + 1) % latest.length), 2800);
    return () => clearInterval(timer);
  }, [latest.length, reduced, active]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    let raf = 0;
    let width = 0;
    let height = 0;

    const resize = () => {
      const rect = canvas.getBoundingClientRect();
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      width = rect.width;
      height = rect.height;
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(height * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    };
    let accent = "";
    let faint = "";
    let line = "";
    const refreshColors = () => {
      const styles = getComputedStyle(canvas);
      accent = styles.getPropertyValue("--apple-accent").trim();
      faint = styles.getPropertyValue("--apple-label-3").trim();
      line = styles.getPropertyValue("--apple-separator-strong").trim();
    };
    refreshColors();
    resize();
    const observer = new ResizeObserver(() => {
      resize();
      if (reduced) drawRef.current?.(0);
    });
    observer.observe(canvas);
    const themeObserver = new MutationObserver(() => {
      refreshColors();
      if (reduced) drawRef.current?.(0);
    });
    themeObserver.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ["class", "style", "data-theme", "data-openui-theme"],
    });

    const lanes = 13;
    const draw = (now: number) => {
      if (!width || !height) return;
      ctx.clearRect(0, 0, width, height);
      const midY = height / 2;
      const x0 = width * 0.04;
      const xMerge = width * 0.4;
      const xGate = width * 0.62;
      const xPaper = width * 0.8;
      const active = stageRef.current;
      const dim = (s: number) => (active === null || active === s ? 1 : 0.25);

      // Source streams converging into the merge point.
      for (let i = 0; i < lanes; i++) {
        const y = height * 0.08 + (height * 0.84 * i) / (lanes - 1);
        ctx.globalAlpha = 0.35 * dim(0);
        ctx.strokeStyle = line;
        ctx.lineWidth = 1;
        ctx.beginPath();
        ctx.moveTo(x0, y);
        ctx.bezierCurveTo(width * 0.22, y, width * 0.28, midY, xMerge, midY);
        ctx.stroke();
        ctx.globalAlpha = dim(0);
        ctx.fillStyle = faint;
        ctx.beginPath();
        ctx.arc(x0, y, 2, 0, Math.PI * 2);
        ctx.fill();
        // Travelling signal dots.
        if (!reduced) {
          const t = ((now / 2600 + i / lanes) % 1 + 1) % 1;
          const mt = 1 - t;
          const px =
            mt ** 3 * x0 + 3 * mt ** 2 * t * width * 0.22 + 3 * mt * t ** 2 * width * 0.28 + t ** 3 * xMerge;
          const py = mt ** 3 * y + 3 * mt ** 2 * t * y + 3 * mt * t ** 2 * midY + t ** 3 * midY;
          ctx.globalAlpha = 0.8 * dim(0);
          ctx.fillStyle = accent;
          ctx.beginPath();
          ctx.arc(px, py, 1.8, 0, Math.PI * 2);
          ctx.fill();
        }
      }

      // Merge node.
      ctx.globalAlpha = dim(1);
      ctx.fillStyle = accent;
      ctx.beginPath();
      ctx.arc(xMerge, midY, 5, 0, Math.PI * 2);
      ctx.fill();
      ctx.globalAlpha = 0.25 * dim(1);
      ctx.beginPath();
      ctx.arc(xMerge, midY, 11, 0, Math.PI * 2);
      ctx.fill();

      // Merged stream to the gate; only some signals pass.
      ctx.globalAlpha = 0.6 * dim(2);
      ctx.strokeStyle = accent;
      ctx.lineWidth = 1.6;
      ctx.beginPath();
      ctx.moveTo(xMerge, midY);
      ctx.lineTo(xGate, midY);
      ctx.stroke();
      ctx.globalAlpha = dim(2);
      ctx.strokeStyle = accent;
      ctx.lineWidth = 2.4;
      ctx.beginPath();
      ctx.moveTo(xGate, midY - height * 0.3);
      ctx.lineTo(xGate, midY - 14);
      ctx.moveTo(xGate, midY + 14);
      ctx.lineTo(xGate, midY + height * 0.3);
      ctx.stroke();
      if (!reduced) {
        for (let i = 0; i < 3; i++) {
          const t = ((now / 1800 + i / 3) % 1 + 1) % 1;
          ctx.globalAlpha = 0.9 * dim(2);
          ctx.fillStyle = accent;
          ctx.beginPath();
          ctx.arc(xMerge + (xGate - xMerge) * t, midY, 2.2, 0, Math.PI * 2);
          ctx.fill();
        }
      }

      // Gate to paper.
      ctx.globalAlpha = 0.6 * dim(3);
      ctx.strokeStyle = accent;
      ctx.lineWidth = 1.6;
      ctx.beginPath();
      ctx.moveTo(xGate, midY);
      ctx.lineTo(xPaper, midY);
      ctx.stroke();
      ctx.globalAlpha = 1;
    };

    drawRef.current = draw;
    const cleanup = () => {
      drawRef.current = null;
      observer.disconnect();
      themeObserver.disconnect();
    };
    if (reduced) {
      // reduced 固定静态图：只在尺寸/主题/stage 变化时重画，不轮询。
      draw(0);
      return cleanup;
    }
    if (!active) {
      // 离屏/后台停帧调度，回来由 effect 重跑恢复、不追播。
      draw(0);
      return cleanup;
    }
    const loop = (now: number) => {
      draw(now);
      raf = requestAnimationFrame(loop);
    };
    raf = requestAnimationFrame(loop);
    return () => {
      cancelAnimationFrame(raf);
      cleanup();
    };
  }, [reduced, active]);

  // reduced 下 stage 高亮变化才重画静态图。
  useEffect(() => {
    if (reduced) drawRef.current?.(0);
  }, [reduced, stage]);

  const pick = latest[pickIndex % Math.max(latest.length, 1)];

  return (
    <figure ref={figureRef} className="hs-card overflow-hidden">
      <div className="relative h-[240px] hs-sm:h-[280px]">
        <canvas ref={canvasRef} className="absolute inset-0 h-full w-full" aria-hidden="true" />
        {sourceNames.length > 0 && (
          <div className="pointer-events-none absolute left-3 top-3 flex w-2/5 flex-wrap gap-1">
            {sourceNames.slice(0, 6).map((name) => (
              <span
                key={name}
                className="rounded-full border border-line bg-[var(--apple-material)] px-2 py-0.5 text-ui-xs text-foreground-subtle"
              >
                {name}
              </span>
            ))}
          </div>
        )}
        <div className="absolute right-3 top-1/2 w-[19%] min-w-[104px] -translate-y-1/2 rounded-md border border-line bg-card p-3 shadow-sm hs-sm:right-5">
          <div className="text-ui-xs font-semibold tracking-[0.18em] text-action">
            {l("精选", "TOP PICKS")}
          </div>
          {pick ? (
            <div key={pick.id} className="anim-fade-in">
              <p className="mt-1.5 line-clamp-4 text-ui-sm font-normal leading-[1.6] text-foreground">
                {pick.title}
              </p>
              <p className="mt-1 truncate text-ui-xs text-foreground-subtle">{pick.source}</p>
            </div>
          ) : (
            <p className="mt-1.5 text-ui-sm text-foreground-subtle">{l("日报 · 周报 · 月报", "Daily · Weekly · Monthly")}</p>
          )}
        </div>
      </div>
      <figcaption className="grid grid-cols-4 border-t border-line/60">
        {STAGES.map((s, i) => (
          <button
            key={s.key}
            type="button"
            onMouseEnter={() => setStage(i)}
            onMouseLeave={() => setStage(null)}
            onFocus={() => setStage(i)}
            onBlur={() => setStage(null)}
            className={`px-2 py-2.5 text-center text-ui-sm transition-colors ${
              stage === i ? "bg-action-soft/60 font-semibold text-action" : "text-foreground-subtle"
            }`}
          >
            <span className="num mr-1 text-foreground-subtle">0{i + 1}</span>
            {english ? s.en : s.zh}
          </button>
        ))}
      </figcaption>
      <p className="sr-only">
        {l(
          "示意图：多个信源的资讯流汇聚归并，经过精选筛选后汇编成日报、周报和月报。",
          "Diagram: streams from many sources merge, pass the picks filter, and become the daily, weekly and monthly reports."
        )}
      </p>
    </figure>
  );
}
